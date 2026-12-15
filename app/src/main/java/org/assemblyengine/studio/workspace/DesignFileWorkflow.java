package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.NewDesignFile;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.view3d.ElementDiscovery;

/// Creates and publishes a site's design files, including those made when moving a block. All
/// prompts and publication are owned by one workspace on the event thread.
final class DesignFileWorkflow {
  private static final Pattern BLOCK_HEAD =
      Pattern.compile("^\\s*[a-z_]+\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*\\{");

  private final WorkspaceView workspace;
  private final DemoSite site;
  private final SiteTree tree;
  private final ElementDiscovery elements;
  private final EditorPanel editor;
  private final LanguageServer lsp;
  private final StatusBar status;
  private DialogScaffold open;
  private boolean closed;

  DesignFileWorkflow(
      WorkspaceView workspace, DemoSite site, SiteTree tree, ElementDiscovery elements) {
    this.workspace = workspace;
    this.site = site;
    this.tree = tree;
    this.elements = elements;
    editor = workspace.editorPanel();
    lsp = site.lsp();
    status = workspace.statusBar();
  }

  String creationUnavailableReason() {
    if (closed) return "This site is closed.";
    if (site.isDemo()) return "Creating a design file requires a local site.";
    if (editor.isBusy()) return "Wait for the current file operation.";
    // A file that appears during a turn or an open review would be counted as the agent's change.
    if (workspace.agentWriting())
      return "Wait for the agent to finish before creating a design file.";
    var proposals = workspace.proposals();
    if (proposals != null && proposals.isOpen())
      return "Finish the open review before creating a design file.";
    return null;
  }

  void create() {
    createNamed("");
  }

  void createInFolder(Path folder) {
    var prefix = folder == null ? "" : folder.toString().replace('\\', '/') + "/";
    // Site tree rows under data and other reserved directories start at the site root.
    createNamed(
        NewDesignFile.spelled(prefix + "name") instanceof NewDesignFile.Accepted ? prefix : "");
  }

  private void createNamed(String suggested) {
    if (!canAskToCreate()) return;
    createAsk.ask(suggested, this::creationUnavailableReason, editor::siteIo, this::created);
  }

  void addExample() {
    if (!canAskToCreate()) return;
    showCreation(
        NewDesignFileDialog.exampleScaffold(
            site.root(),
            this::creationUnavailableReason,
            editor::siteIo,
            bounds -> ExampleDesign.text(bounds, workspace.view3dPane()::surface),
            this::created,
            this::leftOnDisk));
  }

  private boolean canAskToCreate() {
    if (closed || raiseOpenDialog()) return false;
    var reason = creationUnavailableReason();
    if (reason == null) return true;
    status.message(reason);
    return false;
  }

  void moveToNew(String suggested, LanguageServer.Diagnostic finding) {
    askMove(seen(finding), suggested, null, null);
  }

  /// Moves immediately if saving the two files would save no unconfirmed edits.
  void moveToExisting(Path file, LanguageServer.Diagnostic finding) {
    if (closed) return;
    var move = seen(finding);
    if (editor.unsavedBeforeMove(List.of(move.source(), file)) != null) {
      askMove(move, "", file, null);
      return;
    }
    moveBlock(move, file, false, false, reason -> askMove(move, "", file, reason), ignored -> {});
  }

  /// Remembers the finding's version before asking, since the check in flight at submission may be
  /// for another file. The editor verifies the finding again before applying the move.
  private record Seen(LanguageServer.Diagnostic finding, boolean checking, Integer version) {
    Path source() {
      return Path.of(finding.file());
    }

    boolean stale(LanguageServer lsp) {
      return checking || !Objects.equals(version, lsp.fileVersions().get(finding.file()));
    }
  }

  private Seen seen(LanguageServer.Diagnostic finding) {
    return new Seen(finding, lsp.checkingDesign(), lsp.fileVersions().get(finding.file()));
  }

  private void askMove(Seen move, String suggested, Path existing, String problem) {
    if (closed || raiseOpenDialog()) return;
    boolean create = existing == null;
    var unsaved =
        editor.unsavedBeforeMove(
            create ? List.of(move.source()) : List.of(move.source(), existing));
    moveAsk.ask(
        new MoveBlockRequest(suggested, existing, unsaved, problem),
        create ? this::creationUnavailableReason : () -> null,
        editor::siteIo,
        (file, refused, moved) -> moveBlock(move, file, create, true, refused, moved));
  }

  private void moveBlock(
      Seen move,
      Path file,
      boolean create,
      boolean saveUnsaved,
      Consumer<String> refused,
      Consumer<String> moved) {
    if (closed) return;
    var notSaved = new String[1];
    var moving = blockName(move);
    editor.moveBlock(
        move.finding(),
        file,
        create,
        saveUnsaved,
        () -> move.stale(lsp),
        reason -> refused.accept("Studio didn't move the block. " + reason),
        reason -> notSaved[0] = reason,
        outcome -> {
          if (closed) return;
          if (outcome instanceof WorkspaceEditApplier.Refused no) {
            refused.accept("Studio couldn't move the block. " + no.message());
            return;
          }
          if (create) list(file);
          if (moving != null) noteMovedElement(moving, file);
          lsp.watchedFilesChanged();
          if (notSaved[0] != null) status.message(notSaved[0]);
          moved.accept(notSaved[0]);
          editor.open(file);
          if (create) workspace.refreshArtifacts();
        });
  }

  private void noteMovedElement(String name, Path file) {
    elements.moved(name, file);
    // The engine may have reported the destination already while keeping its last good check.
    workspace.noteNewElements();
  }

  /// The engine may not report an element for the rejected block, so read its declaration.
  private String blockName(Seen move) {
    var text = editor.openDesignText(move.source()).orElse(null);
    int line = move.finding().line();
    if (text == null || line < 0) return null;
    var lines = text.split("\n", -1);
    if (line >= lines.length) return null;
    var declared = BLOCK_HEAD.matcher(lines[line]);
    return declared.find() ? declared.group(1) : null;
  }

  private void created(Path file) {
    if (closed) return;
    list(file);
    editor.open(file);
    workspace.refreshArtifacts();
  }

  private void leftOnDisk(Path file) {
    if (closed) return;
    list(file);
    workspace.refreshArtifacts();
  }

  private void list(Path file) {
    workspace.reviewedSiteChanged(new SiteDiskChange.Written(List.of(file)));
    // List before opening the tab, even if a previously started scan missed the new file.
    site.addDesignFile(file);
    tree.refresh();
    // The engine's own watcher may not be running.
    lsp.watchedFileChanged(file, LanguageServer.FileEvent.CREATED);
  }

  private boolean raiseOpenDialog() {
    if (open == null || open.dismissed()) return false;
    var window = open.dialog();
    if (window == null) return true;
    if (!window.isDisplayable()) return false;
    window.toFront();
    return true;
  }

  private void show(DialogScaffold dialog, Consumer<DialogScaffold> display) {
    // A modal window still dispatches commands from outside its owner. Record it before showing.
    open = dialog;
    try {
      display.accept(dialog);
    } finally {
      if (open == dialog && dialog.dismissed()) open = null;
    }
  }

  void close() {
    closed = true;
    if (open != null) open.dismiss();
    open = null;
  }

  record MoveBlockRequest(String suggested, Path existing, String unsaved, String problem) {}

  /// The workspace tests can answer the prompts without opening a native window.
  interface MoveAsk {
    void ask(
        MoveBlockRequest request,
        Supplier<String> blocked,
        NewDesignFileDialog.Io io,
        NewDesignFileDialog.Mover mover);
  }

  interface CreateAsk {
    void ask(
        String suggested,
        Supplier<String> blocked,
        NewDesignFileDialog.Io io,
        Consumer<Path> created);
  }

  private MoveAsk moveAsk = this::showMove;
  private CreateAsk createAsk = this::askForName;
  private Consumer<DialogScaffold> creationDisplay;

  private void showMove(
      MoveBlockRequest request,
      Supplier<String> blocked,
      NewDesignFileDialog.Io io,
      NewDesignFileDialog.Mover mover) {
    var dialog =
        NewDesignFileDialog.moveScaffold(
            site.root(),
            request.suggested(),
            request.existing(),
            request.unsaved(),
            request.problem(),
            blocked,
            io,
            mover);
    show(dialog, prompt -> prompt.showModal(workspace, "Move block"));
  }

  void askForName(
      String suggested,
      Supplier<String> blocked,
      NewDesignFileDialog.Io io,
      Consumer<Path> created) {
    showCreation(
        NewDesignFileDialog.createScaffold(
            site.root(), suggested, blocked, io, created, this::leftOnDisk));
  }

  private void showCreation(DialogScaffold dialog) {
    show(
        dialog,
        creationDisplay == null
            ? prompt -> prompt.showModal(workspace, "New design file")
            : creationDisplay);
  }

  void moveAskForTest(MoveAsk ask) {
    moveAsk = ask;
  }

  void createAskForTest(CreateAsk ask) {
    createAsk = ask;
  }

  void creationDisplayForTest(Consumer<DialogScaffold> display) {
    creationDisplay = display;
  }
}
