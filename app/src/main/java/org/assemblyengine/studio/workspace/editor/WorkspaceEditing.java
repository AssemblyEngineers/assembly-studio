package org.assemblyengine.studio.workspace.editor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.workspace.editor.EditorPanel.Tab;
import org.jspecify.annotations.Nullable;

/// Applies workspace edits to the site's files as one step each: the open tabs through the buffers
/// the editor gives, the closed files through their documents, on the file worker.
///
/// It owns a drawing's lifetime. A drawing tool's edits, and those of a module that joins while the
/// first edit is delivered, share one history step. The tabs they changed stay read-only until the
/// last owner releases, and only then is the step recorded. It also owns the settings files its
/// edits created, which a later edit that empties one removes again.
///
/// It records each applied edit as a step of the design history and replays it for undo and redo. A
/// replay that deletes a file closes its tab; a tab holding typing shared history must keep is
/// parked there until a redo makes the file again.
final class WorkspaceEditing {
  private static final String BUSY = "Studio couldn’t apply the edit while the editor was busy.";

  /// Why an edit cannot start while shared history replays a step.
  static final String REPLAYING = "Wait for the current file operation.";

  private final Path siteRoot;
  private final StudioDocument.WorldSite site;
  private final Supplier<List<Path>> designFiles;
  private final EditorFileQueue queue;
  private final DiskActivity disk;
  private final EditorGate gate;
  private final OpenFiles files;
  private final TabBuffers buffers;
  private final DesignHistory history;
  private final Consumer<Tab> close;

  // The worker edit and a synchronous finish listener's requests share both the native editor
  // compound edit and the workspace undo. Hold only affected buffers while a joined request is
  // checked off the EDT, so typing can never leak into that compound edit.
  private @Nullable Drawing drawing;

  // WorkspaceEditApplier writes it on the file worker.
  private final Set<Path> createdSettings = ConcurrentHashMap.newKeySet();

  /// @param designFiles the site's design files as last listed
  /// @param close closes a tab without asking, as the editor does for a file a replay deleted
  WorkspaceEditing(
      StudioDocument.WorldSite site,
      Supplier<List<Path>> designFiles,
      EditorFileQueue queue,
      DiskActivity disk,
      EditorGate gate,
      OpenFiles files,
      TabBuffers buffers,
      DesignHistory history,
      Consumer<Tab> close) {
    this.site = site;
    siteRoot = site.root();
    this.designFiles = designFiles;
    this.queue = queue;
    this.disk = disk;
    this.gate = gate;
    this.files = files;
    this.buffers = buffers;
    this.history = history;
    this.close = close;
  }

  /// An edit from a drawing tool that joins the editor's undo history, held open until every owner
  /// releases it.
  final class Drawing {
    private final Set<Tab> held = new HashSet<>();
    private final String title;
    private WorkspaceEditApplier.@Nullable Applied result;
    private int owners = 1;
    private boolean delivering;

    private Drawing(String title) {
      this.title = title;
    }

    void apply(WorkspaceEdit edit, Consumer<WorkspaceEditApplier.Outcome> done) {
      apply(edit, done, false);
    }

    private void apply(
        WorkspaceEdit edit, Consumer<WorkspaceEditApplier.Outcome> done, boolean printed) {
      WorkspaceEditing.this.apply(
          edit,
          outcome -> {
            if (outcome instanceof WorkspaceEditApplier.Applied applied
                && !applied.files().isEmpty())
              result = result == null ? applied : result.followedBy(applied);
            done.accept(outcome);
          },
          this,
          printed);
    }

    void release() {
      if (--owners != 0) return;
      for (var tab : held) gate.release(tab);
      drawing = null;
      held.clear();
      if (result != null) remember(title, result);
    }

    /// Whether this is the drawing still in progress.
    boolean active() {
      return drawing == this;
    }

    boolean holds(Tab tab) {
      return held.contains(tab);
    }

    /// Makes a tab this drawing changed read-only until the last owner releases.
    void hold(Tab tab) {
      if (held.add(tab)) gate.hold(tab);
    }
  }

  /// Whether a drawing is in progress.
  boolean drawing() {
    return drawing != null;
  }

  /// Whether a drawing in progress holds `tab` read-only.
  boolean holds(Tab tab) {
    return drawing != null && drawing.holds(tab);
  }

  /// Takes typing away from every open tab while a format or file operation holds them, or gives it
  /// back. A tab a drawing in progress holds stays read-only until the drawing releases it.
  void tabsEditable(boolean enabled) {
    for (var tab : files.all()) {
      tab.held = !enabled || holds(tab);
      gate.refresh(tab, enabled);
    }
  }

  /// The drawing being delivered, with one more owner who must release it, or null outside its
  /// delivery.
  @Nullable Drawing join() {
    if (drawing == null || !drawing.delivering) return null;
    drawing.owners++;
    return drawing;
  }

  void applyDrawing(WorkspaceEdit edit, String title, Consumer<WorkspaceEditApplier.Outcome> done) {
    if (drawing != null || history.replaying()) {
      done.accept(new WorkspaceEditApplier.Refused("Wait for the current drawing to finish."));
      return;
    }
    var group = new Drawing(title);
    drawing = group;
    group.apply(
        edit,
        outcome -> {
          group.delivering = outcome instanceof WorkspaceEditApplier.Applied;
          try {
            done.accept(outcome);
          } finally {
            group.delivering = false;
            group.release();
          }
        },
        true);
  }

  /// Applies an edit as one named history step.
  ///
  /// @param printed whether the edit's text is the engine's printed design
  void apply(
      WorkspaceEdit edit,
      String title,
      Consumer<WorkspaceEditApplier.Outcome> done,
      boolean printed) {
    apply(edit, title, done, printed, null);
  }

  /// Applies an edit through `applier` as one named history step. A null applier uses the open tabs
  /// and the settings files this owner created.
  void apply(
      WorkspaceEdit edit,
      String title,
      Consumer<WorkspaceEditApplier.Outcome> done,
      boolean printed,
      @Nullable WorkspaceEditApplier applier) {
    if (history.replaying()) {
      done.accept(new WorkspaceEditApplier.Refused(REPLAYING));
      return;
    }
    Consumer<WorkspaceEditApplier.Outcome> remember =
        outcome -> {
          if (outcome instanceof WorkspaceEditApplier.Applied applied && !applied.files().isEmpty())
            remember(title, applied);
          done.accept(outcome);
        };
    if (applier == null) apply(edit, remember, null, printed);
    else apply(edit, remember, null, printed, applier, false);
  }

  /// Records an applied edit as one step of the design history, which undo and redo replay.
  DesignHistory.Step remember(String title, WorkspaceEditApplier.Applied edit) {
    var step =
        new DesignHistory.Step(
            title,
            edit.files(),
            (redo, discard, done) -> replay(title, edit, redo, done),
            () -> {},
            edit.textOnly(),
            null);
    history.remember(step);
    return step;
  }

  private void replay(
      String title,
      WorkspaceEditApplier.Applied edit,
      boolean redo,
      Consumer<@Nullable String> done) {
    boolean textOnly = edit.textOnly();
    var tabsToPark =
        textOnly
            ? List.<Tab>of()
            : files.all().stream().filter(tab -> history.shouldPark(tab.editor)).toList();
    tabsEditable(false);
    queue.submit(deliver -> {
      var result = edit.replay(redo, title);
      var gone =
          textOnly || result.refusal().isPresent()
              ? List.<Path>of()
              : result.diskWrites().stream()
                  .filter(file -> !Files.exists(siteRoot.resolve(file), LinkOption.NOFOLLOW_LINKS))
                  .toList();
      deliver.accept(
          SwingUtilities::invokeLater,
          () -> {
            if (result.refusal().isEmpty()) {
              if (!textOnly) filesReplayed(edit.files(), gone, tabsToPark, result.diskWrites());
              // The engine hears of every file the replay wrote, made or removed from here.
              disk.written(result.diskWrites());
            } else disk.recheck();
            tabsEditable(true);
            done.accept(result.refusal().orElse(null));
          });
    });
  }

  /// Publishes file creation and deletion before shared history moves the editor cursors.
  private void filesReplayed(
      List<Path> edited, List<Path> gone, List<Tab> tabsToPark, List<Path> writes) {
    var deleted = new HashSet<>(gone);
    var reopened =
        history.reopenReplayEditors(Set.copyOf(writes), DesignHistory.ReopenReason.RECREATED);
    for (var editor : reopened) deleted.remove(editor.file());
    // The transaction detaches a tab for rollback before it removes the file. Only a committed
    // deletion transfers ownership of the tab and its source history to shared history.
    for (var tab : tabsToPark) {
      if (!files.isDetached(tab)) continue;
      deleted.add(tab.editor.file());
      parkDetached(tab);
    }
    for (var tab : List.copyOf(files.all()))
      if (deleted.contains(tab.editor.file())) close.accept(tab);
    // The engine hears of the files made and removed with the rest of the replay's writes.
    boolean listed = false;
    for (var file : edited) {
      if (deleted.contains(file)) {
        history.replayedRevision(file, null);
        listed = true;
      } else if (!designFiles.get().contains(file) && file.toString().endsWith(".ae"))
        listed = true;
    }
    if (listed) disk.filesChanged();
  }

  private void parkDetached(Tab tab) {
    files.forgetDetached(tab);
    var deletedText = tab.buffer.liveText();
    history.parkDeletedDraft(
        tab.editor,
        reason -> {
          if (reason == DesignHistory.ReopenReason.RECREATED) {
            // The workspace edit recreated the exact text checked at detachment. A disk read
            // could adopt an outside replacement as the next save's baseline.
            tab.buffer.publishReload(tab.buffer.document().writtenSnapshot(deletedText));
            history.replayedRevision(tab.editor.file(), deletedText);
          }
          buffers.reopen(tab);
        });
    tab.buffer.removedDuringEdit();
  }

  /// An open file's buffer as an edit outside a drawing sees it. Callable from any thread.
  Optional<WorkspaceEditApplier.OpenBuffer> openBuffer(Path file) {
    return buffers.open(file, null);
  }

  /// An applier over `buffers` that may remove the settings files this owner's edits created.
  WorkspaceEditApplier applier(WorkspaceEditApplier.OpenBuffers buffers) {
    return new WorkspaceEditApplier(site, buffers, createdSettings);
  }

  boolean isWorld() {
    return site.world().isPresent();
  }

  StudioDocument open(Path file) throws IOException {
    return site.world().isPresent()
        ? StudioDocument.openWorld(site, file)
        : StudioDocument.openInSite(siteRoot, file);
  }

  private void apply(
      WorkspaceEdit edit,
      Consumer<WorkspaceEditApplier.Outcome> done,
      @Nullable Drawing group,
      boolean printed) {
    var applier = applier(file -> buffers.open(file, group));
    apply(edit, done, group, printed, applier, true);
  }

  private void apply(
      WorkspaceEdit edit,
      Consumer<WorkspaceEditApplier.Outcome> done,
      @Nullable Drawing group,
      boolean printed,
      WorkspaceEditApplier applier,
      boolean publishDiskEffects) {
    var waiting = gate.restoreReason();
    if (waiting != null) {
      done.accept(new WorkspaceEditApplier.Refused(waiting));
      return;
    }
    if (gate.closed() || gate.busy() || drawing != group) {
      done.accept(new WorkspaceEditApplier.Refused(BUSY));
      return;
    }
    queue.submit(deliver -> {
      WorkspaceEditApplier.Outcome outcome;
      try {
        var blocked = gate.restoreReason();
        if (blocked != null) outcome = new WorkspaceEditApplier.Refused(blocked);
        else outcome = printed ? applier.applyPrinted(edit) : applier.apply(edit);
      } catch (RuntimeException e) {
        outcome =
            new WorkspaceEditApplier.Refused(
                "Studio couldn’t apply the design edit.", e.toString());
      }
      var result = outcome;
      deliver.accept(
          SwingUtilities::invokeLater,
          () -> {
            if (publishDiskEffects) {
              if (result instanceof WorkspaceEditApplier.Applied applied)
                disk.written(applied.diskWrites());
              else disk.recheck();
            }
            done.accept(result);
          });
    });
  }
}
