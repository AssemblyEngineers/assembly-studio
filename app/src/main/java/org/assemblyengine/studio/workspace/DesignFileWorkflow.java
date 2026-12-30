package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.NewDesignFile;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.view3d.ElementDiscovery;
import org.assemblyengine.studio.workspace.editor.BlockMove;
import org.assemblyengine.studio.workspace.editor.DesignFileEditing;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.plan.SavedFileRefresh;
import org.assemblyengine.studio.workspace.setup.ExampleDesign;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.SiteDiskChange;
import org.jspecify.annotations.Nullable;

/// Creates and publishes a site's design files, including those made when moving a block. All
/// prompts and publication are owned by one workspace on the event thread.
final class DesignFileWorkflow {
  private static final Pattern BLOCK_HEAD =
      Pattern.compile("^\\s*[a-z_]+\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*\\{");

  /// What the window answers and follows for design files, since the agent and the readers of the
  /// site's files are its to coordinate.
  interface Coordination {
    /// Whether the agent is writing the site, so a new file would count as its change.
    boolean agentWriting();

    @Nullable String restoreReason();

    /// Studio wrote the site's files, which every reader of them hears at once.
    void written(SiteDiskChange change);

    /// A moved block's element is in another file, which the preview may already show.
    void elementMoved();
  }

  private final DemoSite site;
  private final DesignFileEditing editor;
  private final SiteTree tree;
  private final ElementDiscovery elements;
  private final BooleanSupplier reviewOpen;
  private final SavedFileRefresh savedFiles;
  private final StatusBar status;
  private final Component parent;
  private final BiFunction<Long, Long, @Nullable Integer> surface;
  private final Coordination coordination;
  private final LanguageServer lsp;
  private final MoveAsk moveAsk;
  private final CreateAsk createAsk;
  private final Consumer<DialogScaffold> creationDisplay;
  private @Nullable DialogScaffold open;
  private boolean closed;

  /// @param elements where a moved block's element is noted as new in its file
  /// @param reviewOpen whether a review is open, which a new file must not join
  /// @param savedFiles reads the site's saved files again once a file is listed
  /// @param parent what the prompts open over
  /// @param surface the world's surface height at a column, which an example design is placed on
  /// @param prompts a test's answers, where it gives them in place of a dialog
  DesignFileWorkflow(
      DemoSite site,
      DesignFileEditing editor,
      SiteTree tree,
      ElementDiscovery elements,
      BooleanSupplier reviewOpen,
      SavedFileRefresh savedFiles,
      StatusBar status,
      Component parent,
      BiFunction<Long, Long, @Nullable Integer> surface,
      Coordination coordination,
      WorkspacePrompts prompts) {
    this.site = site;
    this.editor = editor;
    this.tree = tree;
    this.elements = elements;
    this.reviewOpen = reviewOpen;
    this.savedFiles = savedFiles;
    this.status = status;
    this.parent = parent;
    this.surface = surface;
    this.coordination = coordination;
    lsp = site.lsp();
    moveAsk = Objects.requireNonNullElse(prompts.moveBlock(), this::showMove);
    createAsk = Objects.requireNonNullElse(prompts.newDesignFile(), this::askForName);
    creationDisplay =
        Objects.requireNonNullElse(
            prompts.newDesignFileDialog(), prompt -> prompt.showModal(parent, "New design file"));
  }

  /// Binds New design file and Add example design, which share one refusal.
  void bind(CommandBindings commands) {
    commands.bind(NewDesignFileDialog.ACTION, this::create, this::creationUnavailableReason);
    commands.bind("file.add-example-design", this::addExample, this::creationUnavailableReason);
  }

  @Nullable String creationUnavailableReason() {
    return creationUnavailableReason("design file");
  }

  /// Why no file can be created now, or null when one can.
  ///
  /// @param what what the builder is creating, such as a design file
  @Nullable String creationUnavailableReason(String what) {
    if (closed) return "This site is closed.";
    if (site.isDemo()) return "Creating a " + what + " requires a local site.";
    var restore = coordination.restoreReason();
    if (restore != null) return restore;
    var busy = editor.busyReason();
    return busy != null ? busy : creationContextUnavailableReason(what);
  }

  private @Nullable String creationContextUnavailableReason(String what) {
    // A file that appears during a turn or an open review would be counted as the agent's change.
    if (coordination.agentWriting())
      return "Wait for the agent to finish before creating a " + what + ".";
    if (reviewOpen.getAsBoolean()) return "Finish the open review before creating a " + what + ".";
    return null;
  }

  void create() {
    createNamed("");
  }

  void createInFolder(@Nullable Path folder) {
    if (site.world().isPresent()) {
      var assembly = Path.of(site.world().orElseThrow().assembly().name());
      folder =
          folder == null || !folder.startsWith(assembly) || folder.equals(assembly)
              ? null
              : assembly.relativize(folder);
    }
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
            new NewDesignFile.Names(site),
            this::creationUnavailableReason,
            editor::siteIo,
            bounds -> ExampleDesign.text(bounds, surface),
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
    if (closed) return;
    askMove(editor.offerMove(BlockMove.Finding.seen(finding, lsp), null), suggested, null);
  }

  /// Moves immediately if saving the two files would save no unconfirmed edits.
  void moveToExisting(Path file, LanguageServer.Diagnostic finding) {
    if (closed || raiseOpenDialog()) return;
    var seen = BlockMove.Finding.seen(finding, lsp);
    var offer = editor.offerMove(seen, file);
    if (!offer.unsaved().isEmpty()) {
      askMove(offer, "", null);
      return;
    }
    var destination = new BlockMove.Destination(file, BlockMove.DestinationKind.EXISTING);
    move(
        offer,
        destination,
        () -> true,
        outcome -> {
          if (outcome instanceof BlockMove.Outcome.Declined no)
            askMove(editor.offerMove(seen, file), "", no.message());
        });
  }

  private void askMove(EditorPanel.MoveOffer offer, String suggested, @Nullable String problem) {
    if (closed || raiseOpenDialog()) return;
    moveAsk.ask(
        new MoveBlockRequest(suggested, offer.existing(), offer.unsavedNote(), problem),
        offer.existing() == null ? this::creationUnavailableReason : () -> null,
        editor::siteIo,
        (destination, active, done) -> move(offer, destination, active, done));
  }

  private void move(
      EditorPanel.MoveOffer offer,
      BlockMove.Destination destination,
      BooleanSupplier active,
      Consumer<BlockMove.Outcome> done) {
    if (closed) return;
    var moving = blockName(offer.finding());
    editor.moveBlock(
        offer,
        destination,
        () -> {
          if (closed) return "This site is closed.";
          if (!active.getAsBoolean()) return "The move was cancelled.";
          return offer.existing() == null ? creationContextUnavailableReason("design file") : null;
        },
        outcome -> {
          if (closed) return;
          if (outcome instanceof BlockMove.Outcome.Declined) done.accept(outcome);
          else publishMove(destination, moving, outcome, done);
        });
  }

  private void publishMove(
      BlockMove.Destination destination,
      @Nullable String moving,
      BlockMove.Outcome outcome,
      Consumer<BlockMove.Outcome> done) {
    var file = destination.file();
    if (destination.createsFile()) list(file);
    if (moving != null) noteMovedElement(moving, file);
    // The engine already heard of each half of the move as the editor wrote or saved it.
    if (outcome instanceof BlockMove.Outcome.MovedNotSaved partial)
      status.message(partial.message());
    done.accept(outcome);
    editor.open(file);
    if (destination.createsFile()) savedFiles.refresh();
  }

  private void noteMovedElement(String name, Path file) {
    elements.moved(name, file);
    // The engine may have reported the destination already while keeping its last good check.
    coordination.elementMoved();
  }

  /// The engine may not report an element for the rejected block, so read its declaration.
  private @Nullable String blockName(BlockMove.Finding move) {
    var text = editor.openDesignText(move.file()).orElse(null);
    int line = move.diagnostic().line();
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
    savedFiles.refresh();
  }

  private void leftOnDisk(Path file) {
    if (closed) return;
    list(file);
    savedFiles.refresh();
  }

  private void list(Path file) {
    coordination.written(new SiteDiskChange.Written(List.of(file)));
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

  record MoveBlockRequest(
      String suggested,
      @Nullable Path existing,
      @Nullable String unsaved,
      @Nullable String problem) {}

  interface MoveAsk {
    void ask(
        MoveBlockRequest request,
        Supplier<@Nullable String> blocked,
        NewDesignFileDialog.Io io,
        NewDesignFileDialog.Mover mover);
  }

  interface CreateAsk {
    void ask(
        String suggested,
        Supplier<@Nullable String> blocked,
        NewDesignFileDialog.Io io,
        Consumer<Path> created);
  }

  private void showMove(
      MoveBlockRequest request,
      Supplier<@Nullable String> blocked,
      NewDesignFileDialog.Io io,
      NewDesignFileDialog.Mover mover) {
    var dialog =
        NewDesignFileDialog.moveScaffold(
            new NewDesignFile.Names(site),
            request.suggested(),
            request.existing(),
            request.unsaved(),
            request.problem(),
            blocked,
            io,
            mover);
    show(dialog, prompt -> prompt.showModal(parent, "Move block"));
  }

  void askForName(
      String suggested,
      Supplier<@Nullable String> blocked,
      NewDesignFileDialog.Io io,
      Consumer<Path> created) {
    showCreation(
        NewDesignFileDialog.createScaffold(
            new NewDesignFile.Names(site), suggested, blocked, io, created, this::leftOnDisk));
  }

  private void showCreation(DialogScaffold dialog) {
    show(dialog, creationDisplay);
  }
}
