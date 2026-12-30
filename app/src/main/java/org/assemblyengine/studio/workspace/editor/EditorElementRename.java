package org.assemblyengine.studio.workspace.editor;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.documents.WorkspaceEditApplier.Refused;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.jspecify.annotations.Nullable;

/// Owns the editor's request from declaration admission through publication and history. Only the
/// file worker applies it. The selection is a result of a commit, never evidence for its subject.
public final class EditorElementRename {
  private static final String CHANGED =
      "The declaration changed. Check its design file, then submit Rename again.";
  private static final String CLOSED = "The workspace is closed.";
  private static final String BUSY = "Wait for the current design edit to finish.";

  /// What a rename asks of the editor that shows its files. Calls are made on the event thread.
  interface Writes {
    /// Puts the written documents in the open tabs that show them.
    ///
    /// @param replay whether this is an undo or redo, which shared history records the text of
    /// @param forward whether the files now hold the new name
    void publish(
        ElementRename edit, Map<Path, StudioDocument> documents, boolean replay, boolean forward);

    /// Selects the tab of the file that declares the renamed element.
    void select(Path file);

    /// Records a finished rename as one step of the design history.
    void remember(
        String title,
        Collection<Path> files,
        DesignHistory.Replay replay,
        DesignHistory.CheckDiscard checkDiscard);

    /// Opens the declaration's file at the declaration, for a rename that starts before it is open.
    void openDeclaration(
        RetainedDeclaration declaration,
        BooleanSupplier current,
        Runnable opened,
        Runnable refused);
  }

  /// Hears of each rename, undo and redo on the event thread before it changes a file.
  @FunctionalInterface
  public interface Listener {
    /// @return told when the files are written, with whether they now hold the name `to`
    Consumer<Boolean> renaming(Path file, String from, String to);
  }

  private final StudioDocument.WorldSite site;
  private final LanguageServer lsp;
  private final SessionOperations operations;
  private final EditorFileQueue queue;
  private final OpenFiles files;
  private final DiskActivity disk;
  private final EditorGate gate;
  private final WorkspaceEditing editing;
  private final Writes writes;
  private Listener listener = (file, from, to) -> written -> {};
  private @Nullable Opening opening;
  private volatile boolean closed;

  EditorElementRename(
      StudioDocument.WorldSite site,
      LanguageServer lsp,
      SessionOperations operations,
      EditorFileQueue queue,
      OpenFiles files,
      DiskActivity disk,
      EditorGate gate,
      WorkspaceEditing editing,
      Writes writes) {
    this.site = site;
    this.lsp = lsp;
    this.operations = operations;
    this.queue = queue;
    this.files = files;
    this.disk = disk;
    this.gate = gate;
    this.editing = editing;
    this.writes = writes;
  }

  void onRename(Listener listener) {
    this.listener = listener;
  }

  /// Why no rename can start now, or null.
  @Nullable String unavailableReason() {
    if (site.world().isPresent())
      return "Studio can’t rename elements in a world. Renaming requires moving saved solves and"
          + " private files with their bindings.";
    if (awaitingSource() || blocked()) return BUSY;
    if (files.hasUnsavedDesign()) return "Save all design files before renaming an element.";
    return null;
  }

  /// The design source a rename starts from: the engine connection, its source revision and the
  /// file on disk. A rename applies only while all three still match.
  public record Source(long connection, long sourceRevision, ElementRename.FileRevision disk) {
    public static Source capture(LanguageServer lsp, Path site, Path file) throws IOException {
      // Take metadata before an open can load replacement bytes. The worker verifies it and
      // reads the saved text, so a recheck of an overlay alone cannot establish continuity.
      return new Source(
          lsp.connectionGeneration(),
          lsp.designSourceRevision(),
          ElementRename.observeDesign(site, file));
    }

    public boolean current(LanguageServer lsp) {
      return connection == lsp.connectionGeneration()
          && sourceRevision == lsp.designSourceRevision();
    }
  }

  private record Binding(
      Source source,
      RetainedDeclaration declaration,
      long elementsRevision,
      Map<String, Integer> versions) {
    static @Nullable Binding read(LanguageServer lsp, Source source, String name, Path file) {
      long revision = lsp.elementsRevision();
      var versions = lsp.fileVersions();
      var declaration = RetainedDeclaration.find(lsp, name, file);
      return declaration != null
              && source.current(lsp)
              && revision == lsp.elementsRevision()
              && versions.equals(lsp.fileVersions())
              && !lsp.checkingDesign()
          ? new Binding(source, declaration, revision, versions)
          : null;
    }

    boolean current(LanguageServer lsp) {
      var current = read(lsp, source, declaration.element().name(), declaration.file());
      return current != null
          && elementsRevision == current.elementsRevision()
          && versions.equals(current.versions())
          && declaration.key().equals(current.declaration().key())
          && declaration.sameDeclarationSpan(current.declaration());
    }
  }

  private record Request(
      Binding original,
      String name,
      BiConsumer<String, Path> select,
      Consumer<@Nullable Refused> done) {
    RetainedDeclaration declaration() {
      return original.declaration();
    }
  }

  boolean awaitingSource() {
    return opening != null;
  }

  void start(
      LanguageServer.Element element,
      LanguageServer.@Nullable ElementKey confirmedKey,
      @Nullable Source confirmedSource,
      String name,
      BiConsumer<String, Path> select,
      Consumer<@Nullable Refused> done) {
    var problem = ElementRename.nameProblem(element.name(), name, lsp.elements());
    if (problem == null) problem = unavailableReason();
    if (problem != null) {
      done.accept(new Refused(problem));
      return;
    }
    var file = Path.of(element.path());
    Source source;
    try {
      source = confirmedSource == null ? Source.capture(lsp, site.root(), file) : confirmedSource;
    } catch (IOException | RuntimeException failure) {
      done.accept(refusal(failure, Direction.RENAME));
      return;
    }
    var binding = Binding.read(lsp, source, element.name(), file);
    if (binding == null
        || !source.disk().root().equals(site.root())
        || !source.disk().file().equals(file)
        || !binding.declaration().matches(element)
        || confirmedKey != null && !confirmedKey.equals(binding.declaration().key())) {
      done.accept(new Refused(CHANGED));
      return;
    }
    var request = new Request(binding, name, select, done);
    if (files.tab(file) != null) acquire(request, binding);
    else {
      var pending = new Opening(request);
      opening = pending;
      writes.openDeclaration(
          binding.declaration(), () -> binding.current(lsp), pending::opened, pending::unavailable);
    }
  }

  private final class Opening {
    private final Request request;
    private Runnable unsubscribe = () -> {};

    @SuppressWarnings("NullAway.Init") // opened sets it before the first check.
    private EditorPanel.Tab tab;

    private long editRevision;
    private long openCheck;

    @SuppressWarnings("NullAway.Init") // opened sets it before the first check.
    private Map<String, Integer> versions;

    Opening(Request request) {
      this.request = request;
    }

    void opened() {
      if (opening != this) return;
      var file = request.declaration().file();
      var found = files.tab(file);
      if (found == null) {
        unavailable();
        return;
      }
      tab = found;
      editRevision = tab.buffer.editRevision();
      versions = lsp.fileVersions();
      openCheck = lsp.designCheckRevision();
      operations.whenIdle(this::afterOpen);
    }

    private void afterOpen() {
      if (opening != this) return;
      unsubscribe = lsp.onChange(() -> SwingUtilities.invokeLater(this::checked));
      checked();
    }

    private void checked() {
      if (opening != this) return;
      var original = request.original();
      var declaration = original.declaration();
      var path = declaration.key().path();
      var others = new HashMap<>(versions);
      others.remove(path);
      if (!original.source().current(lsp)
          || tab != files.tab(declaration.file())
          || editRevision != tab.buffer.editRevision()
          || !versions.equals(lsp.fileVersions())
          || openCheck != lsp.designCheckRevision()
          || !original.versions().equals(others)) {
        refuse(CHANGED);
        return;
      }
      if (lsp.checkingDesign()) return;
      // didOpen changes the binding, even for the same bytes. Only this overlay may be added,
      // and the checked declaration must still occupy its original span with its original kind.
      var checked =
          Binding.read(lsp, original.source(), declaration.element().name(), declaration.file());
      if (checked == null
          || openCheck != lsp.designCheckRevision()
          || !versions.equals(checked.versions())
          || !versions.containsKey(path) && !declaration.key().equals(checked.declaration().key())
          || !declaration.sameDeclarationSpan(checked.declaration())) {
        refuse(CHANGED);
        return;
      }
      retire();
      acquire(request, checked);
    }

    void unavailable() {
      var declaration = request.declaration();
      refuse(
          request.original().source().current(lsp)
              ? "Studio couldn’t open "
                  + declaration.file()
                  + " to rename "
                  + declaration.element().name()
                  + "."
              : CHANGED);
    }

    void refuse(String message) {
      if (opening != this) return;
      retire();
      request.done().accept(new Refused(message));
    }

    private void retire() {
      opening = null;
      unsubscribe.run();
    }
  }

  void close() {
    closed = true;
    if (opening != null) opening.refuse(CLOSED);
  }

  private void acquire(Request request, Binding binding) {
    var problem = unavailableReason();
    if (problem != null) {
      request.done().accept(new Refused(problem));
      return;
    }
    var saved = new HashMap<Path, String>();
    for (var tab : files.all()) saved.put(tab.editor.file(), tab.buffer.savedText());
    var ended =
        listener.renaming(
            binding.declaration().file(), binding.declaration().element().name(), request.name());
    write(
        Direction.RENAME,
        () -> {
          requireBinding(binding);
          binding.source().disk().verify();
          var edit =
              ElementRename.prepare(
                  site.root(),
                  lsp,
                  binding.declaration().element(),
                  request.name(),
                  saved,
                  binding.source().connection());
          var rename = new Committed(edit, binding.declaration().file(), request.select());
          return new Written(
              rename,
              edit.commit(() -> {
                requireBinding(binding);
                binding.source().disk().verify();
              }));
        },
        ended,
        request.done());
  }

  private void requireBinding(Binding binding) throws ElementRename.Refusal {
    requireOpen();
    if (!binding.current(lsp))
      throw new ElementRename.Refusal(
          "The design changed while Studio looked for references. Submit Rename again.");
  }

  private void requireOpen() throws ElementRename.Refusal {
    if (closed) throw new ElementRename.Refusal(CLOSED);
  }

  private record Committed(ElementRename edit, Path file, BiConsumer<String, Path> select) {}

  private record Written(Committed rename, Map<Path, StudioDocument> documents) {}

  enum Direction {
    RENAME,
    UNDO,
    REDO;

    boolean forward() {
      return this != UNDO;
    }
  }

  private void replay(
      Committed rename,
      boolean redo,
      DesignHistory.@Nullable Discard discard,
      Consumer<@Nullable String> done) {
    if (blocked() || awaitingSource()) {
      done.accept(BUSY);
      return;
    }
    var edit = rename.edit();
    for (var tab : files.all()) {
      var file = tab.editor.file();
      if (!edit.files().contains(file)) continue;
      if (!edit.expected(file, redo).equals(tab.buffer.liveText()) || tab.buffer.dirty()) {
        done.accept(
            "Studio can’t "
                + (redo ? "redo" : "undo")
                + " Rename "
                + edit.oldName()
                + " because "
                + file
                + " has changed. Your changes are kept.");
        return;
      }
    }
    var ended =
        listener.renaming(
            rename.file(),
            redo ? edit.oldName() : edit.newName(),
            redo ? edit.newName() : edit.oldName());
    write(
        redo ? Direction.REDO : Direction.UNDO,
        () -> new Written(rename, edit.replay(redo, discard, this::requireOpen)),
        ended,
        problem -> done.accept(problem == null ? null : problem.message()));
  }

  @FunctionalInterface
  private interface Write {
    Written run() throws IOException;
  }

  private record Result(@Nullable Written written, @Nullable Refused failure) {}

  private void write(
      Direction direction, Write work, Consumer<Boolean> ended, Consumer<@Nullable Refused> done) {
    setWriting(true);
    try {
      queue.submit(
          () -> attempt(direction, work), result -> finish(direction, result, ended, done));
    } catch (RuntimeException failure) {
      finish(direction, new Result(null, refusal(failure, direction)), ended, done);
      return;
    }
    gate.changed();
  }

  /// Whether another file operation, or the editor closing, keeps a rename from writing now.
  private boolean blocked() {
    return gate.restoreReason() != null
        || gate.closing()
        || gate.busy()
        || editing.drawing()
        || operations.pending();
  }

  /// Holds the editor's tabs read-only while a rename writes, and gives them back after.
  private void setWriting(boolean writing) {
    gate.setBusy(writing);
    editing.tabsEditable(!writing);
  }

  private static Result attempt(Direction direction, Write work) {
    try {
      return new Result(work.run(), null);
    } catch (IOException | RuntimeException failure) {
      return new Result(null, refusal(failure, direction));
    }
  }

  private void finish(
      Direction direction,
      Result result,
      Consumer<Boolean> ended,
      Consumer<@Nullable Refused> done) {
    if (closed) {
      if (direction == Direction.RENAME) done.accept(result.failure());
      return;
    }
    try {
      if (result.written() != null) publish(direction, result.written());
      else disk.recheck();
    } finally {
      ended.accept(result.written() != null);
      setWriting(false);
      gate.changed();
      done.accept(result.failure());
    }
  }

  private void publish(Direction direction, Written written) {
    var rename = written.rename();
    var edit = rename.edit();
    boolean initial = direction == Direction.RENAME;
    writes.publish(edit, written.documents(), !initial, direction.forward());
    if (initial) writes.select(rename.file());
    rename.select().accept(direction.forward() ? edit.newName() : edit.oldName(), rename.file());
    // The open tabs now hold the written text, which Studio reported as their saves. The engine
    // hears of the closed design files here, as a source edit.
    disk.reportToEngine(
        written.documents().keySet().stream().filter(file -> files.tab(file) == null).toList());
    // Named data and annotations are outside the design file edit list, and moved, not written:
    // the engine reads the site again for them.
    lsp.watchedFilesChanged();
    disk.recheck();
    if (initial)
      writes.remember(
          "Rename " + edit.oldName(),
          edit.files(),
          (redo, discard, done) -> replay(rename, redo, discard, done),
          edit::checkDiscard);
  }

  static Refused refusal(Exception failure, Direction direction) {
    if (failure instanceof NewerWorld.Refused) return new Refused(NewerWorld.SENTENCE);
    if (direction != Direction.RENAME) {
      // Undo and redo read a missing message as success, so a failure always has one.
      var said = failure instanceof IOException ? failure.getMessage() : null;
      return new Refused(
          said != null
              ? said
              : "Studio couldn’t "
                  + (direction == Direction.UNDO ? "undo" : "redo")
                  + " the rename. Check the design and try again.");
    }
    boolean known = failure instanceof ElementRename.Refusal;
    var details = new StringWriter();
    if (!known || failure.getCause() != null || failure.getSuppressed().length > 0)
      failure.printStackTrace(new PrintWriter(details));
    var said = known ? failure.getMessage() : null;
    return new Refused(
        said != null ? said : "Studio couldn’t rename the element.",
        details.getBuffer().isEmpty() ? null : details.toString(),
        failure instanceof ElementRename.Refusal refusal ? refusal.command() : null);
  }
}
