package org.assemblyengine.studio.workspace.editor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.FileChange;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.documents.StudioDocument.SaveConflict;
import org.assemblyengine.studio.documents.StudioDocument.SaveResult;
import org.assemblyengine.studio.documents.WorkspaceEditApplier.DiskCheck;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.workspace.editor.EditorBuffer.ReloadState;
import org.assemblyengine.studio.workspace.editor.EditorPanel.SaveCompletion;
import org.assemblyengine.studio.workspace.editor.EditorPanel.SaveOutcome;
import org.assemblyengine.studio.workspace.editor.EditorPanel.Tab;
import org.assemblyengine.studio.workspace.editor.FormatSession.FormatRead;
import org.assemblyengine.studio.workspace.editor.FormatSession.FormatTab;
import org.jspecify.annotations.Nullable;

/// Coordinates local saves and reloads. The worker gets only captured document handles and text.
/// The event thread decides what a completed operation means for the open buffers.
final class EditorFileOperations {
  /// How the editor shows what a file operation did to its tabs. Calls are made on the event
  /// thread.
  interface Display {
    /// Puts a tab's newly read saved text in its editor, keeping the caret where it was.
    void showReloaded(Tab tab);

    /// Puts a tab's restored saved text in its editor, as one step or with its history dropped.
    void showRestored(Tab tab, boolean keepHistory);

    /// Puts a discarded buffer's reloaded text in its editor as one undo step.
    void showDiscardedReload(Tab tab, ReloadState kept);

    /// Redraws a tab's banner and marks.
    void refresh(Tab tab);

    /// Closes a tab without asking.
    void remove(Tab tab);

    void followDocuments();
  }

  private final EditorFileQueue queue;
  private final LanguageServer lsp;
  private final SessionOperations operations;
  private final OpenFiles openFiles;
  private final DiskActivity diskActivity;
  private final Display display;
  private final EditorGate gate;
  private final EditorNavigation navigation;
  private Consumer<Runnable> saveDelivery = SwingUtilities::invokeLater;
  private volatile SaveWrite saveWrite = SaveWrite.DISK;
  private Consumer<Runnable> reloadDelivery = SwingUtilities::invokeLater;
  private BiConsumer<Path, String> externalReload = (file, text) -> {};
  private Consumer<Path> saved = file -> {};
  private @Nullable DiskRequest pendingDisk;
  private boolean readingDisk;
  private @Nullable DiskWait diskWait;

  private enum DiskRequest {
    FOLLOW,
    REFRESH
  }

  private enum DiskPolicy {
    FOLLOW,
    PRESERVE_HISTORY
  }

  private record DiskWait(SessionOperations operations, Runnable unsubscribe) {}

  EditorFileOperations(
      EditorFileQueue queue,
      LanguageServer lsp,
      SessionOperations operations,
      OpenFiles openFiles,
      DiskActivity diskActivity,
      Display display,
      EditorGate gate,
      EditorNavigation navigation) {
    this.queue = queue;
    this.lsp = lsp;
    this.operations = operations;
    this.openFiles = openFiles;
    this.diskActivity = diskActivity;
    this.display = display;
    this.gate = gate;
    this.navigation = navigation;
  }

  void saveDeliveryForTest(Consumer<Runnable> delivery) {
    saveDelivery = delivery;
  }

  /// Writes one captured save on the worker. Tests replace it to fail or race a chosen file's
  /// write.
  public interface SaveWrite {
    SaveWrite DISK = (file, snapshot, approved) -> snapshot.write(approved);

    Optional<SaveConflict> write(
        Path file, EditorBuffer.SaveSnapshot snapshot, @Nullable SaveConflict approved)
        throws IOException;
  }

  void saveWriteForTest(@Nullable SaveWrite write) {
    saveWrite = write == null ? SaveWrite.DISK : write;
  }

  void reloadDeliveryForTest(Consumer<Runnable> delivery) {
    reloadDelivery = delivery;
  }

  void onExternalReload(BiConsumer<Path, String> listener) {
    externalReload = listener;
  }

  /// Calls `told` with each file whose text reached the disk, on the event thread and before the
  /// language service hears of it.
  void onSaved(Consumer<Path> told) {
    saved = told;
  }

  record OpenResult(
      @Nullable StudioDocument document, @Nullable IOException error, long beforeRead) {}

  void open(DemoSite site, Path file, Consumer<Runnable> dispatcher, Consumer<OpenResult> done) {
    queue.read(() -> readOpen(site, file), dispatcher, done);
  }

  private static OpenResult readOpen(DemoSite site, Path file) {
    long beforeRead = site.beforeDocumentRead();
    try {
      var document =
          site.world().isPresent()
              ? StudioDocument.openWorld(site, file)
              : StudioDocument.openInSite(site.root(), file);
      return new OpenResult(document, null, beforeRead);
    } catch (IOException error) {
      return new OpenResult(null, error, beforeRead);
    } catch (UncheckedIOException error) {
      return new OpenResult(null, error.getCause(), beforeRead);
    }
  }

  void save(@Nullable Tab tab, @Nullable SaveConflict approved, Consumer<SaveOutcome> done) {
    save(tab, approved, NO_HOLD, done);
  }

  private static final Supplier<@Nullable String> NO_HOLD = () -> null;

  private void save(
      @Nullable Tab tab,
      @Nullable SaveConflict approved,
      Supplier<@Nullable String> hold,
      Consumer<SaveOutcome> done) {
    if (tab == null) return;
    var file = tab.editor.file();
    if (gate.restoreReason() != null || gate.fileOperationBlocked()) {
      done.accept(saveNotStarted(file));
      return;
    }
    var snapshot = tab.buffer.captureSave();
    gate.setBusy(true);
    tab.saving(true);
    gate.changed();
    // The notification can dispose the editor and shut down its queue before submission.
    if (gate.closed()) {
      gate.setBusy(false);
      done.accept(saveNotStarted(file));
      return;
    }
    queue.submit(
        () -> write(file, snapshot, approved, hold),
        saveDelivery,
        outcome -> finishSave(tab, snapshot.document(), outcome, done));
  }

  private SaveOutcome saveNotStarted(Path file) {
    var reason = gate.restoreReason();
    if (reason == null)
      reason = gate.closing() ? "This site is closed." : "Wait for the current file operation.";
    return new SaveOutcome(file, null, new IOException(reason), null, SaveCompletion.NOT_STARTED);
  }

  private SaveOutcome write(
      Path file,
      EditorBuffer.SaveSnapshot snapshot,
      @Nullable SaveConflict approved,
      Supplier<@Nullable String> hold) {
    // Checked on the worker right before the write, so nothing queued ahead of it can intervene.
    var held = gate.restoreReason();
    if (held == null) held = hold.get();
    if (held != null)
      return new SaveOutcome(file, null, new IOException(held), null, SaveCompletion.HELD);
    try (var recording = lsp.savedDocumentWrites().beginWrite(snapshot.document().path())) {
      var conflict = saveWrite.write(file, snapshot, approved).orElse(null);
      if (conflict == null) recording.saved(snapshot.text());
      return new SaveOutcome(
          file,
          conflict == null ? SaveResult.SAVED : SaveResult.CONFLICT,
          null,
          snapshot.text(),
          SaveCompletion.COMPLETE,
          conflict);
    } catch (IOException error) {
      return new SaveOutcome(file, null, error, snapshot.text(), SaveCompletion.COMPLETE);
    }
  }

  private void finishSave(
      Tab tab, StudioDocument document, SaveOutcome outcome, Consumer<SaveOutcome> done) {
    if (gate.closed()) return;
    // A save can publish identical bytes. Request a check before the buffer becomes clean.
    if (outcome.result() == SaveResult.SAVED) diskActivity.recheck(List.of(outcome.path()));
    gate.setBusy(false);
    tab.saving(false);
    if (outcome.result() == SaveResult.SAVED) {
      // A save that reports a result carries the file and the text of its write.
      var path = Objects.requireNonNull(outcome.path());
      var written = Objects.requireNonNull(outcome.snapshot());
      tab.buffer.saved(written);
      saved.accept(path);
      lsp.publishDocumentSave(path, written);
    }
    // Save acknowledges the text that reached disk. Typing can continue during the write.
    document.setText(tab.buffer.liveText());
    display.refresh(tab);
    gate.changed();
    completeFileOperation(outcome, done);
  }

  void saveAll(Predicate<Tab> needsSave, Consumer<SaveOutcome> done) {
    saveAll(needsSave, null, done);
  }

  void saveAll(
      Predicate<Tab> needsSave, @Nullable TabRevisions approval, Consumer<SaveOutcome> done) {
    var dirty =
        openFiles.all().stream()
            .filter(tab -> approval == null || approval.containsTab(tab))
            .filter(needsSave)
            .toList();
    var revisions = approval == null ? TabRevisions.capture(dirty) : approval;
    var targets =
        dirty.stream().map(tab -> new SaveTarget(tab, () -> revisions.includes(tab))).toList();
    saveApproved(
        targets,
        outcome -> {
          // Edits outside the captured revisions also prevent close, quit or planning.
          if (outcome.result() == SaveResult.SAVED && openFiles.all().stream().anyMatch(needsSave))
            done.accept(newerEdits(null));
          else done.accept(outcome);
        });
  }

  /// @param approved whether the tab still holds the text this save may write, asked on the event
  ///   thread before the write starts
  /// @param hold a reason not to write, asked on the worker just before the write, or null
  record SaveTarget(Tab tab, BooleanSupplier approved, Supplier<@Nullable String> hold) {
    SaveTarget(Tab tab, BooleanSupplier approved) {
      this(tab, approved, NO_HOLD);
    }
  }

  /// Saves the approved targets. Typing after a target's write begins stays unsaved.
  void saveApproved(List<SaveTarget> targets, Consumer<SaveOutcome> done) {
    saveNext(targets.iterator(), done);
  }

  private void saveNext(Iterator<SaveTarget> remaining, Consumer<SaveOutcome> done) {
    if (!remaining.hasNext()) {
      done.accept(new SaveOutcome(null, SaveResult.SAVED, null));
      return;
    }
    var target = remaining.next();
    var tab = target.tab();
    if (!openFiles.contains(tab) || !target.approved().getAsBoolean()) {
      done.accept(newerEdits(tab.editor.file()));
      return;
    }
    // The preceding save has notified listeners. Admission can be refused before any write starts.
    save(
        tab,
        null,
        target.hold(),
        outcome -> {
          if (outcome.result() == SaveResult.SAVED) saveNext(remaining, done);
          else done.accept(outcome);
        });
  }

  private static SaveOutcome newerEdits(@Nullable Path file) {
    return new SaveOutcome(file, null, null, null, SaveCompletion.NEWER_EDITS);
  }

  void reload(@Nullable Tab tab, boolean discard, Consumer<SaveOutcome> done) {
    reload(tab, discard, disk -> true, done);
  }

  void reload(
      @Nullable Tab tab,
      boolean discard,
      Predicate<StudioDocument.ReloadSnapshot> approved,
      Consumer<SaveOutcome> done) {
    if (tab == null || gate.fileOperationBlocked()) return;
    if (!discard && tab.buffer.dirty()) {
      done.accept(new SaveOutcome(tab.editor.file(), SaveResult.CONFLICT, null));
      return;
    }
    gate.setBusy(true);
    var guard = tab.buffer.guardReload(navigation.generation());
    gate.hold(tab);
    gate.changed();
    queue.read(
        () -> readReload(guard.document(), approved),
        reloadDelivery,
        read -> finishReload(tab, discard, guard, read, done));
  }

  /// An empty result with no read error means the staged bytes failed the approval check.
  record ReloadRead(StudioDocument.@Nullable ReloadSnapshot staged, @Nullable IOException error) {
    boolean changedOnDisk() {
      return staged == null && error == null;
    }
  }

  void readConflict(StudioDocument document, SaveConflict conflict, Consumer<ReloadRead> done) {
    queue.read(() -> readReload(document, conflict::matches), done);
  }

  private static ReloadRead readReload(
      StudioDocument document, Predicate<StudioDocument.ReloadSnapshot> approved) {
    try {
      var staged = document.readReload();
      return new ReloadRead(approved.test(staged) ? staged : null, null);
    } catch (IOException error) {
      return new ReloadRead(null, error);
    }
  }

  private void finishReload(
      Tab tab,
      boolean discard,
      EditorBuffer.ReloadGuard guard,
      ReloadRead read,
      Consumer<SaveOutcome> done) {
    if (gate.closed()) return;
    gate.setBusy(false);
    var selected = openFiles.current();
    boolean stale =
        !guard.appliesTo(selected == null ? null : selected.buffer, navigation.generation());
    if (read.staged() != null && !stale) {
      publishReload(tab, discard, read.staged());
    } else if (stale && tab.buffer.document() == guard.document()) {
      // The staged read never changed the baseline. The live buffer still owns the text.
      guard.document().setText(tab.buffer.liveText());
    }
    gate.release(tab);
    display.refresh(tab);
    gate.changed();
    var result =
        read.error() != null
            ? null
            : stale || read.changedOnDisk() ? SaveResult.CONFLICT : SaveResult.SAVED;
    completeFileOperation(new SaveOutcome(tab.editor.file(), result, read.error()), done);
    if (read.changedOnDisk()) followDisk(operations);
  }

  private void completeFileOperation(SaveOutcome outcome, Consumer<SaveOutcome> done) {
    try {
      done.accept(outcome);
    } finally {
      // The continuation may start another local write. Otherwise this editor can read even if
      // another window keeps the shared session reservation active.
      if (diskWait != null) startFollowingDisk(diskWait.operations());
    }
  }

  private void publishReload(Tab tab, boolean discard, StudioDocument.ReloadSnapshot staged) {
    var kept = discard && tab.buffer.dirty() ? tab.buffer.reloadState() : null;
    tab.buffer.publishReload(staged);
    if (kept == null) display.showReloaded(tab);
    else display.showDiscardedReload(tab, kept);
  }

  List<FormatTab> formatSnapshot() {
    return openFiles.all().stream()
        .filter(tab -> tab.editor.isDesignFile())
        .map(EditorFileOperations::formatTab)
        .toList();
  }

  private static FormatTab formatTab(Tab tab) {
    var buffer = tab.buffer.snapshot();
    return new FormatTab(
        tab,
        buffer.revision(),
        buffer.text(),
        buffer.savedText(),
        tab.buffer.document().adoptionBaseline());
  }

  static FormatRead formatRead(FormatTab snapshot) {
    // FormatSession holds its reservation through this read, including deferred editor disposal.
    return formatRead(snapshot, snapshot.tab().buffer.document());
  }

  private static FormatRead formatRead(FormatTab snapshot, StudioDocument document) {
    try {
      return new FormatRead(snapshot, document.readReload(), null);
    } catch (IOException | RuntimeException error) {
      return new FormatRead(snapshot, null, error.toString());
    }
  }

  String formatAdopt(FormatRead read) {
    var snapshot = read.original();
    var tab = snapshot.tab();
    var file = tab.editor.file();
    if (read.error() != null)
      return "Studio couldn’t reload " + file + " after formatting. " + read.error();
    if (gate.closing()
        || !openFiles.contains(tab)
        || !tab.buffer.stillClean(snapshot.generation(), snapshot.text(), snapshot.savedText()))
      return "Studio didn’t reload " + file + " because its editor changed or closed.";
    var document = tab.buffer.document();
    // A read without an error holds the file.
    var staged = Objects.requireNonNull(read.staged());
    if (!document.adoptReload(snapshot.baseline(), staged))
      return "Studio didn’t reload " + file + " because the editor’s saved version changed.";
    tab.buffer.saved(document.text());
    display.showReloaded(tab);
    return "Reloaded " + file + ".";
  }

  private record ProposedDeletion(Path path, OpenDocument target, EditorBuffer.Snapshot clean) {
    boolean absent() {
      return Files.notExists(path, LinkOption.NOFOLLOW_LINKS);
    }
  }

  private record ProposalReads(List<FormatRead> changed, List<ProposedDeletion> absent) {}

  /// Check the live proposed files in the language service while keeping intervening user edits.
  void adoptProposed(Path root, List<Review.FileDiff> files, Runnable done) {
    var byPath = new HashMap<Path, Review.FileDiff>();
    for (var file : files) byPath.put(Path.of(file.path()), file);
    var changed = new LinkedHashMap<FormatTab, StudioDocument>();
    var deleted = new ArrayList<ProposedDeletion>();
    for (var tab : List.copyOf(openFiles.all())) {
      var path = tab.editor.file();
      var file = byPath.get(path);
      if (file == null) continue;
      if (tab.buffer.dirty()) {
        acknowledgeProposal(tab, file);
      } else if (file.kind() == FileChange.Kind.DELETED) {
        deleted.add(
            new ProposedDeletion(
                root.resolve(path), OpenDocument.capture(tab), tab.buffer.snapshot()));
      } else if (file.text() && !Objects.equals(tab.buffer.savedText(), file.after())) {
        changed.put(formatTab(tab), tab.buffer.document());
      }
    }
    if (changed.isEmpty() && deleted.isEmpty()) {
      done.run();
      return;
    }
    queue.submit(
        () -> {
          var reads =
              changed.entrySet().stream()
                  .map(entry -> formatRead(entry.getKey(), entry.getValue()))
                  .toList();
          return new ProposalReads(
              reads, deleted.stream().filter(ProposedDeletion::absent).toList());
        },
        reloadDelivery,
        staged -> {
          if (gate.closed()) return;
          if (!gate.closing()) closeAbsentTabs(staged.absent());
          publishProposedText(staged.changed(), changed, byPath);
          done.run();
        });
  }

  private void publishProposedText(
      List<FormatRead> reads,
      Map<FormatTab, StudioDocument> changed,
      Map<Path, Review.FileDiff> byPath) {
    for (var read : reads) {
      var snapshot = read.original();
      var tab = snapshot.tab();
      // Each read is of a tab that was taken as changed, under a reviewed file.
      var document = Objects.requireNonNull(changed.get(snapshot));
      if (!stillOpen(tab, document) || read.error() != null) continue;
      var reviewed = Objects.requireNonNull(byPath.get(tab.editor.file()));
      // A read without an error holds the file.
      var staged = Objects.requireNonNull(read.staged());
      // A later save is a separate observation, never part of the reviewed agent turn.
      if (staged.text().equals(reviewed.after())) formatAdopt(read);
      else if (!document.holds(staged)) showDiskChange(tab, staged.text());
    }
  }

  /// Absence was observed on the worker for the document each deletion captured, so it applies only
  /// to that tab and document. Only the clean revision the agent's review saw may close.
  private void closeAbsentTabs(List<ProposedDeletion> absent) {
    var reviewed = new HashMap<Tab, EditorBuffer.Snapshot>();
    for (var deletion : absent) {
      var target = deletion.target();
      if (stillOpen(target.tab(), target.document())) reviewed.put(target.tab(), deletion.clean());
    }
    reconcileDeleted(
        List.copyOf(reviewed.keySet()),
        tab -> {
          // Only the reviewed tabs are asked about.
          var clean = Objects.requireNonNull(reviewed.get(tab));
          return tab.buffer.stillClean(clean.revision(), clean.text(), clean.savedText());
        });
  }

  /// The one place a deletion on disk reaches open tabs, whether a checkpoint restore or an agent
  /// removed the file. Each caller decides which tabs its approval covers. A covered tab closes.
  /// Any other tab keeps its text, caret and undo history, and stands for the deleted file from now
  /// on, so it stays unsaved even if the builder undoes every edit, and saving it puts the file
  /// back.
  ///
  /// @param deleted the open tabs whose files are gone, as the caller observed them
  /// @param covered whether the caller's approval lets a tab close
  /// @return the files of the tabs that stayed open
  List<Path> reconcileDeleted(List<Tab> deleted, Predicate<Tab> covered) {
    var kept = new ArrayList<Path>();
    if (gate.closed()) return kept;
    for (var tab : deleted) {
      if (!openFiles.contains(tab)) continue;
      if (covered.test(tab)) {
        display.remove(tab);
      } else {
        tab.buffer.removedDuringEdit();
        display.refresh(tab);
        kept.add(tab.editor.file());
      }
    }
    return kept;
  }

  private void acknowledgeProposal(Tab tab, Review.FileDiff file) {
    if (!file.text() || file.after() == null) return;
    // Review shows the agent's version against these unsaved edits.
    keep(tab, file.after());
    if (file.after().equals(tab.buffer.diskChange())) showDiskChange(tab, null);
  }

  void reloadRestored(
      RestoredFiles files,
      TabRevisions approved,
      boolean keepHistory,
      Consumer<List<String>> done) {
    var targets = new ArrayList<RestoredDocument>();
    for (var tab : openFiles.all()) {
      var source = files.written().get(tab.editor.file());
      if (source != null) targets.add(new RestoredDocument(OpenDocument.capture(tab), source));
    }
    if (targets.isEmpty()) {
      done.accept(List.of());
      return;
    }
    queue.submit(
        () -> targets.stream().map(RestoredDocument::read).toList(),
        reads -> finishRestored(reads, approved, keepHistory, done));
  }

  private record RestoredDocument(OpenDocument target, RestoredFiles.Source source) {
    RestoredRead read() {
      try {
        var written = source.text();
        var disk = target.read();
        if (disk.failure() != null) return new RestoredRead(target, null, null, disk.failure());
        // A read without a failure holds the file.
        var staged = Objects.requireNonNull(disk.staged());
        if (written.equals(staged.text())) return new RestoredRead(target, staged, null, null);
        return new RestoredRead(
            target, target.document().writtenSnapshot(written), staged.text(), null);
      } catch (IOException | RuntimeException failure) {
        return new RestoredRead(target, null, null, failure);
      }
    }
  }

  private record RestoredRead(
      OpenDocument target,
      StudioDocument.@Nullable ReloadSnapshot written,
      @Nullable String later,
      @Nullable Exception failure) {}

  private void finishRestored(
      List<RestoredRead> reads,
      TabRevisions approved,
      boolean keepHistory,
      Consumer<List<String>> done) {
    if (gate.closed()) return;
    var failures = new ArrayList<String>();
    for (var read : reads) {
      var target = read.target();
      var tab = target.tab();
      if (!stillOpen(tab, target.document())) continue;
      if (read.failure() != null) {
        failures.add(tab.editor.file() + ": " + read.failure().getMessage());
        continue;
      }
      // A restore drops history, while a saved proposal or a replay keeps it and lays newer typing
      // over what it wrote. No one approved a restore over an edit made since, so saving that one
      // asks, as over another program's change.
      boolean replace = approved.includes(tab) || !keepHistory && !holdsEdit(tab);
      // A read without a failure holds what the restore wrote.
      var written = Objects.requireNonNull(read.written());
      if (replace || keepHistory) {
        // Advance the saved version without replacing newer typing or its Undo history.
        tab.buffer.publishReload(written);
        if (replace) display.showRestored(tab, keepHistory);
        else display.refresh(tab);
      } else {
        // The tab now compares its text with the restored file. The document still expects the
        // file it read, so a save finds the difference.
        tab.buffer.saved(written.text());
        display.refresh(tab);
        observeDisk(tab, target.document(), written, DiskPolicy.PRESERVE_HISTORY);
      }
      if (read.later() != null) showDiskChange(tab, read.later());
    }
    gate.changed();
    done.accept(List.copyOf(failures));
  }

  private static boolean holdsEdit(Tab tab) {
    return tab.buffer.dirty() || tab.kit != null && tab.kit.editing();
  }

  static List<DiskRead> readRefusedReplay(
      Map<String, OpenDocument> targets, CheckpointStore.@Nullable Restoration completed) {
    // The normal restore publication reconciles the writes that reached disk.
    return targets.entrySet().stream()
        .filter(entry ->
            completed == null
                || (!completed.written().contains(entry.getKey())
                    && !completed.deleted().contains(entry.getKey())))
        .map(entry -> entry.getValue().read())
        .toList();
  }

  void showRefusedReplay(List<DiskRead> reads) {
    for (var read : reads) {
      // An unreadable file has no disk text to compare. The original refusal still applies.
      var staged = read.staged();
      if (staged == null) continue;
      var target = read.target();
      observeDisk(target.tab(), target.document(), staged, DiskPolicy.PRESERVE_HISTORY);
    }
  }

  void followDisk(SessionOperations operations) {
    rememberDiskRequest(DiskRequest.FOLLOW);
    startFollowingDisk(operations);
  }

  /// The manual refresh asks the engine to check after the open overlays have been reconciled.
  void refreshOpenFilesFromDisk(SessionOperations operations) {
    rememberDiskRequest(DiskRequest.REFRESH);
    startFollowingDisk(operations);
  }

  private void rememberDiskRequest(DiskRequest request) {
    if (pendingDisk != DiskRequest.REFRESH) pendingDisk = request;
  }

  void startFollowingDisk(SessionOperations operations) {
    if (gate.closing()) {
      pendingDisk = null;
      stopWaitingForDisk();
      return;
    }
    if (pendingDisk == null || readingDisk) return;
    if (gate.fileOperationBlocked()) {
      // File operations release availability after publication. Keep one request until then.
      if (diskWait == null)
        diskWait =
            new DiskWait(
                operations, operations.onAvailabilityChanged(() -> startFollowingDisk(operations)));
      return;
    }
    stopWaitingForDisk();
    var request = pendingDisk;
    pendingDisk = null;
    var decisions = new LinkedHashMap<OpenDocument, Long>();
    for (var tab : openFiles.all()) {
      decisions.put(OpenDocument.capture(tab), tab.buffer.diskDecisionRevision());
    }
    if (decisions.isEmpty()) {
      recheckAfterRefresh(request);
      return;
    }
    // A background read leaves Undo available. Only one read can await publication at a time.
    readingDisk = true;
    queue.read(
        () -> decisions.keySet().stream().map(OpenDocument::read).toList(),
        reloadDelivery,
        reads -> finishFollowingDisk(operations, request, decisions, reads));
  }

  private void stopWaitingForDisk() {
    if (diskWait == null) return;
    diskWait.unsubscribe().run();
    diskWait = null;
  }

  record OpenDocument(Tab tab, StudioDocument document) {
    static OpenDocument capture(Tab tab) {
      return new OpenDocument(tab, tab.buffer.document());
    }

    DiskRead read() {
      try {
        return new DiskRead(this, document.readReload(), null);
      } catch (IOException | RuntimeException failure) {
        return new DiskRead(this, null, failure);
      }
    }
  }

  record DiskRead(
      OpenDocument target,
      StudioDocument.@Nullable ReloadSnapshot staged,
      @Nullable Exception failure) {}

  private void finishFollowingDisk(
      SessionOperations operations,
      DiskRequest request,
      Map<OpenDocument, Long> decisions,
      List<DiskRead> reads) {
    try {
      if (gate.closing()) return;
      if (gate.fileOperationBlocked()) {
        // The next read must see the bytes after the operation, so discard this staged read.
        rememberDiskRequest(request);
        return;
      }
      if (publishDiskReads(decisions, reads)) rememberDiskRequest(request);
      else recheckAfterRefresh(request);
    } finally {
      readingDisk = false;
      startFollowingDisk(operations);
    }
  }

  private void recheckAfterRefresh(DiskRequest request) {
    if (request == DiskRequest.REFRESH && !gate.closed()) lsp.watchedFilesChanged();
  }

  /// Reports whether a later disk decision requires another read before the engine refresh.
  private boolean publishDiskReads(Map<OpenDocument, Long> decisions, List<DiskRead> reads) {
    boolean reloaded = false;
    boolean superseded = false;
    for (var read : reads) {
      var target = read.target();
      var tab = target.tab();
      if (!stillOpen(tab, target.document())) continue;
      // The reads are of the documents the decisions were taken from.
      var decision = Objects.requireNonNull(decisions.get(target));
      if (decision != tab.buffer.diskDecisionRevision()) {
        superseded = true;
        continue;
      }
      var staged = read.staged();
      tab.unreadable(staged == null);
      // A later change or restore can settle an unreadable file, including a deleted file.
      if (staged != null)
        reloaded |= settleDisk(tab, target.document(), staged) == DiskCheck.RELOADED;
    }
    display.followDocuments();
    if (reloaded) gate.changed();
    return superseded;
  }

  /// A read only applies to the original open document. Dirty text survives and the banner refers
  /// to the exact version that was observed.
  DiskCheck settleDisk(Tab tab, StudioDocument document, StudioDocument.ReloadSnapshot disk) {
    var prior = tab.buffer.conflict();
    var result = observeDisk(tab, document, disk, DiskPolicy.FOLLOW);
    if (tab.buffer.conflict() != prior) gate.changed();
    return result;
  }

  private DiskCheck observeDisk(
      Tab tab, StudioDocument document, StudioDocument.ReloadSnapshot disk, DiskPolicy policy) {
    if (gate.closed() || !stillOpen(tab, document)) return DiskCheck.SAME;
    var buffer = tab.buffer;
    var text = disk.text();
    boolean returned = document.holds(disk);
    // A file back to what the tab last read or saved leaves nothing to keep the text over.
    if (returned) keep(tab, null);
    if (returned || buffer.keptOver(text)) {
      refreshDiskChange(tab, null);
      return DiskCheck.SAME;
    }
    if (policy == DiskPolicy.FOLLOW) {
      boolean dirty = buffer.dirty();
      // A clean buffer may have a draft on Redo. An unresolved conflict protects that history.
      if (!dirty && buffer.conflict() == null) {
        buffer.publishReload(disk);
        display.showReloaded(tab);
        externalReload.accept(tab.editor.file(), text);
        return DiskCheck.RELOADED;
      }
      if (dirty && diskActivity.ownedElsewhere()) {
        keep(tab, text);
        refreshDiskChange(tab, null);
        return DiskCheck.SAME;
      }
    }
    refreshDiskChange(tab, text);
    return DiskCheck.CHANGED;
  }

  /// Keeps the tab's text over `version` of its file, or over none. Whether the tab holds unsaved
  /// work can turn on that, so the tab is shown again.
  private void keep(Tab tab, @Nullable String version) {
    if (!tab.buffer.keepOver(version)) return;
    display.refresh(tab);
    gate.changed();
  }

  private boolean stillOpen(Tab tab, StudioDocument expected) {
    return openFiles.contains(tab) && tab.buffer.document() == expected;
  }

  private void showDiskChange(Tab tab, @Nullable String disk) {
    if (refreshDiskChange(tab, disk)) gate.changed();
  }

  private boolean refreshDiskChange(Tab tab, @Nullable String disk) {
    if (!tab.buffer.showDiskChange(disk)) return false;
    display.refresh(tab);
    return true;
  }

  void keepVersion(@Nullable Tab tab) {
    if (tab == null || tab.buffer.diskChange() == null) return;
    tab.buffer.keepOver(tab.buffer.diskChange());
    showDiskChange(tab, null);
  }
}
