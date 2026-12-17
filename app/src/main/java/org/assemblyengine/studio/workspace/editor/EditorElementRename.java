package org.assemblyengine.studio.workspace.editor;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.documents.WorkspaceEditApplier.Refused;
import org.assemblyengine.studio.lsp.LanguageServer;

/// Owns the editor's request from declaration admission through publication and history. Only the
/// file worker applies it. The selection is a result of a commit, never evidence for its subject.
public final class EditorElementRename {
  private static final String CHANGED =
      "The declaration changed. Check its design file, then submit Rename again.";
  private static final String CLOSED = "The workspace is closed.";
  private static final String BUSY = "Wait for the current design edit to finish.";

  private final EditorPanel editor;
  private final Path site;
  private final LanguageServer lsp;
  private final SessionOperations operations;
  private Opening opening;
  private volatile boolean closed;

  EditorElementRename(
      EditorPanel editor, Path site, LanguageServer lsp, SessionOperations operations) {
    this.editor = editor;
    this.site = site;
    this.lsp = lsp;
    this.operations = operations;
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
    static Binding read(LanguageServer lsp, Source source, String name, Path file) {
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
      Binding original, String name, BiConsumer<String, Path> select, Consumer<Refused> done) {
    RetainedDeclaration declaration() {
      return original.declaration();
    }
  }

  boolean awaitingSource() {
    return opening != null;
  }

  void start(
      LanguageServer.Element element,
      LanguageServer.ElementKey confirmedKey,
      Source confirmedSource,
      String name,
      BiConsumer<String, Path> select,
      Consumer<Refused> done) {
    var problem = ElementRename.nameProblem(element.name(), name, lsp.elements());
    if (problem == null) problem = editor.elementRenameUnavailableReason();
    if (problem != null) {
      done.accept(new Refused(problem));
      return;
    }
    var file = Path.of(element.path());
    Source source;
    try {
      source = confirmedSource == null ? Source.capture(lsp, site, file) : confirmedSource;
    } catch (IOException | RuntimeException failure) {
      done.accept(refusal(failure, Direction.RENAME));
      return;
    }
    var binding = Binding.read(lsp, source, element.name(), file);
    if (binding == null
        || !source.disk().root().equals(site)
        || !source.disk().file().equals(file)
        || !binding.declaration().matches(element)
        || confirmedKey != null && !confirmedKey.equals(binding.declaration().key())) {
      done.accept(new Refused(CHANGED));
      return;
    }
    var request = new Request(binding, name, select, done);
    if (editor.renameTab(file) != null) acquire(request, binding);
    else {
      var pending = new Opening(request);
      opening = pending;
      editor.openRenameDeclaration(
          binding.declaration(), () -> binding.current(lsp), pending::opened, pending::unavailable);
    }
  }

  private final class Opening {
    private final Request request;
    private Runnable unsubscribe = () -> {};
    private EditorPanel.Tab tab;
    private long editRevision;
    private long openCheck;
    private Map<String, Integer> versions;

    Opening(Request request) {
      this.request = request;
    }

    void opened() {
      if (opening != this) return;
      var file = request.declaration().file();
      tab = editor.renameTab(file);
      if (tab == null) {
        unavailable();
        return;
      }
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
          || tab != editor.renameTab(declaration.file())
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
    var problem = editor.elementRenameUnavailableReason();
    if (problem != null) {
      request.done().accept(new Refused(problem));
      return;
    }
    var saved = new HashMap<Path, String>();
    for (var tab : editor.openTabs()) saved.put(tab.editor.file(), tab.buffer.savedText());
    write(
        Direction.RENAME,
        () -> {
          requireBinding(binding);
          binding.source().disk().verify();
          var edit =
              ElementRename.prepare(
                  site,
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

  private enum Direction {
    RENAME,
    UNDO,
    REDO;

    boolean forward() {
      return this != UNDO;
    }
  }

  private void replay(
      Committed rename, boolean redo, DesignHistory.Discard discard, Consumer<String> done) {
    if (editor.renameWriteBlocked() || awaitingSource()) {
      done.accept(BUSY);
      return;
    }
    var edit = rename.edit();
    for (var tab : editor.openTabs()) {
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
    write(
        redo ? Direction.REDO : Direction.UNDO,
        () -> new Written(rename, edit.replay(redo, discard, this::requireOpen)),
        problem -> done.accept(problem == null ? null : problem.message()));
  }

  @FunctionalInterface
  private interface Write {
    Written run() throws IOException;
  }

  private record Result(Written written, Refused failure) {}

  private void write(Direction direction, Write work, Consumer<Refused> done) {
    editor.setRenameWriting(true);
    try {
      editor.siteIo(() -> attempt(direction, work), result -> finish(direction, result, done));
    } catch (RuntimeException failure) {
      finish(direction, new Result(null, refusal(failure, direction)), done);
      return;
    }
    editor.notifyStateChanged();
  }

  private static Result attempt(Direction direction, Write work) {
    try {
      return new Result(work.run(), null);
    } catch (IOException | RuntimeException failure) {
      return new Result(null, refusal(failure, direction));
    }
  }

  private void finish(Direction direction, Result result, Consumer<Refused> done) {
    if (closed) {
      if (direction == Direction.RENAME) done.accept(result.failure());
      return;
    }
    try {
      if (result.written() != null) publish(direction, result.written());
      else editor.recheckSiteFiles();
    } finally {
      editor.setRenameWriting(false);
      editor.notifyStateChanged();
      done.accept(result.failure());
    }
  }

  private void publish(Direction direction, Written written) {
    var rename = written.rename();
    var edit = rename.edit();
    boolean initial = direction == Direction.RENAME;
    editor.publishRenameFiles(edit, written.documents(), !initial, direction.forward());
    if (initial) editor.selectPath(rename.file());
    rename.select().accept(direction.forward() ? edit.newName() : edit.oldName(), rename.file());
    lsp.watchedFilesChanged();
    // Named data and annotations are outside the design file edit list.
    editor.recheckSiteFiles();
    if (initial)
      editor.rememberHistory(
          "Rename " + edit.oldName(),
          edit.files(),
          (redo, discard, done) -> replay(rename, redo, discard, done),
          () -> {},
          edit::checkDiscard);
  }

  private static Refused refusal(Exception failure, Direction direction) {
    if (direction != Direction.RENAME)
      return new Refused(
          failure instanceof IOException
              ? failure.getMessage()
              : "Studio couldn’t "
                  + (direction == Direction.UNDO ? "undo" : "redo")
                  + " the rename. Check the design and try again.");
    boolean known = failure instanceof ElementRename.Refusal;
    var details = new StringWriter();
    if (!known || failure.getCause() != null || failure.getSuppressed().length > 0)
      failure.printStackTrace(new PrintWriter(details));
    return new Refused(
        known ? failure.getMessage() : "Studio couldn’t rename the element.",
        details.getBuffer().isEmpty() ? null : details.toString(),
        failure instanceof ElementRename.Refusal refusal ? refusal.command() : null);
  }
}
