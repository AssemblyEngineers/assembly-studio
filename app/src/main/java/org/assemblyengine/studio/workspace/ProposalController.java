package org.assemblyengine.studio.workspace;

import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.checkpoint.FileChange;
import org.assemblyengine.studio.checkpoint.RestoreConflict;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics.Interaction;
import org.assemblyengine.studio.documents.ReviewDraft;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.extensions.ExtensionCalls;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.AgentHandoff;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.ProposalView;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.proposal.SolverAcceptance;
import org.assemblyengine.studio.proposal.SolverOffer;
import org.assemblyengine.studio.review.ChangeTree;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shapes.AddressChanges;
import org.assemblyengine.studio.shapes.DesignAddress;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Messages;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.view3d.View3dPane.ProposalSlices;
import org.assemblyengine.studio.workspace.ProposedFileCheck.SavedText;
import org.assemblyengine.studio.workspace.ReviewDecisions.Block;
import org.assemblyengine.studio.workspace.ReviewDecisions.Command;
import org.assemblyengine.studio.workspace.ReviewDecisions.Decision;
import org.assemblyengine.studio.workspace.ReviewDecisions.Rejection;
import org.assemblyengine.studio.workspace.ReviewDecisions.Target;

/// The proposal of one workspace window: starting a turn, reviewing what it changed, and ending the
/// review by accepting, sending back or rejecting.
///
/// A [Proposal] does the work on the disk, always on the controller's own thread, so a slow
/// checkpoint never stops the window. This class owns what the window shows of it: the review pane,
/// the cells in the 3D view, the item in the status bar and the commands. Everything else runs on
/// the event thread.
///
/// A solve is reviewed without changing the site. Accept saves its files together; either decision
/// discards the engine job once the builder's choice has been carried out.
///
/// A proposal needs a local site and a folder for its checkpoints, which are the preferences', so a
/// window without either reports why through [#unavailableReason]. Agent turns reserve their
/// checkpoint through [#prepareAgentTurn] until [#finishAgentTurn] has inspected the disk.
final class ProposalController implements AutoCloseable {
  private static final System.Logger LOG = System.getLogger(ProposalController.class.getName());
  private static final String REVIEW_PROBLEM = "review-problem";
  private static final String UNSAVED_REVIEW =
      "Open design files have unsaved edits. Save or undo them to see findings and cells for the saved files.";
  private static final String UNCHECKED_REVIEW =
      "Findings and cells are unavailable until the saved design has been checked.";
  static final String SAVE_CHECKPOINT = "checkpoint.save";
  static final String REVIEW = "proposal.review";
  static final String REFRESH = "proposal.refresh";
  static final String REVIEW_FILES = "proposal.review-files";
  static final String ACCEPT = "proposal.accept";

  /// The comparison's own commands, which the keyboard plan names apart from the proposal's.
  static final String ACCEPT_CHANGE = "review.accept-change";

  static final String REJECT_CHANGE = "review.reject-change";
  static final String REVEAL_CHANGE = "review.reveal-change";
  static final String RETURN_TO_CHAT = "review.return-to-chat";

  static final String RECOVER = "checkpoint.recover";
  static final String CANCEL_ACCEPT = "proposal.cancel-accept";
  static final String SEND_BACK = "proposal.send-back";
  static final String REJECT = "proposal.reject";
  static final String UNDO_ACCEPT = "proposal.undo-accept";
  static final String PREVIEW_JOB = "job.preview-result";
  static final String TOGGLE_PREVIEW = "proposal.togglePreview";

  /// The checkpoint reserved before a prompt, and whether this turn opened the proposal.
  record AgentTurn(long checkpoint, boolean created) {}

  /// What the controller asks of its window.
  interface Links {
    /// The window's actions, which the pane's buttons run and whose availability they read.
    ActionContext actions();

    /// Something the actions depend on or the status bar shows has changed.
    void changed();

    /// Brings a pane to the front of its region, without moving focus into it.
    void showPane(String id);

    /// The selected right-column tab, without considering keyboard focus.
    String selectedTaskPane();

    /// Brings a pane to the front and puts keyboard focus in it.
    void focusPane(String id);

    /// Takes the files of the design after a restore, and tells everything that lists them.
    void sitePublished(DemoSite.Listing files);

    /// Opens the place of a finding in the editor.
    void openFinding(Finding finding);

    /// The findings now listed, which are the live ones.
    List<Finding> findings();

    Registration showProposalOverlay(Viewport.Overlay overlay);

    void revealProposalOverlay(ProposalSlices slices);

    /// A separate check that never sees the builder's open buffers.
    LanguageServer openReviewEngine(LanguageContext context);

    /// The address inside the selected element that is current, or null.
    ShapeId currentAddress();

    /// Selects an address in the Inspector and the preview without taking keyboard focus, and keeps
    /// it selected through the reload of the element's members that a decision causes.
    void showAddress(DesignAddress address);

    /// The action the run widget runs to solve the selected element, or null when it has none.
    String solveAction();

    /// Why the run widget cannot solve the current selection.
    String solveUnavailableReason();
  }

  /// Where today's design cells are: the file `ae/scene/designCells` wrote, which is read for the
  /// review and copied into a checkpoint.
  @FunctionalInterface
  interface CellsSource {
    /// The path of the file relative to the site, such as `.ae/scene/cells/<digest>.json`.
    ///
    /// @throws IOException with the reason, in words for the reviewer, when there is none
    String path() throws IOException, InterruptedException;
  }

  /// Asks before a reject writes and deletes files.
  @FunctionalInterface
  interface Confirmation {
    /// @param plan what the reject will write and delete
    /// @param unsaved the open files with edits that are not saved and that the reject will replace
    ///   or close
    /// @return whether to go ahead
    boolean reject(Restoration plan, List<Path> unsaved);
  }

  /// Asks which job's result to preview.
  @FunctionalInterface
  interface JobChoice {
    /// @param suggested the job Studio last saw progress of, or the empty string
    /// @return the job's id, or empty when the person cancelled
    Optional<String> job(String suggested);
  }

  static final String SOLVE_OUT_OF_DATE = "solve.out-of-date";
  static final String SET_CHANGED = "The design changed after these solves. Solve again.";
  static final String DESIGN_CHANGED = "The design changed after this solve. Solve again.";

  private final SolveReviews solves = new SolveReviews();
  private final SolveResults results;
  private SolveResults.JobQuery openingJob;

  /// Answers `ae solve --stale` in place of the engine.
  void staleSolveForTest(Function<Invocation, StaleSolveEvents.Outcome> runner) {
    results.staleSolveForTest(runner);
  }

  /// Binds a set's elements in place of the language service.
  void setBindingsForTest(Function<String, JobClient.Binding> bindings) {
    results.setBindingsForTest(bindings);
  }

  private Jobs.Preview solvePreview;
  private Jobs.PreviewSide previewSide;
  private Registration previewOverlay;
  private boolean waitingJobQueued;

  private static final Pattern JOB_ID = Pattern.compile("[0-9a-f]{64}");
  static final String NO_PROPOSAL = ReviewDecisions.NO_PROPOSAL;
  static final String SAVE_FIRST =
      "Save the open files first. A checkpoint copies the files on disk.";
  private static final int REFRESH_DELAY_MILLIS = 300;
  private final DemoSite site;
  private final StudioPreferences preferences;
  private final LanguageServer lsp;
  private final EditorPanel editor;
  private final StatusBar status;
  private final JButton undoStatus = Buttons.link("Undo Accept solve", Buttons.Height.COMPACT);
  private boolean showingSolveConfirmation;
  private long acceptedDesignGeneration;
  private long acceptedAtNanos;
  private final ElementSelection selection;
  private final ReviewScene scene;
  private final Links links;
  private final ReviewPane pane;
  private final Runnable unsubscribeAvailability;
  private final ProposalWork work = new ProposalWork(SwingUtilities::invokeLater);
  private final Timer refreshTimer;
  private Confirmation testConfirmation;
  private Consumer<String> notice = text -> showNotice("Checkpoint restore", text);
  private JobChoice jobChoice = this::askJob;
  private final JobPreviews previews;
  private boolean changingFiles;
  private long lastDesignChange;

  private Proposal proposal;
  private final ProposalHistory history;
  private final LinkedHashSet<String> checkpointStores = new LinkedHashSet<>();
  private String failure;
  private boolean loaded;
  private boolean closed;
  private final AgentReviewTurn agent = new AgentReviewTurn();
  private java.util.function.Supplier<AgentHandoff> handoff = () -> AgentHandoff.NONE;
  private Consumer<String> agentReviewNotice = notice -> {};
  // Where the Agent pane hears what became of the agent's changes.
  private Consumer<String> agentOutcome = says -> {};
  private final ReviewSession reviewSession = new ReviewSession();
  private Review agentComparison;
  // The check behind the live evidence beside the saved diff. Reopened reviews keep their
  // historical comparison instead of following this publication.
  private ProposedFileCheck.Publication savedReviewPublication;
  private final ReviewAddresses addresses;
  private final CheckpointReview checkpoints;

  /// Where the builder was when Review opened, caret included: a decision changes files, not the
  /// place the builder was working.
  private record ReviewReturn(
      String pane,
      String element,
      Path file,
      int line,
      ShapeId address,
      java.awt.Component focus,
      Path caretFile,
      int caretLine,
      int caretColumn) {
    ReviewReturn withFocus(java.awt.Component next) {
      return new ReviewReturn(
          pane, element, file, line, address, next, caretFile, caretLine, caretColumn);
    }
  }

  private ReviewReturn reviewReturn;
  private boolean comparisonPaused;
  private ReviewView view = ReviewView.CHANGES;

  ProposalController(
      DemoSite site,
      StudioPreferences preferences,
      LanguageServer lsp,
      EditorPanel editor,
      StatusBar status,
      ElementSelection selection,
      ReviewScene scene,
      Links links) {
    this.site = site;
    results = new SolveResults(site.root(), lsp);
    previews = results.previews();
    this.preferences = preferences;
    this.lsp = lsp;
    this.editor = editor;
    this.status = status;
    this.selection = selection;
    this.scene = scene;
    this.links = links;
    this.checkpoints =
        new CheckpointReview(
            site,
            lsp,
            context -> site.isDemo() ? null : links.openReviewEngine(context),
            () -> SwingUtilities.invokeLater(this::refreshSoon));
    this.addresses =
        new ReviewAddresses(
            ReviewAddresses.Source.of(lsp),
            !site.isDemo() && preferences != null,
            links::openReviewEngine);
    this.history = new ProposalHistory(editor, lsp, reviewSession, addresses, new HistoryView());
    this.pane = new ReviewPane(links.actions(), new PaneHost());
    editor.comparisonActions(links.actions(), this::openComparisonSource, this::pauseComparison);
    pane.proposalFiles.selected =
        () -> {
          pane.updateAbout();
          showComparison();
        };
    undoStatus.setName("statusUndoSolve");
    undoStatus.putClientProperty("studio.actionId", UNDO_ACCEPT);
    undoStatus.addActionListener(e -> links.actions().run(UNDO_ACCEPT));
    this.unsubscribeAvailability = links.actions().onAvailabilityChanged(this::refreshActions);
    this.refreshTimer = new Timer(REFRESH_DELAY_MILLIS, event -> refresh());
    refreshTimer.setRepeats(false);
    scene.onPick(this::picked);
    if (!site.isDemo() && preferences != null) results.connect();
    // A pane that becomes visible shows what the site is now, not what it was when last looked at.
    pane.addHierarchyListener(event -> {
      if ((event.getChangeFlags() & java.awt.event.HierarchyEvent.SHOWING_CHANGED) != 0) {
        showComparison();
        if (pane.isShowing() && isOpen()) refreshSoon();
      }
    });
    pane.addComponentListener(
        new java.awt.event.ComponentAdapter() {
          @Override
          public void componentShown(java.awt.event.ComponentEvent e) {
            showComparison();
          }

          @Override
          public void componentHidden(java.awt.event.ComponentEvent e) {
            showComparison();
          }
        });
  }

  private void showComparison() {
    boolean compare = reviewSelected() && pane.showingAgent() && !closed && !comparisonPaused;
    editor.reviewDiff(compare ? pane.proposalFiles.diff() : null);
    pane.comparisonPaused(comparisonPaused);
    refreshComparisonActions();
    scene.compare(
        compare ? agentComparison : null,
        reviewSession.changes(),
        pane.proposalFiles.addresses().selected());
  }

  private boolean reviewSelected() {
    return pane.isShowing()
        || (GraphicsEnvironment.isHeadless() && "review".equals(links.selectedTaskPane()));
  }

  private void refreshComparisonActions() {
    editor.comparisonAvailability(comparisonSourceReason(), reviewCommandReason(RETURN_TO_CHAT));
  }

  private String comparisonSourceReason() {
    var file = pane.proposalFiles.selectedFile();
    if (file == null) return "Select a file that needs review.";
    if (file.data() || !file.text()) return "This file has no design source.";
    if (file.after() == null) return "This file was removed.";
    if (proposal.reopened() && file.before() == null) return "Keep the file to open its source.";
    return null;
  }

  private void openComparisonSource() {
    if (comparisonSourceReason() != null) return;
    var file = pane.proposalFiles.selectedFile();
    var path = Path.of(file.path());
    pauseComparison();
    links.showPane("editor");
    if (editor.dirtyFiles().contains(path) && editor.selectPath(path)) editor.focusText();
    else editor.open(path, proposal.reopened() ? 1 : ReviewPane.firstChangedLine(file), 1);
  }

  private void pauseComparison() {
    comparisonPaused = true;
    showComparison();
    editor.focusText();
    links.changed();
  }

  /// The pane the window docks.
  ReviewPane pane() {
    return pane;
  }

  void jobStarted(String id, String component, JobClient.Binding binding) {
    solveStarted();
    previews.started(id, component, lsp.connectionGeneration(), binding);
  }

  void solveStarted() {
    clearSolveConfirmation();
  }

  void designFileChanged(long observedAt) {
    lastDesignChange = observedAt;
    if (showingSolveConfirmation && observedAt - acceptedAtNanos >= 0) clearSolveConfirmation();
    if (!changingFiles && solves.designFileChanged(observedAt)) noteSetChanged();
  }

  JobPreviews previews() {
    return previews;
  }

  Registration registerCheckpointStore(String directory) {
    String candidate = directory.toLowerCase(Locale.ROOT);
    for (var registered : checkpointStores) {
      String current = registered.toLowerCase(Locale.ROOT);
      if (current.equals(candidate)
          || current.startsWith(candidate + "/")
          || candidate.startsWith(current + "/")) {
        throw new IllegalArgumentException(
            "Overlapping checkpoint stores: " + registered + " and " + directory);
      }
    }
    checkpointStores.add(directory);
    updateCheckpointStores();
    return () -> {
      if (checkpointStores.remove(directory)) updateCheckpointStores();
    };
  }

  private void updateCheckpointStores() {
    if (proposal != null) proposal.setCheckpointStores(List.copyOf(checkpointStores));
  }

  /// Opens the proposal of the site, off the event thread, and finishes a restore that a crash cut
  /// short. Until it has, the commands say they are waiting.
  void begin(Runnable whenOpened) {
    if (closed) return;
    pane.refreshActions();
    if (site.isDemo() || preferences == null) {
      whenOpened.run();
      return;
    }
    var root = preferences.checkpointsDirectory();
    work.step(
        () -> checkpoints.open(root),
        editor::reserveSiteWrite,
        pane::refreshActions,
        (opened, problem) -> {
          if (closed) return;
          if (problem == null) opened(opened.proposal(), opened.reason(), opened.files());
          else
            opened(
                null,
                "Checkpoints are unavailable: " + problem.getMessage(),
                DemoSite.Listing.none());
          whenOpened.run();
        });
  }

  private void opened(Proposal result, String reason, DemoSite.Listing files) {
    proposal = result;
    if (isOpen()) checkpoints.openCells();
    updateCheckpointStores();
    failure = reason;
    loaded = true;
    if (result != null && result.reopened()) history.adoptReopened(result);
    if (result != null && result.closedStaleReview())
      status.message(
          "This site's files changed outside Studio; earlier reviews for it were closed.");
    if (result != null) {
      result.recovered().ifPresent(restore -> recovered(restore, files));
      result
          .interruptedRestore()
          .ifPresent(stopped -> {
            stopped.applied().ifPresent(restore -> publishStartupFiles(restore, files));
            reportInterruption(stopped);
          });
    }
    if (isOpen() && pane.isShowing()) refreshSoon();
    else showIdleReview();
    links.changed();
  }

  /// A restore the last run of Studio did not finish was finished now. Saying so once, here, is the
  /// only time the person hears of it.
  private void recovered(CheckpointStore.AppliedRestore restore, DemoSite.Listing files) {
    var done = restore.plan();
    var text =
        "Studio finished a restore that was cut short. It wrote "
            + count(done.written().size(), "file")
            + " and deleted "
            + count(done.deleted().size(), "file")
            + (proposal.reopened() ? ". The proposal is open for review again." : ".");
    status.message("Finished a restore that was cut short.");
    publishStartupFiles(restore, files);
    notice.accept(text);
  }

  private void reportInterruption(RestoreConflict stopped) {
    var text = RestoreSummary.stopped(stopped);
    status.message(text);
    notice.accept(text);
    if (isOpen()) refreshSoon();
  }

  private void publishStartupFiles(CheckpointStore.AppliedRestore restore, DemoSite.Listing files) {
    links.sitePublished(files);
    editor.syncAfterStartup(
        RestoredFiles.from(restore),
        failures -> {
          if (!failures.isEmpty())
            status.message(
                "The files were restored, but Studio couldn’t reload "
                    + String.join(", ", failures));
        });
  }

  private void showNotice(String title, String text) {
    if (GraphicsEnvironment.isHeadless()) return;
    SwingUtilities.invokeLater(
        () -> Messages.inform(SwingUtilities.getWindowAncestor(pane), title, text));
  }

  /// Whether a proposal is open.
  boolean isOpen() {
    return solves.open() || proposal != null && proposal.isOpen();
  }

  /// Whether a step is running or a solve acceptance is waiting for a file operation.
  boolean busy() {
    return work.busy() || changingFiles || solveAcceptanceDeferred();
  }

  /// A checkpoint can be in flight before the editor starts writing or after it has reloaded.
  boolean changingFiles() {
    return changingFiles;
  }

  boolean solveAcceptanceDeferred() {
    return solves.deferred();
  }

  /// The proposal, or null while it is being opened or when the site has none.
  Proposal proposal() {
    return proposal;
  }

  /// The review last shown, or null.
  Review review() {
    return reviewSession.review();
  }

  // ---- commands ----

  String previewUnavailable() {
    if (solvePreview == null) return "Open a job result with a before and proposed preview first.";
    return busy() ? "Wait for the current proposal step to finish." : null;
  }

  void togglePreview() {
    if (previewUnavailable() != null) return;
    showPreviewSide(
        previewSide == Jobs.PreviewSide.PROPOSED
            ? Jobs.PreviewSide.BEFORE
            : Jobs.PreviewSide.PROPOSED);
  }

  private void showPreviewSide(Jobs.PreviewSide side) {
    var preview = solvePreview;
    previewSide = side;
    var overlay = side == Jobs.PreviewSide.BEFORE ? preview.before() : preview.proposed();
    if (previewOverlay != null) previewOverlay.close();
    previewOverlay = links.showProposalOverlay(overlay);
    pane.previewSide(side);
    ExtensionCalls.run(
        solves.single().origin().component(),
        "show solve preview",
        () -> preview.shown().accept(side));
  }

  private void clearSolvePreview() {
    if (solvePreview == null) return;
    solvePreview = null;
    previewSide = null;
    if (previewOverlay != null) previewOverlay.close();
    previewOverlay = null;
    pane.clearSolvePreview();
    if (!closed) links.changed();
  }

  /// Why the command with this id cannot run now, or null when it can.
  String unavailableReason(String id) {
    if (id.startsWith("review.")) return reviewCommandReason(id);
    if (id.equals(RECOVER)) {
      var general = generalReason(id);
      if (general != null) return general;
      return isOpen() ? "Decide the open review before recovering a checkpoint." : null;
    }
    // Cancel of a waiting accept answers only to the wait, whatever else is open.
    if (id.equals(CANCEL_ACCEPT) && !site.isDemo() && setupReason() == null)
      return solveAcceptanceDeferred() ? null : "No solve is waiting to be accepted.";
    var general = generalReason(id);
    if (general != null) return general;
    if (solves.batch() != null)
      return switch (id) {
        case REJECT, REVIEW -> null;
        case ACCEPT -> {
          var block = setAcceptBlock();
          yield block == null ? null : block.text();
        }
        default -> "Accept or reject the open solves first.";
      };
    return proposalReason(id);
  }

  /// The pane offers a way to close a file only when that is what blocks acceptance.
  record SetBlock(Kind kind, String text) {
    enum Kind {
      WAIT,
      OUT_OF_DATE,
      CLOSE_FILE
    }
  }

  /// Why Accept cannot take the open review set now, or null when it can or no set is open.
  SetBlock acceptBlock() {
    if (solves.batch() == null) return null;
    var general = generalReason(ACCEPT);
    return general != null ? new SetBlock(SetBlock.Kind.WAIT, general) : setAcceptBlock();
  }

  /// The reasons that hold for every proposal command before any review is consulted. Why a
  /// change-level command cannot run. The native host verifies an agent's work a file at a time, so
  /// the smallest unit it can decide alone is the file that holds the selected change; a solve or a
  /// checkpoint comparison is decided whole.
  private String reviewCommandReason(String id) {
    var general = generalReason(id);
    if (general != null) return general;
    boolean open = isOpen();
    if (!open) return NO_PROPOSAL;
    return switch (id) {
      case ACCEPT_CHANGE, REJECT_CHANGE -> {
        if (solves.open()) yield "A solve is kept or rejected whole, with its companion files.";
        if (!pane.showingAgent())
          yield "This review is decided as a whole. Use Accept changes or Reject changes.";
        yield proposalReason(
            id.equals(ACCEPT_CHANGE) ? "proposal.accept-file" : "proposal.reject-file");
      }
      case REVEAL_CHANGE ->
          !reviewEvidenceAvailable()
                  || (pane.addresses().selected() == null && pane.changeTree().selected().isEmpty())
              ? "Select a change to show it in the preview."
              : null;
      case RETURN_TO_CHAT ->
          isOpen() && proposal.agentProposal()
              ? null
              : "Only changes from the agent have a conversation to return to.";
      default -> "This action is unavailable in this workspace.";
    };
  }

  private void runReviewCommand(String id) {
    switch (id) {
      case ACCEPT_CHANGE -> run("proposal.accept-file");
      case REJECT_CHANGE -> run("proposal.reject-file");
      case REVEAL_CHANGE -> {
        if (pane.showingAgent() && comparisonPaused) showReviewTab(false);
        var address = pane.addresses().selected();
        if (address != null) {
          links.showPane("view3d");
          scene.lookAt(address);
          return;
        }
        var target = pane.changeTree().selected().orElseThrow();
        if (scene.lookAt(target)) links.showPane("view3d");
        else
          status.message(
              "The change to "
                  + target.element()
                  + " has no cells to show in the preview. Its text is in Files.");
      }
      // Focus moves to the conversation and the review stays as it is, to come back to.
      case RETURN_TO_CHAT -> {
        links.focusPane("agent");
        showComparison();
      }
      default -> {}
    }
  }

  private String generalReason(String id) {
    if (site.isDemo())
      return id.equals(PREVIEW_JOB)
          ? "A job's result is applied to the site's files, which requires a local site. The demo"
              + " changes no files."
          : "Proposals require a local site. The demo changes no files.";
    var setup = setupReason();
    if (setup != null) return setup;
    if (agent.reserved() && !id.equals(REVIEW) && !id.equals(REFRESH))
      return "Wait for the agent to finish. Studio is keeping the files from before its changes.";
    if (work.busy() || changingFiles) return "Wait for the current proposal step to finish.";
    return null;
  }

  /// Whether the controller can take any proposal command at all, apart from the demo.
  private String setupReason() {
    if (preferences == null) return "Studio has no folder for checkpoints here.";
    if (failure != null) return failure;
    if (!loaded) return "Studio is still checking for an open proposal.";
    if (closed) return "The workspace is closed.";
    return null;
  }

  private String proposalReason(String id) {
    if (solves.single() != null)
      return switch (id) {
        case REJECT, REVIEW -> null;
        case PREVIEW_JOB ->
            solves.single().offer().job().equals(results.lastJob())
                ? null
                : "Accept or discard the open job result first.";
        case ACCEPT ->
            designChangedAfterSolve(solves.single())
                ? DESIGN_CHANGED
                : solves.needsRerun()
                    ? "This solve is no longer available. Solve again."
                    : solveAcceptanceDeferred()
                        ? EditorPanel.SOLVE_ADMISSION_WAIT
                        : editor.solverAcceptanceReason();
        default -> "Accept or discard the open job result first.";
      };
    boolean open = proposal.isOpen();
    return switch (id) {
      case PREVIEW_JOB -> open ? "Decide the changes in Review first." : editorReason(false);
      case SAVE_CHECKPOINT ->
          open
              ? "A proposal is already open. Accept it, send it back or reject it first."
              : editorReason(true);
      case REVIEW -> open || proposal.manualCheckpoint() ? null : NO_PROPOSAL;
      case REFRESH, REVIEW_FILES -> open ? null : NO_PROPOSAL;
      case "proposal.open-conflicting-file" ->
          reviewDecisions().conflict(editor.dirtyFiles()) == null
              ? "No file has both your edits and the agent’s changes."
              : editorReason(false);
      case "proposal.accept-file", "proposal.reject-file", ACCEPT, REJECT ->
          decisionReason(decisionCommand(id));
      case SEND_BACK ->
          !open
              ? NO_PROPOSAL
              : proposal.reopened()
                  ? "These changes are not in your files now. Keep them or undo them first."
                  : !proposal.agentProposal()
                      ? "Only changes from the agent can be sent back."
                      : null;
      case UNDO_ACCEPT ->
          open
              ? "A proposal is open, so there is no accept to undo."
              : history.last() != null
                  ? editor.historyReason(history.last(), false)
                  : proposal.canUndoAccept() ? null : "There is no accept to undo.";
      default -> "This action is unavailable in this workspace.";
    };
  }

  private static Command decisionCommand(String id) {
    return switch (id) {
      case ACCEPT -> Command.KEEP_CHANGES;
      case REJECT -> Command.UNDO_CHANGES;
      case "proposal.accept-file" -> Command.KEEP_FILE;
      case "proposal.reject-file" -> Command.UNDO_FILE;
      default -> throw new IllegalArgumentException("Not a review decision: " + id);
    };
  }

  private ReviewDecisions reviewDecisions() {
    return new ReviewDecisions(proposal.view(), review());
  }

  private String decisionReason(Command command) {
    return switch (reviewDecisions()
        .admit(command, pane.proposalFiles.selectedPath(), editor.dirtyFiles())) {
      case Block block -> block.reason();
      case Decision decision -> decisionEditorReason(decision);
    };
  }

  private String decisionEditorReason(Decision decision) {
    if (!decision.command().keeps() || decision.target() != Target.HELD_REVIEW)
      return editorReason(decision.command().keeps() && decision.target() == Target.CHECKPOINT);
    return history.reopened() == null
        ? "This review can’t be kept again."
        : editor.historyReason(history.reopened(), true);
  }

  private String editorReason(boolean needsSaved) {
    if (editor.opening()) return "Opening design files.";
    if (editor.isBusy()) return "Updating design files.";
    return needsSaved && editor.dirty() ? SAVE_FIRST : null;
  }

  /// Why a new prompt cannot reserve a checkpoint now. Called on the event thread after saving.
  String agentTurnUnavailableReason() {
    if (closed) return "The workspace is closed.";
    if (site.isDemo()) return "Agent turns require a local site.";
    if (preferences == null) return "Studio has no folder for checkpoints here.";
    if (failure != null) return failure;
    if (!loaded || proposal == null) return "Studio is still checking for an open proposal.";
    if (solves.single() != null) return "Accept or discard the open job result first.";
    if (solves.batch() != null) return "Accept or reject the open solves first.";
    if (agent.reserved()) return "Wait for the current agent turn to finish.";
    if (work.busy() || changingFiles) return "Wait for the current proposal step to finish.";
    if (isOpen() && !proposal.agentProposal()) return "Decide the changes in Review first.";
    return editorReason(true);
  }

  /// Whether an agent turn may be writing the site's files, from the checkpoint it reserves until
  /// its files are published to Review, which then reports any conflict with open edits.
  boolean agentOwnsDisk() {
    return agent.reserved() || reviewSession.adopting() && isOpen();
  }

  boolean agentTaskSelected() {
    return "agent".equals(links.selectedTaskPane());
  }

  /// Reserves the proposal checkpoint before the agent may write. All disk work finishes before the
  /// returned future resolves, on the event thread.
  CompletableFuture<AgentTurn> prepareAgentTurn() {
    var why = agentTurnUnavailableReason();
    if (why != null) return CompletableFuture.failedFuture(new IllegalStateException(why));
    agent.reserve();
    var boundaries = editor.historyBoundaries();
    var prepared = agent.<AgentTurn>begin();
    work.prepareWrite(
        () -> checkpoints.prepareTurn(proposal),
        editor::reserveSiteWrite,
        this::agentStepStarted,
        agentResult(
            prepared,
            turn -> {
              agent.prepared(turn);
              if (turn.created()) history.markDraft(turn.checkpoint(), boundaries);
            },
            false));
    return prepared.thenCompose(turn ->
        turn.created()
            ? addresses
                .captureWhenCurrent(turn.checkpoint(), () -> !editor.dirty())
                .thenApply(ignored -> turn)
            : CompletableFuture.completedFuture(turn));
  }

  /// Inspects the disk even when the prompt failed or was cancelled. A changed proposal is ready
  /// for review; only an unchanged proposal created by this turn is discarded, without a restore.
  CompletableFuture<String> finishAgentTurn(AgentTurn turn) {
    return finishAgentTurn(turn, () -> true);
  }

  CompletableFuture<String> finishAgentTurn(
      AgentTurn turn, java.util.function.BooleanSupplier openComparison) {
    if (closed)
      return CompletableFuture.failedFuture(new IllegalStateException("The workspace is closed."));
    if (!agent.canFinish(turn))
      return CompletableFuture.failedFuture(
          new IllegalStateException("This agent turn does not own the proposal checkpoint."));
    var result = agent.<CheckpointReview.FinishedTurn>begin();
    work.step(
        () -> checkpoints.finishTurn(proposal, turn),
        editor::reserveSiteWrite,
        this::agentStepStarted,
        agentResult(result, finished -> publishFinishedTurn(turn, finished, openComparison), true));
    return result.thenApply(CheckpointReview.FinishedTurn::message);
  }

  private void publishFinishedTurn(
      AgentTurn turn, CheckpointReview.FinishedTurn finished, BooleanSupplier openComparison) {
    if (finished.review() != null) {
      boolean openNow = openComparison.getAsBoolean();
      if (openNow) rememberReviewReturn();
      var adopting = finished.review();
      reviewSession.beginAdoption(adopting);
      editor.adoptProposed(
          finished.liveChanges(),
          () -> {
            if (!reviewSession.finishAdoption(adopting) || closed || !isOpen()) return;
            links.sitePublished(finished.files());
            refreshSoon();
            if (review() != null) loadAddresses(review());
          });
      show(finished.review(), finished.compile());
      if (openNow) showReviewTab(false);
      showComparison();
    } else if (turn.created()) closeReview();
    status.message(finished.message());
  }

  /// Where the Agent pane is told what became of the agent's changes: kept or undone, in the words
  /// the status bar uses. The status bar's word goes with its next message, and after a Keep the
  /// pane where the builder asked for the changes said nothing.
  void agentOutcomes(Consumer<String> outcome) {
    agentOutcome = Objects.requireNonNull(outcome);
  }

  void agentReviewNotice(Consumer<String> notice) {
    agentReviewNotice = Objects.requireNonNull(notice);
    updateAgentReviewNotice();
  }

  private void updateAgentReviewNotice() {
    if (review() == null && !agent.reserved() && isOpen() && proposal.agentReview()) {
      agentReviewNotice.accept("Agent edits are ready to review.");
      return;
    }
    int pending =
        review() == null || proposal == null || !proposal.agentReview()
            ? 0
            : pane.showingAgent() ? pane.proposalFiles.pending().size() : review().files().size();
    agentReviewNotice.accept(
        pending == 0
            ? ""
            : count(pending, "file") + (pending == 1 ? " needs review." : " need review."));
  }

  /// Says what became of a proposal in the status bar, and in the Agent pane when it was the
  /// agent's.
  private void decided(boolean agent, String says) {
    status.message(says);
    if (agent) agentOutcome.accept(says);
  }

  /// An outcome that saved a copy offers that copy back beside it, through the same reviewed
  /// recovery as Recover checkpoint.
  private void decided(boolean agent, String says, long saved) {
    status.message(
        says, RECOVER, "Recover checkpoint " + saved + "…", () -> recoverCheckpoint(saved));
    if (agent) agentOutcome.accept(says);
  }

  /// Recovers the saved copy numbered `id`, after the same review as one chosen from the list.
  void recoverCheckpoint(long id) {
    var why = unavailableReason(RECOVER);
    if (why != null) {
      status.message(why);
      return;
    }
    background(() -> proposal.pendingRecovery(id), this::confirmRecovery);
  }

  /// Keeps agent delivery on the event thread, after the send-back disk step releases busy.
  void handoff(AgentHandoff next) {
    Objects.requireNonNull(next);
    handoff = () -> next;
  }

  void handoffForReview(java.util.function.Supplier<AgentHandoff> next) {
    handoff = Objects.requireNonNull(next);
  }

  private void agentStepStarted() {
    refreshTimer.stop();
    present(pane::refreshActions);
    present(links::changed);
  }

  private <T> BiConsumer<T, Throwable> agentResult(
      CompletableFuture<T> future, Consumer<T> done, boolean finishing) {
    return (value, problem) -> {
      if (closed || !agent.finished(future, finishing || problem != null)) return;
      // A completed checkpoint is not an agent failure if its presentation fails.
      if (problem == null) present(() -> done.accept(value));
      present(pane::refreshActions);
      present(links::changed);
      scheduleWaitingJob();
      if (problem == null) future.complete(value);
      else future.completeExceptionally(problem);
    };
  }

  private static void present(Runnable update) {
    try {
      update.run();
    } catch (RuntimeException failure) {
      LOG.log(
          System.Logger.Level.WARNING,
          "Proposal presentation failed; lifecycle continues",
          failure);
    }
  }

  /// Runs the command with this id, which [#unavailableReason] has said is available.
  void run(String id) {
    var why = unavailableReason(id);
    if (why != null) {
      if (id.equals(ACCEPT) && deferSolveAcceptance(why)) return;
      status.message(why);
      return;
    }
    if (id.startsWith("review.")) {
      runReviewCommand(id);
      return;
    }
    if (id.equals(RECOVER)) {
      recoverCheckpoint();
      return;
    }
    if (id.equals(ACCEPT)
        || id.equals(REJECT)
        || id.equals("proposal.accept-file")
        || id.equals("proposal.reject-file")) noteWorkFocus();
    if (solves.batch() != null) runSetCommand(id);
    else if (solves.single() != null) runStoreCommand(id);
    else runProposalCommand(id);
  }

  private void runSetCommand(String id) {
    switch (id) {
      case REVIEW -> showReviewTab(true);
      case ACCEPT -> acceptSolve(solves.batch(), editor.designEditGeneration());
      case REJECT -> declineSet("Solves rejected. No files changed.");
      default -> {}
    }
  }

  private void runStoreCommand(String id) {
    switch (id) {
      case REVIEW, PREVIEW_JOB -> showReviewTab(true);
      case ACCEPT -> acceptSolve(solves.single(), editor.designEditGeneration());
      case REJECT -> declineStore();
      case CANCEL_ACCEPT -> {
        clearDeferredSolveAcceptance();
        refreshActions();
        links.changed();
        status.message("Accept cancelled.");
      }
      default -> {}
    }
  }

  private void runProposalCommand(String id) {
    switch (id) {
      case SAVE_CHECKPOINT -> saveReviewCheckpoint();
      case "proposal.accept-file", "proposal.reject-file", ACCEPT, REJECT ->
          decide(decisionCommand(id));
      case "proposal.open-conflicting-file" -> {
        var path = reviewDecisions().conflict(editor.dirtyFiles());
        pauseComparison();
        links.showPane("inspector");
        editor.selectPath(path);
        links.focusPane("editor");
      }
      case PREVIEW_JOB -> previewJob();
      case REVIEW -> openCheckpointReview();
      case REFRESH -> {
        // Asked for by the reviewer, so a read of the checkpoint's cells that failed is tried
        // again.
        checkpoints.retryCells();
        refresh();
      }
      case REVIEW_FILES -> showReviewFiles();
      case SEND_BACK -> sendBack();
      case UNDO_ACCEPT -> undoAccept();
      default -> throw new IllegalArgumentException("Not a proposal command: " + id);
    }
  }

  private void saveReviewCheckpoint() {
    var boundaries = editor.historyBoundaries();
    var tabs = TabRevisions.capture(editor.openTabs());
    long observed = lastDesignChange;
    checkpointStep(
        () -> checkpoints.save(proposal),
        idSaved -> {
          history.markDraft(idSaved, boundaries);
          addresses
              .captureWhenCurrent(
                  idSaved,
                  () ->
                      observed == lastDesignChange
                          && !editor.dirty()
                          && tabs.matchesOpenTabs(editor.openTabs()))
              .thenRun(() -> {
                var made = review();
                if (!closed && made != null && made.checkpoint() == idSaved)
                  present(() -> loadAddresses(made));
              });
          showIdleReview();
          status.message("Checkpoint " + idSaved + " saved.");
        });
  }

  private void openCheckpointReview() {
    if (!isOpen() && proposal.manualCheckpoint())
      checkpointStep(
          () -> {
            proposal.compareCheckpoint();
            return true;
          },
          opened -> openReview());
    else openReview();
  }

  private void showReviewFiles() {
    showReviewTab(true);
    if (pane.showingAgent()) {
      if (editor.comparing()) editor.focusText();
    } else pane.tabs().setSelectedIndex(1);
  }

  private void openReview() {
    checkpoints.openCells();
    showReviewTab(true);
    refresh();
  }

  void focusReviewTab() {
    if (isOpen()) showReviewTab(true);
    else links.focusPane("review");
  }

  private void rememberReviewReturn() {
    if (reviewReturn != null) return;
    var element = selection.current();
    var file = selection.file();
    int line = 0;
    if (element != null) {
      var location = reviewElement(element, file);
      if (location != null) {
        file = location.file();
        line = location.line();
      } else {
        if (file == null) file = editor.currentFile();
        if (file != null && file.equals(editor.currentFile())) line = editor.caretLine();
      }
    }
    reviewReturn =
        new ReviewReturn(
            links.selectedTaskPane(),
            element,
            file,
            line,
            links.currentAddress(),
            workFocus(),
            editor.currentFile(),
            editor.caretLine(),
            editor.caretColumn());
  }

  private ElementLocation reviewElement(String name, Path file) {
    for (var element : lsp.elements()) {
      if (!element.name().equals(name)) continue;
      var location = ElementLocation.from(element, site.designFiles()).orElse(null);
      if (location != null && (file == null || file.equals(location.file()))) return location;
    }
    return null;
  }

  private void showReviewTab(boolean focus) {
    rememberReviewReturn();
    comparisonPaused = false;
    if (focus) links.focusPane("review");
    else links.showPane("review");
    showComparison();
  }

  // ---- a job's result ----

  /// Opens the review of a completed, module-owned job right away, through the same steps as
  /// Preview job result but without asking for its id. Nothing is applied until the reviewer
  /// accepts. When a review cannot open now, the result waits and opens as soon as Review is free:
  /// a module holds Solve until its result is decided, so a result must never wait unseen.
  void offerJob(String jobId) {
    if (!SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Job results must be offered on the event thread.");
    if (closed) return;
    if (jobId == null || !JOB_ID.matcher(jobId).matches())
      throw new IllegalArgumentException("A job's id is 64 lowercase hexadecimal digits.");
    results.suggest(jobId);
    var why = previewJob(jobId);
    if (why == null) return;
    var source = previews.origin(jobId, lsp.connectionGeneration());
    String title = source == null ? "The job result" : source.source().title();
    // A solve Review can no longer accept says "Solve again", so the new result takes its place.
    if (solves.single() != null && solves.needsRerun() && !work.busy() && !changingFiles) {
      declineStore(title + " replaced the out-of-date solve. No files changed.");
      return;
    }
    status.message(title + " is ready and opens in Review next. " + why);
    links.changed();
  }

  /// Opens a result that finished while Review was busy, once nothing holds Review. Reads the live
  /// offer each time, so a result that was decided or replaced meanwhile is never opened.
  private void scheduleWaitingJob() {
    if (closed || waitingJobQueued) return;
    waitingJobQueued = true;
    SwingUtilities.invokeLater(() -> {
      waitingJobQueued = false;
      if (closed) return;
      var waiting = previews.waiting(lsp.connectionGeneration());
      if (waiting != null) previewJob(waiting);
    });
  }

  /// The extension can leave at any point. Until a write succeeds, this checkpoint is provisional
  /// and declining the request must leave every file in the site alone.
  void reviewExtension(
      Proposal.NamedSource source,
      WorkspaceEdit edit,
      BooleanSupplier active,
      Consumer<Optional<WorkspaceEditApplier.Refused>> done) {
    if (!SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Proposals must be requested on the event thread.");
    var why = unavailableReason(SAVE_CHECKPOINT);
    if (why != null) {
      done.accept(Optional.of(new WorkspaceEditApplier.Refused(why)));
      return;
    }
    changingFiles = true;
    var boundaries = editor.historyBoundaries();
    checkpointStep(
        () -> checkpoints.startNamed(proposal, source),
        note -> {
          long checkpoint = proposal.checkpoint().orElseThrow().id();
          addresses.capture(checkpoint);
          var draft = new ExtensionDraft(checkpoint, source, note, done);
          editor.saveReviewDraft(
              edit,
              active,
              result -> {
                if (!result.changed()) {
                  abandonExtension(draft, result.refusal().orElseThrow());
                  return;
                }
                history.markDraft(checkpoint, boundaries);
                publishExtension(draft, result);
              });
        },
        problem -> {
          changingFiles = false;
          done.accept(Optional.of(new WorkspaceEditApplier.Refused(problem.toString())));
        });
  }

  private record ExtensionDraft(
      long checkpoint,
      Proposal.NamedSource source,
      String note,
      Consumer<Optional<WorkspaceEditApplier.Refused>> done) {}

  private void publishExtension(ExtensionDraft draft, ReviewDraft result) {
    rememberReviewReturn();
    checkpointStep(
        () -> {
          proposal.publishDraft(draft.checkpoint());
          return site.discoverDesignFiles();
        },
        files -> {
          changingFiles = false;
          reviewSession.clearReview();
          links.sitePublished(files);
          showReviewTab(true);
          status.message(
              result
                  .refusal()
                  .map(WorkspaceEditApplier.Refused::message)
                  .orElse(
                      "Review "
                          + draft.source().title()
                          + ". Accept keeps these local changes. Reject restores the checkpoint."
                          + draft.note()));
          refresh();
          draft.done().accept(result.refusal());
        },
        problem -> {
          changingFiles = false;
          reviewProblem(
              "The proposal is open, but Studio couldn’t refresh its files.",
              problem.toString(),
              "Retry",
              REFRESH,
              this::refresh);
          refresh();
          draft.done().accept(result.refusal());
        });
  }

  private void abandonExtension(ExtensionDraft draft, WorkspaceEditApplier.Refused refusal) {
    checkpointStep(
        () -> {
          proposal.abandonDraft(draft.checkpoint());
          return refusal;
        },
        result -> {
          changingFiles = false;
          closeReview();
          draft.done().accept(Optional.of(result));
        },
        problem -> {
          changingFiles = false;
          reviewProblem(
              "Studio couldn’t close the unused checkpoint. Review the site files.",
              problem.toString(),
              null,
              null,
              null);
          draft.done().accept(Optional.of(refusal));
        });
  }

  /// Asks for the id of an earlier job, suggesting the latest one, and previews its result.
  private void previewJob() {
    long connection = lsp.connectionGeneration();
    var chosen = jobChoice.job(results.lastJob());
    if (chosen.isEmpty()) return;
    if (connection != lsp.connectionGeneration()) {
      status.message("The engine connection changed. Choose a job from the current connection.");
      return;
    }
    var id = chosen.get().strip();
    if (!JOB_ID.matcher(id).matches()) {
      status.message("A job's id is 64 lowercase hexadecimal digits.");
      return;
    }
    var refusal = previewJob(id);
    if (refusal != null) status.message(refusal);
  }

  /// The chooser runs a nested event loop. A module can offer the same result, or another proposal
  /// can take Review, before the builder confirms the job id.
  private String previewJob(String id) {
    if (openingJob != null && openingJob.id().equals(id) && results.current(openingJob))
      return null;
    var reason = unavailableReason(PREVIEW_JOB);
    if (reason != null) return reason;
    var open = solves.single();
    if (open != null) {
      if (!open.offer().job().equals(id) || !results.owns(open))
        return "Accept or discard the open job result first.";
      showReviewTab(true);
      return null;
    }
    var query = results.query(id);
    openingJob = query;
    background(
        () -> results.prepare(proposal, query),
        prepared -> {
          openingJob = null;
          preview(prepared, query);
        },
        problem -> {
          openingJob = null;
          if (retired(query)) return;
          previews.decide(id, query.origin(), "discarded");
          if (problem instanceof ServeError.Unknown) {
            reviewProblem(
                "The engine doesn’t have a result for job "
                    + id.substring(0, SolveResults.SHORT_JOB)
                    + ".",
                problem.toString(),
                "Review job result…",
                PREVIEW_JOB,
                this::previewJob);
          } else if (query.origin() != null) {
            reviewProblem(
                "Studio couldn’t open this solve result. Solve again.",
                problem.toString(),
                null,
                null,
                null);
          } else {
            reviewProblem(
                "Studio couldn’t open the result for job "
                    + id.substring(0, SolveResults.SHORT_JOB)
                    + ".",
                problem.toString(),
                "Review job result…",
                PREVIEW_JOB,
                this::previewJob);
          }
        });
    return null;
  }

  private boolean retired(SolveResults.JobQuery query) {
    if (results.current(query)) return false;
    previews.revokeData(query.id(), query.origin(), "discarded");
    status.message("This solve was replaced or disconnected. Solve again.");
    return true;
  }

  private void preview(SolveResults.PreviewResult prepared, SolveResults.JobQuery query) {
    if (retired(query)) return;
    var fetched = prepared.fetched();
    var report = fetched.report();
    previews.received(report.job(), query.connection(), report.received());
    if (fetched.store() != null && fetched.store().changesNothing()) {
      background(
          () -> results.discard(fetched.store()).join(),
          ignored -> finishUnchanged(query, null),
          failure -> finishUnchanged(query, failure));
      return;
    }
    var data = previews.reviewing(report.job(), fetched.edit());
    if (fetched.store() != null) {
      StudioDiagnostics.interaction(Interaction.SOLVE_REVIEW);
      var review = fetched.store();
      solves.show(review);
      scene.clear();
      work.retireRefresh();
      solvePreview = data == null ? null : prepared.preview();
      if (solvePreview != null) data.onPresentationEnd(decision -> clearSolvePreview());
      pane.showStore(
          reviewSource(review.origin().source(), ReviewPane.Source.JOB),
          report,
          review.offer(),
          review.files(),
          solvePreview,
          prepared.previewFailed());
      showReviewTab(true);
      if (solvePreview != null) {
        showPreviewSide(Jobs.PreviewSide.PROPOSED);
        if (solvePreview != null)
          links.revealProposalOverlay(
              new ProposalSlices(prepared.preview().before(), prepared.preview().proposed()));
      }
      links.changed();
      return;
    }
    status.message(report.reason());
    if (!report.lines().isEmpty()) {
      status.problem(
          REVIEW_PROBLEM,
          report.reason(),
          "status.details",
          "Details",
          () -> {
            if (GraphicsEnvironment.isHeadless()) return;
            var dialog =
                new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY);
            dialog.heading("Review the job report");
            dialog.body(new JobReportPanel(report));
            dialog.showModal(SwingUtilities.getWindowAncestor(pane), "Job result");
          });
    }
  }

  private void finishUnchanged(SolveResults.JobQuery query, Throwable failure) {
    if (retired(query)) return;
    previews.decide(query.id(), query.origin(), "discarded");
    String outcome = "Solved. Same result as before.";
    if (failure == null) status.message(outcome);
    else
      reviewProblem(
          outcome + " The engine couldn’t discard the job.", failure.toString(), null, null, null);
  }

  private Optional<String> askJob(String suggested) {
    var accepted = new java.util.concurrent.atomic.AtomicReference<String>();
    Messages.askValidated(
        SwingUtilities.getWindowAncestor(pane),
        "Review job result",
        "Job ID",
        suggested,
        "Use the 64 lowercase hexadecimal digits from the engine.",
        "Review result",
        entered -> {
          var id = entered.strip();
          if (!JOB_ID.matcher(id).matches()) return "Enter 64 lowercase hexadecimal digits.";
          accepted.set(id);
          return null;
        });
    return Optional.ofNullable(accepted.get());
  }

  boolean deferSolveAcceptance(String reason) {
    // A review set's Accept is pressed again once the design check ends; it is never queued.
    if (solves.batch() != null || !EditorPanel.SOLVE_ADMISSION_WAIT.equals(reason)) return false;
    if (!solveAcceptanceDeferred()) {
      noteWorkFocus();
      deferSolveAcceptance(editor.designEditGeneration());
    }
    return true;
  }

  private void deferSolveAcceptance(long designGeneration) {
    var waiting = solves.defer(designGeneration);
    pane.solveAcceptanceButton(CANCEL_ACCEPT, "Cancel accept");
    showSolveAcceptanceProgress(EditorPanel.SOLVE_ADMISSION_WAIT);
    refreshActions();
    links.changed();
    // The check might have finished between the original refusal and queuing the press.
    SwingUtilities.invokeLater(() -> resumeSolveAcceptance(waiting));
  }

  private void clearDeferredSolveAcceptance() {
    solves.cancelDeferred();
    resetDeferredPresentation();
  }

  private void resetDeferredPresentation() {
    pane.solveAcceptanceButton(ACCEPT, "Accept");
    status.setSolveConfirmation(null);
  }

  private void resumeSolveAcceptance(SolveReviews.Deferred waiting) {
    if (closed || editor.solverAcceptanceReason() != null || !solves.claim(waiting)) return;
    resetDeferredPresentation();
    var review = waiting.review();
    var refusal = solves.deferredRefusal(waiting, editor.designEditGeneration(), results::owns);
    if (refusal != null) {
      solves.requireRerun(review);
      previews.revokeData(review.offer().job(), review.origin(), "discarded");
      var problem =
          switch (refusal) {
            case REPLACED -> "This solve was replaced or disconnected. Solve again.";
            case DESIGN_CHANGED -> "This proposal is out of date: the design changed. Solve again.";
          };
      status.problem(REVIEW_PROBLEM, problem, null, null, null);
      refreshActions();
      links.changed();
      return;
    }
    acceptSolve(review, waiting.generation());
  }

  private void showSolveAcceptanceProgress(String message) {
    status.clearProblem(REVIEW_PROBLEM);
    status.message(null);
    var progress = Ui.small(message, "text-secondary");
    progress.setName("solveAcceptanceProgress");
    status.setSolveConfirmation(progress);
  }

  private void acceptSolve(SolveReviews.Offer review, long designGeneration) {
    changingFiles = true;
    showSolveAcceptanceProgress("Saving solve files.");
    pane.solveAcceptanceButton(ACCEPT, "Saving");
    editor.acceptSolvers(
        review.requests(),
        solverHost(review),
        (accepted, problem) -> {
          if (closed) return;
          pane.solveAcceptanceButton(ACCEPT, "Accept");
          if (problem == null) publishAcceptedSolve(review, accepted);
          else showSolveRefusal(review, designGeneration, problem);
        });
    pane.refreshActions();
    links.changed();
  }

  private void showSolveRefusal(
      SolveReviews.Offer review, long designGeneration, WorkspaceEditApplier.Refused problem) {
    changingFiles = false;
    boolean admissionWait =
        problem.details() == null && EditorPanel.SOLVE_ADMISSION_WAIT.equals(problem.message());
    if (review instanceof SolveReviews.Single && admissionWait) {
      deferSolveAcceptance(designGeneration);
      return;
    }
    status.setSolveConfirmation(null);
    if (problem.details() == null) status.message(problem.message());
    else {
      solves.requireRerun(review);
      if (review instanceof SolveReviews.Single single)
        previews.revokeData(single.offer().job(), single.origin(), "discarded");
      else pane.solveOutOfDate(problem.message());
      reviewProblem(problem.message(), problem.details(), null, null, null);
    }
    if (review instanceof SolveReviews.Single) pane.refreshActions();
    else refreshActions();
    links.changed();
  }

  private void publishAcceptedSolve(SolveReviews.Offer review, List<SolverOffer> accepted) {
    if (review instanceof SolveReviews.Batch) changingFiles = false;
    history.remember(
        proposal,
        proposal.keepAcceptedSolve(),
        accepted.stream().map(SolverOffer::design).distinct().toList());
    var decision = history.last();
    if (review instanceof SolveReviews.Single single) {
      discardAcceptedJob(single, decision);
      previews.decide(single.offer().job(), single.origin(), "accepted");
    }
    solves.clear();
    changingFiles = false;
    closeReview();
    showSolveConfirmation();
    links.changed();
  }

  private void discardAcceptedJob(SolveReviews.Single review, DesignHistory.Step decision) {
    // Discard is engine housekeeping after the local acceptance and its undo are durable.
    var job = review.offer().job();
    results
        .discard(review)
        .whenComplete((ignored, failure) -> {
          if (failure == null) return;
          SwingUtilities.invokeLater(() -> {
            if (!closed && !isOpen() && history.last() == decision && proposal.canUndoSolve())
              status.message(SolveResults.discardFailure(job, failure).strip());
          });
        });
  }

  /// The host an acceptance reports its checkpoints to, for one solve or a review set.
  private SolverAcceptance.Host solverHost(SolveReviews.Offer review) {
    var owner = proposal;
    return new SolverAcceptance.Host() {
      public SolverAcceptance.Buffer buffer(Path path) {
        return editor
            .editBuffer(path)
            .map(b -> new SolverAcceptance.Buffer(b.text(), b.version()))
            .orElse(null);
      }

      public String checkpoint() throws IOException {
        return owner.checkpointBeforeSolve();
      }

      public void checkpointRolledBack(String before) throws IOException {
        owner.checkpointRolledBack(before);
      }

      public boolean current() {
        return solves.canCommit(review, results::owns);
      }

      public void checkpointAccepted(List<SolverOffer> accepted) throws IOException {
        owner.checkpointAcceptedSolve(accepted);
      }
    };
  }

  // ---- a review set ----

  /// Why Solve everything out of date cannot run now, or null when it can.
  String solveOutOfDateReason(boolean engineReady) {
    if (site.isDemo()) return "Solving requires a local site. The demo changes no files.";
    if (!results.canRun(engineReady)) return "The engine is not ready.";
    var setup = setupReason();
    if (setup != null) return setup;
    if (results.running() != null) return "Studio is solving everything out of date.";
    if (solves.batch() != null && !solves.needsRerun())
      return "Accept or reject the open solves first.";
    if (solves.single() != null) return "Accept or discard the open job result first.";
    if (agent.reserved()) return "Wait for the current agent turn to finish.";
    if (work.busy() || changingFiles) return "Wait for the current proposal step to finish.";
    if (proposal.isOpen()) return "Decide the changes in Review first.";
    // The engine solves the saved design files.
    return editorReason(true);
  }

  /// Runs `ae solve --stale` and opens its review set. A set that can no longer be accepted is
  /// replaced; nothing is written until Accept.
  void solveOutOfDate(Invocation invocation) {
    var why = solveOutOfDateReason(invocation != null);
    if (why != null) {
      status.message(why);
      return;
    }
    if (solves.batch() != null) {
      solves.clear();
      closeReview();
    }
    var run = results.startRun(editor.designEditGeneration(), System.nanoTime());
    solveStarted();
    status.message("Checking what is out of date.");
    background(
        () ->
            results.prepareSet(
                proposal,
                run,
                invocation,
                progress -> {
                  if (results.running() == run) status.message(progressText(progress));
                }),
        prepared -> {
          if (results.finishRun(run)) showSet(prepared.afterCancellation(run), run);
        },
        problem -> {
          if (!results.finishRun(run)) return;
          reviewProblem(
              "Studio couldn’t open these solves. No files changed. Solve again.",
              problem.toString(),
              null,
              null,
              null);
        });
  }

  /// Whether a solve of everything out of date is running, which Cancel solve stops.
  boolean staleSolveRunning() {
    return results.running() != null;
  }

  /// Stops a running solve of everything out of date, from Cancel solve or when the workspace
  /// closes. The run then ends as [StaleSolveEvents.Cancelled] and offers nothing.
  void cancelStaleSolve() {
    var run = results.running();
    if (run == null) return;
    if (!closed) status.message("Cancelling the solve.");
    run.command().cancel();
  }

  /// Where the run is, from its events. The run does not say how many elements it will solve before
  /// it ends, so only the element and its place so far are given.
  static String progressText(StaleSolveEvents.Progress progress) {
    var text = "Solving " + progress.element() + " (element " + progress.job() + ")";
    if (progress.done() >= 0 && progress.total() > 0)
      return text + ". " + progress.done() + " of " + progress.total() + " done.";
    return text + ".";
  }

  private void showSet(SolveResults.PreparedSet prepared, SolveResults.Run run) {
    switch (prepared.outcome()) {
      case StaleSolveEvents.ReviewSet set when set.jobs().isEmpty() ->
          status.message("Nothing is out of date. No files changed.");
      case StaleSolveEvents.ReviewSet set -> {
        StudioDiagnostics.interaction(Interaction.SOLVE_REVIEW);
        solves.show(
            new SolveReviews.Batch(prepared.members(), run.designGeneration(), run.started()));
        scene.clear();
        work.retireRefresh();
        var entries = new ArrayList<ReviewPane.SetEntry>();
        for (var member : prepared.members())
          entries.add(
              new ReviewPane.SetEntry(
                  member.job().element(),
                  new ReviewPane.Source(member.job().element(), member.job().component()),
                  member.report(),
                  member.offer().store(),
                  member.files()));
        pane.showStoreSet(entries);
        showReviewTab(true);
        status.message(
            set.jobs().size() == 1
                ? "1 solve is ready for review."
                : set.jobs().size()
                    + " solves are ready for review. Accept or reject them together.");
        noteSetChanged();
      }
      case StaleSolveEvents.Refused refused -> showRefusedSet(refused);
      case StaleSolveEvents.Cancelled cancelled -> status.message(cancelledText(cancelled));
      case StaleSolveEvents.Failed failed ->
          reviewProblem(
              "The solve failed. No proposal is open for review.",
              failed.message(),
              null,
              null,
              null);
      case StaleSolveEvents.Invalid invalid ->
          reviewProblem(
              "Studio couldn’t read the engine’s solve output. No proposal is open for review.",
              invalid.reason(),
              null,
              null,
              null);
    }
    links.changed();
  }

  /// A cancelled run offers nothing. The engine could not tidy up, so the folders of the jobs it
  /// started stay, and the builder is told where.
  static String cancelledText(StaleSolveEvents.Cancelled cancelled) {
    if (cancelled.jobs().isEmpty()) return "Solve cancelled. No files changed.";
    var elements = cancelled.jobs().stream().map(StaleSolveEvents.Job::element).toList();
    return "Solve cancelled. No files changed. The "
        + (cancelled.finished() ? "finished " : "unfinished ")
        + (elements.size() == 1 ? "solve of " : "solves of ")
        + String.join(", ", elements)
        + (elements.size() == 1 ? " stays" : " stay")
        + " in .ae/jobs.";
  }

  /// A run that ended without a review set offers nothing to accept, not even the jobs that were
  /// done before the one that stopped.
  private void showRefusedSet(StaleSolveEvents.Refused refused) {
    var details = new StringBuilder();
    for (var finding : refused.findings())
      details
          .append(finding.code())
          .append(' ')
          .append(finding.cause())
          .append(": ")
          .append(finding.message())
          .append('\n');
    var ended = refused.ended();
    if (ended.isPresent()) {
      var report = ended.get().result().orElseThrow().report();
      details.append('\n').append(report.summary()).append('\n');
      for (var stop : report.stops()) details.append(stop.reason()).append('\n');
    }
    String headline;
    if (!refused.cycles().isEmpty()) {
      headline =
          "Nothing was solved. These elements read each other’s results in a loop, so none can be"
              + " solved first: "
              + String.join("; ", refused.cycles().stream().map(f -> f.name()).toList())
              + ".";
    } else if (ended.isPresent()) {
      headline =
          "Nothing was solved for review. "
              + ended.get().element()
              + " "
              + ended.get().result().orElseThrow().outcome().name().toLowerCase(Locale.ROOT)
              + ", so no solve is offered.";
    } else {
      headline = "Nothing was solved. " + refused.findings().getFirst().message();
    }
    reviewProblem(headline, details.toString(), null, null, null);
  }

  private SetBlock setAcceptBlock() {
    var block =
        solves.batchBlock(
            editor.designEditGeneration(),
            design -> editor.hasTab(design) || editor.openVersion(design) != null,
            editor::solverAcceptanceReason);
    return switch (block) {
      case null -> null;
      case SolveReviews.Block.OutOfDate ignored ->
          new SetBlock(SetBlock.Kind.OUT_OF_DATE, SET_CHANGED);
      case SolveReviews.Block.CloseFile close ->
          new SetBlock(
              SetBlock.Kind.CLOSE_FILE,
              "Close "
                  + close.design()
                  + " to accept. These solves were made from the saved file.");
      case SolveReviews.Block.Wait wait -> new SetBlock(SetBlock.Kind.WAIT, wait.reason());
    };
  }

  private void declineSet(String outcome) {
    solves.clear();
    closeReview();
    status.message(outcome);
    links.changed();
  }

  /// A design edit after the run means the set no longer matches the design, so Review says so at
  /// once and offers to solve again, as a single solve's Review does.
  private void noteSetChanged() {
    var set = solves.batch();
    if (set == null || changingFiles) return;
    if (!solves.outOfDate(set, editor.designEditGeneration())) return;
    solves.requireRerun(set);
    pane.solveOutOfDate(SET_CHANGED);
    refreshActions();
    links.changed();
  }

  void fileOperationsChanged() {
    if (closed) return;
    invalidateSavedEvidence();
    noteSetChanged();
    if (showingSolveConfirmation && acceptedDesignGeneration != editor.designEditGeneration())
      clearSolveConfirmation();
    noteDesignChangedAfterSolve();
    refreshActions();
    var waiting = solves.pending();
    if (waiting != null && editor.solverAcceptanceReason() == null)
      SwingUtilities.invokeLater(() -> resumeSolveAcceptance(waiting));
    scheduleWaitingJob();
  }

  /// Whether the open solve's design file is no longer at the version the solve was made from, as
  /// Accept checks first: an edit, a close or a reopen since, which no later step undoes.
  private boolean designChangedAfterSolve(SolveReviews.Single review) {
    return review.designChanged(editor.openVersion(review.offer().design()));
  }

  /// A solve whose design changed after it can never be accepted, so Review says so as soon as it
  /// does, not once Accept is pressed. The result's preview ends, as a refused Accept ends it, so
  /// Solve can run again and its result takes this one's place.
  private void noteDesignChangedAfterSolve() {
    var review = solves.single();
    if (review == null
        || changingFiles
        || solveAcceptanceDeferred()
        || !designChangedAfterSolve(review)) return;
    pane.solveOutOfDate(DESIGN_CHANGED);
    if (solves.needsRerun()) return;
    solves.requireRerun(review);
    previews.revokeData(review.offer().job(), review.origin(), "discarded");
    links.changed();
  }

  private void refreshActions() {
    pane.refreshActions();
    refreshComparisonActions();
    updateAgentReviewNotice();
    var why = links.actions().unavailableReason(UNDO_ACCEPT);
    undoStatus.setVisible(why == null);
  }

  private void showSolveConfirmation() {
    var saved = Ui.small("Solve accepted.", "text-secondary");
    saved.setName("solveAcceptanceComplete");
    status.setSolveConfirmation(Ui.row(StudioTheme.px("space-4"), saved, undoStatus));
    showingSolveConfirmation = true;
    acceptedDesignGeneration = editor.designEditGeneration();
    acceptedAtNanos = System.nanoTime();
    refreshActions();
  }

  private void clearSolveConfirmation() {
    if (!showingSolveConfirmation) return;
    showingSolveConfirmation = false;
    status.setSolveConfirmation(null);
  }

  private void declineStore() {
    declineStore("Job result rejected. No files changed.");
  }

  private void declineStore(String outcome) {
    if (solveAcceptanceDeferred()) clearDeferredSolveAcceptance();
    var review = solves.single();
    if (retired(review)) return;
    background(
        () -> results.discard(review).join(),
        discarded -> {
          if (retired(review)) return;
          previews.decide(review.offer().job(), review.origin(), "rejected");
          solves.clear();
          closeReview();
          status.message(outcome);
        },
        failure -> {
          if (!retired(review))
            reviewProblem(
                "The engine couldn’t discard this job. Try Reject again.",
                failure.toString(),
                null,
                null,
                null);
        });
  }

  private boolean retired(SolveReviews.Single review) {
    if (solves.single() != review) return true;
    if (results.owns(review)) return false;
    previews.revokeData(review.offer().job(), review.origin(), "discarded");
    solves.clear();
    closeReview();
    status.message("This solve was replaced or disconnected. No files changed.");
    return true;
  }

  private void decide(Command command) {
    switch (reviewDecisions()
        .admit(command, pane.proposalFiles.selectedPath(), editor.dirtyFiles())) {
      case Block block -> status.message(block.reason());
      case Decision decision -> {
        if (command.keeps()) keep(decision);
        else undo(decision);
      }
    }
  }

  private void keep(Decision decision) {
    switch (decision.target()) {
      case HELD_REVIEW ->
          editor
              .replayHistory(history.reopened(), true)
              .thenAccept(refusal -> refusal.ifPresent(status::message));
      case FILES -> keepFiles(decision);
      case CHECKPOINT -> keepCheckpoint(decision);
    }
  }

  private void keepCheckpoint(Decision decision) {
    var owner = proposal;
    var published = decision.comparison();
    boolean agent = decision.view().agentReview();
    // The check can become usable between publishing Review and pressing Keep. Give history the
    // address request while the accepted files still describe that check.
    if (!agent) present(() -> loadAddressesBeforeKeep(published));
    checkpointStep(
        () -> checkpoints.accept(owner, published),
        kept -> {
          if (!agent) present(() -> loadAcceptedAddresses(published));
          history.remember(owner, kept, List.of());
          closeReview();
          decided(agent, "Changes kept.");
        },
        this::acceptFailed);
  }

  private void acceptFailed(Throwable problem) {
    if (problem instanceof CheckpointStore.StaleReview)
      reviewProblem(
          "The saved files don’t match this comparison. Refresh Review and try again.",
          problem.getMessage(),
          "Refresh review",
          REFRESH,
          this::refresh);
    else
      reviewProblem("Studio couldn’t accept these changes.", problem.toString(), null, null, null);
  }

  private void sendBack() {
    var comment = pane.comment();
    if (comment.isEmpty()) {
      showReviewTab(true);
      pane.focusComment();
      status.message("Write a comment in the review pane, then send the proposal back.");
      return;
    }
    var message = comment.orElseThrow();
    var conversation = handoff.get();
    checkpointStep(
        () -> proposal.sendBack(List.of(message)),
        kept -> {
          pane.clearComment();
          status.message("Saved " + count(kept.size(), "comment") + " for the agent.");
          refresh();
          if ("review".equals(links.selectedTaskPane())) links.focusPane("agent");
          conversation.handOff(kept.getFirst().proposal().orElseThrow(), kept);
        });
  }

  private void keepFiles(Decision decision) {
    var owner = proposal;
    checkpointStep(
        () -> checkpoints.keepFiles(owner, decision),
        acceptance -> {
          if (isOpen()) refresh();
          else {
            if (acceptance != null) history.remember(owner, acceptance, List.of());
            closeReview();
          }
          var says =
              decision.command().singleFile()
                  ? "Kept " + decision.files().getFirst().path() + "."
                  : "Changes kept.";
          decided(decision.view().agentReview(), says);
        },
        this::acceptFailed);
  }

  private void undo(Decision decision) {
    var owner = proposal;
    if (decision.target() == Target.FILES)
      confirmUndo(checkpoints.prepareFileUndo(owner, decision));
    else
      background(
          () -> checkpoints.prepareCheckpointUndo(owner, decision),
          undo -> {
            if (currentUndo(decision)) confirmUndo(undo);
          });
  }

  private void confirmUndo(CheckpointReview.Undo undo) {
    var decision = undo.decision();
    var plan = undo.plan();
    var approval = new RestoreApproval(editor, plan, decision.view().checkpoint());
    if (!plan.empty() && !confirmReject(decision.rejection(plan), approval.unsaved())) {
      if (decision.target() != Target.FILES) status.message("The proposal is kept.");
      return;
    }
    if (currentUndo(decision))
      restore(approval, undo.apply(), result -> finishUndo(decision, result));
  }

  private boolean currentUndo(Decision decision) {
    if (closed) return false;
    if (reviewDecisions().recheck(decision, editor.dirtyFiles()) instanceof Block block) {
      status.message(block.reason());
      return false;
    }
    return true;
  }

  private void finishUndo(Decision decision, CheckpointReview.Restored result) {
    boolean agent = decision.view().agentReview();
    switch (decision.target()) {
      case FILES -> {
        if (isOpen()) refresh();
        else closeReview();
        var says =
            decision.command().singleFile()
                ? "Undid the agent’s changes to " + decision.files().getFirst().path() + ". "
                : "Changes undone. ";
        decided(
            agent,
            says + "The agent’s version is saved as checkpoint " + result.backup() + ".",
            result.backup());
      }
      case CHECKPOINT -> {
        closeReview();
        decided(agent, rejectionMessage(agent, result), result.backup());
      }
      case HELD_REVIEW -> {
        history.dropReopened();
        closeReview();
        decided(agent, "Review closed. Your current files are kept.");
      }
    }
  }

  private static String rejectionMessage(boolean agent, CheckpointReview.Restored result) {
    var done = result.restoration();
    return (agent ? "Changes undone. " : "Proposal rejected. ")
        + count(done.written().size(), "file")
        + " put back, "
        + count(done.deleted().size(), "file")
        + (agent ? " removed. The agent’s version" : " deleted. The proposed version")
        + " is saved as checkpoint "
        + result.backup()
        + ".";
  }

  /// Swing can dispatch another action during confirmation. Recheck ownership and the approved
  /// checkpoint before reserving the tabs. The store verifies the bytes on its worker.
  private void restore(
      RestoreApproval approval,
      ProposalWork.Operation<CheckpointReview.Restored> operation,
      Consumer<CheckpointReview.Restored> complete) {
    if (closed) return;
    if (agentOwnsDisk()) {
      status.message("Wait for the agent to finish, then review the changes before restoring.");
      return;
    }
    if (busy()
        || solves.open()
        || !approval.covers(proposal.checkpoint())
        || !editor.beginRestore(approval)) {
      status.message("The open files changed or are busy. Review them before restoring.");
      return;
    }
    changingFiles = true;
    checkpointStep(
        () -> checkpoints.restore(operation),
        result -> {
          editor.syncAfterRestore(
              RestoredFiles.from(result.applied()),
              approval.revisions(),
              false,
              failures -> {
                finishRestore();
                links.sitePublished(result.files());
                result
                    .interruption()
                    .ifPresentOrElse(this::reportInterruption, () -> complete.accept(result));
                if (!failures.isEmpty())
                  status.message(
                      "The files were restored, but Studio couldn’t reload "
                          + String.join(", ", failures));
              });
        },
        failure -> {
          finishRestore();
          reviewProblem(
              "Studio couldn’t restore these files. Review them again.",
              failure.toString(),
              null,
              null,
              null);
        });
  }

  private void finishRestore() {
    changingFiles = false;
    editor.finishFileReconciliation();
    refreshActions();
    links.changed();
    scheduleWaitingJob();
  }

  String acceptUndoName() {
    return history.last() != null
        ? "Undo " + history.last().name
        : solves.single() == null && proposal != null && proposal.canUndoSolve()
            ? "Undo Accept solve"
            : "Undo Accept proposal";
  }

  private void undoAccept() {
    history.adoptLast(proposal);
    if (history.last() == null) {
      status.message("This acceptance did not change any files.");
      return;
    }
    editor
        .replayHistory(history.last(), false)
        .thenAccept(refusal -> refusal.ifPresent(status::message));
  }

  private final class HistoryView implements ProposalHistory.ReplayPresentation {
    @Override
    public void replayStarted() {
      changingFiles = true;
      links.changed();
    }

    @Override
    public void replayFinished(Proposal.Acceptance decision, boolean redo, String problem) {
      completeAcceptanceReplay(decision, redo, problem);
    }
  }

  private void completeAcceptanceReplay(
      Proposal.Acceptance decision, boolean redo, String problem) {
    changingFiles = false;
    if (problem == null && !closed) {
      if (decision.solve()) {
        clearSolveConfirmation();
        showIdleReview();
        status.message(
            redo ? "Solve accepted again." : "Solve undone. The earlier files are back in place.");
      } else if (redo) {
        closeReview();
        decided(decision.agent(), "Changes kept.");
      } else {
        // The decision comes back where the builder is working: Command Z does not
        // move focus into Review.
        showReviewTab(false);
        refresh();
        decided(
            decision.agent(),
            decision.agent()
                ? "Keep undone. The agent’s changes are open for review again."
                : "Accept undone. The proposal is open again for review.");
      }
      refreshActions();
      links.changed();
    }
  }

  /// Runs `work` on the controller's thread, with the commands unavailable until it ends, then
  /// `done` on the event thread with what it gave. A failure is said on the status bar.
  private <T> void background(ProposalWork.Operation<T> operation, Consumer<T> done) {
    background(operation, done, this::reviewFailed);
  }

  private <T> void checkpointStep(ProposalWork.Operation<T> operation, Consumer<T> done) {
    checkpointStep(operation, done, this::reviewFailed);
  }

  private void reviewFailed(Throwable failure) {
    reviewProblem(
        "Studio couldn’t finish this Review action.", failure.toString(), null, null, null);
  }

  private void reviewProblem(
      String headline, String detail, String label, String actionId, Runnable action) {
    status.message(null);
    status.problem(
        REVIEW_PROBLEM,
        headline,
        "status.details",
        "Details",
        () -> {
          if (GraphicsEnvironment.isHeadless()) return;
          var dialog =
              new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY);
          dialog.heading(headline);
          dialog.body(ProblemDetails.disclosure("reviewProblemDetails", detail));
          if (action != null) {
            var next = dialog.primary(label);
            next.setActionCommand(actionId);
            next.addActionListener(event -> {
              dialog.dismiss();
              SwingUtilities.invokeLater(action);
            });
          }
          dialog.showModal(SwingUtilities.getWindowAncestor(pane), "Review");
        });
  }

  private <T> void background(
      ProposalWork.Operation<T> operation, Consumer<T> done, Consumer<Throwable> failedStep) {
    runStep(operation, null, done, failedStep);
  }

  private <T> void checkpointStep(
      ProposalWork.Operation<T> operation, Consumer<T> done, Consumer<Throwable> failedStep) {
    runStep(operation, editor::reserveSiteWrite, done, failedStep);
  }

  private <T> void runStep(
      ProposalWork.Operation<T> operation,
      ProposalWork.Reservation write,
      Consumer<T> done,
      Consumer<Throwable> failedStep) {
    status.clearProblem(REVIEW_PROBLEM);
    work.step(
        operation,
        write,
        () -> {
          links.changed();
          pane.refreshActions();
        },
        (value, problem) -> {
          if (closed) return;
          try {
            if (problem != null) failedStep.accept(problem);
            else done.accept(value);
          } finally {
            pane.refreshActions();
            links.changed();
            scheduleWaitingJob();
          }
        });
  }

  private void showIdleReview() {
    if (proposal == null) pane.showNone(false);
    else
      proposal
          .lastAcceptedSolve()
          .ifPresentOrElse(
              pane::showAcceptedSolve, () -> pane.showNone(proposal.manualCheckpoint()));
  }

  /// The proposal ended, so the pane, the 3D view and the findings stop showing it.
  private void closeReview() {
    boolean restoreLocation =
        !pane.showingAgent()
            || !comparisonPaused
                && (editor.comparing()
                    || pane.isShowing()
                    || "review".equals(links.selectedTaskPane()));
    clearSolvePreview();
    scheduleWaitingJob();
    reviewSession.closeReview();
    savedReviewPublication = null;
    comparisonPaused = false;
    editor.resetComparisonSearch();
    agentComparison = null;
    checkpoints.closeCells();
    work.retireRefresh();
    scene.clear();
    pane.setFindings(List.of());
    showIdleReview();
    showComparison();
    updateAgentReviewNotice();
    var previous = reviewReturn;
    reviewReturn = null;
    if (previous != null && restoreLocation) restoreReviewLocation(previous);
  }

  private void restoreReviewLocation(ReviewReturn previous) {
    links.changed();
    if (previous.pane() != null && !previous.pane().equals("review")) {
      links.showPane(previous.pane());
    }
    if (previous.element() != null) {
      var location =
          lsp.designCurrent() ? reviewElement(previous.element(), previous.file()) : null;
      if (location != null) editor.restoreOpenElement(location.file(), location.line(), 1);
      else if (previous.file() != null)
        editor.restoreOpenElement(previous.file(), previous.line(), 1);
    }
    selection.select(previous.element(), previous.file());
    if (previous.caretFile() != null)
      editor.restoreOpenElement(previous.caretFile(), previous.caretLine(), previous.caretColumn());
    // The element and the address in it are what the builder was working on: they stay, and
    // focus goes back to where the builder was, not to Review or the agent.
    if (previous.element() != null && previous.address() != null)
      links.showAddress(new DesignAddress(previous.element(), previous.address()));
    restoreFocus(previous.focus());
  }

  // ---- the review ----

  /// Makes the review again from the files and design cells as they are now, off the event thread.
  /// A read of the agent's saved files that failed is asked again, possibly of a different engine.
  void refresh() {
    if (closed || solves.single() != null) return;
    if (!isOpen()) {
      if (review() != null) closeReview();
      return;
    }
    reviewSession.retryFailedSaved();
    var owner = proposal;
    work.refresh(
        () -> checkpoints.read(owner),
        result -> refreshWrite(owner, result),
        editor::reserveSiteWrite,
        this::publishRefresh);
  }

  private static Optional<ProposalWork.Operation<CheckpointReview.Read>> refreshWrite(
      Proposal owner, CheckpointReview.Read result) {
    if (result.invalidations().isEmpty()) return Optional.empty();
    return Optional.of(() -> {
      owner.applyInvalidations(result.invalidations());
      return result;
    });
  }

  private void publishRefresh(CheckpointReview.Read result, Throwable problem) {
    if (problem == null) show(result.review(), result.compile());
    else
      reviewProblem(
          "Studio couldn’t refresh Review.",
          problem.getMessage() == null ? problem.toString() : problem.getMessage(),
          "Retry",
          REFRESH,
          this::refresh);
  }

  private void refreshSoon() {
    if (!closed) refreshTimer.restart();
  }

  /// The language service changed: when the review is on screen it follows.
  void languageChanged() {
    previews.languageChanged(lsp);
    addresses.languageChanged();
    invalidateSavedEvidence();
    if (isOpen() && (proposal.reopened() || reviewSelected() || pane.showingAgent())) refreshSoon();
    if (isOpen()
        && review() != null
        && addresses.ready()
        && !addresses.snapshot().equals(reviewSession.snapshotAsked())) loadAddresses(review());
  }

  private void show(Review made, Optional<ReviewCompile> cellsCompile) {
    var state = proposal.view();
    boolean reopened = state.reopened();
    var decisions = new ReviewDecisions(state, made);
    var observed = ProposedFileCheck.observe(lsp, links::findings);
    var findings = observed.inFiles(made);
    if (decisions.showsAgentFiles()) {
      savedReviewPublication = null;
      made = observed.caution(made, cellsCompile, reopened);
      reviewSession.show(made, reopened);
      if (reviewSession.changes().isEmpty() && !reviewSession.readingSaved())
        pane.proposalFiles.savedAddressesNote("");
      presentAgentReview(made, decisions, observed, findings, observed.earlierCells(cellsCompile));
    } else if (reopened) {
      savedReviewPublication = null;
      if (!state.agentReview())
        made = ReviewSolveStanding.project(made, true, history.reopenedStanding(), lsp);
      reviewSession.show(made, true);
      presentCheckpointReview(made, findings, true);
    } else {
      showSavedReview(made, cellsCompile, observed, findings);
    }
    loadAddresses(review());
    showComparison();
    updateAgentReviewNotice();
    links.changed();
  }

  private void showSavedReview(
      Review made,
      Optional<ReviewCompile> cellsCompile,
      ProposedFileCheck.Publication observed,
      List<Finding> findings) {
    var text = savedReviewText(made);
    var compared = withoutLiveCells(made, UNSAVED_REVIEW);
    boolean matchesSaved = false;
    if (text == SavedText.MATCHES) {
      compared = savedReviewCells(made, cellsCompile, observed);
      matchesSaved = observed.stillCurrent(lsp);
      if (!matchesSaved) compared = withoutLiveCells(made, UNCHECKED_REVIEW);
    }
    if (!matchesSaved || !observed.sameCheck(savedReviewPublication))
      reviewSession.discardLiveAddresses();
    savedReviewPublication = matchesSaved ? observed : null;
    boolean findingsCurrent =
        matchesSaved && observed.assess(findings).standing() == ProposedFileCheck.Standing.CURRENT;
    reviewSession.show(compared, false);
    presentCheckpointReview(compared, findings, findingsCurrent);
  }

  private Review savedReviewCells(
      Review made, Optional<ReviewCompile> cellsCompile, ProposedFileCheck.Publication observed) {
    // Live cells always name their compile. The retained binding can predate the latest check,
    // including when a source check failed and left the previous binding in place.
    if (cellsCompile.isPresent()) {
      if (!observed.engine().current() || !observed.engine().chosenInputs())
        return withoutLiveCells(made, UNCHECKED_REVIEW);
      if (observed.earlierCells(cellsCompile))
        return withoutLiveCells(made, "These cells are from an earlier design check.");
    }
    return proposal.agentReview() ? made : ReviewSolveStanding.project(made, false, null, lsp);
  }

  private static Review withoutLiveCells(Review review, String note) {
    return review.withDesign(Optional.empty(), note, Optional.empty());
  }

  private SavedText savedReviewText(Review review) {
    return ProposedFileCheck.savedText(review, proposal.decidedFiles(), dirtyDesign(), lsp::buffer);
  }

  private boolean reviewingSavedFiles() {
    return review() != null && !pane.showingAgent() && !proposal.reopened();
  }

  private boolean reviewEvidenceAvailable() {
    return !reviewingSavedFiles()
        || (savedReviewPublication != null
            && savedReviewPublication.stillCurrent(lsp)
            && savedReviewText(review()) == SavedText.MATCHES);
  }

  /// Keep the saved diff and the checkpoint's cells visible while the next check is pending. Retire
  /// the address request as well, so an answer cannot republish spatial evidence.
  private void invalidateSavedEvidence() {
    if (savedReviewPublication == null || !reviewingSavedFiles()) return;
    var text = savedReviewText(review());
    if (text == SavedText.MATCHES && savedReviewPublication.stillCurrent(lsp)) return;
    savedReviewPublication = null;
    reviewSession.discardLiveAddresses();
    var withheld =
        withoutLiveCells(review(), text == SavedText.MATCHES ? UNCHECKED_REVIEW : UNSAVED_REVIEW);
    reviewSession.show(withheld, false);
    presentCheckpointReview(withheld, List.of(), false);
    refreshSoon();
  }

  private void presentAgentReview(
      Review made,
      ReviewDecisions decisions,
      ProposedFileCheck.Publication observed,
      List<Finding> findings,
      boolean earlierCells) {
    var state = decisions.view();
    boolean reopened = state.reopened();
    if (!pane.showingAgent()) scene.clear();
    var conflict = decisions.conflict(editor.dirtyFiles());
    var check = agentCheck(made, state, observed, findings);
    boolean cellsPending = check.cellsPending() && conflict == null && !earlierCells;
    agentComparison = check.comparison(made, conflict != null);
    scene.prepareComparison(agentComparison, cellsPending);
    pane.showAgent(
        made,
        state.checkpoint().orElseThrow().designFiles().size(),
        state.decidedFiles(),
        check.message(),
        check.action(),
        reopened,
        cellsPending);
    pane.proposalFiles.setFindings(
        findings,
        ProposedFileCheck.stoppingElsewhere(observed.findings(), findings),
        check.standing());
    pane.proposalFiles.reviewNotices(
        conflict,
        made.files().stream().anyMatch(file -> !file.data() && file.text())
            && !addresses.canCompare(made.checkpoint()));
    pane.setAddresses(reviewSession.changes());
  }

  private ProposedFileCheck agentCheck(
      Review review,
      ProposalView state,
      ProposedFileCheck.Publication observed,
      List<Finding> findings) {
    if (state.reopened()) return ProposedFileCheck.held();
    if (reviewSession.adopting()) return ProposedFileCheck.adopting();
    return observed.assessFiles(review, state.decidedFiles(), dirtyDesign(), lsp::buffer, findings);
  }

  private List<Path> dirtyDesign() {
    return editor.dirtyFiles().stream()
        .filter(path -> site.designFiles().contains(path) || lsp.buffer(path).isPresent())
        .toList();
  }

  private void presentCheckpointReview(
      Review made, List<Finding> findings, boolean findingsCurrent) {
    agentComparison = null;
    var fallback = proposal.agentReview() ? ReviewPane.Source.AGENT : ReviewPane.Source.CHECKPOINT;
    pane.showReview(made, reviewSource(proposal.namedSource().orElse(null), fallback));
    view = pane.view();
    scene.show(view, made);
    pane.setFindings(findings, findingsCurrent);
    pane.setAddresses(reviewSession.changes());
  }

  private static ReviewPane.Source reviewSource(
      Proposal.NamedSource source, ReviewPane.Source fallback) {
    return source == null ? fallback : new ReviewPane.Source(source.title(), source.extension());
  }

  // ---- what the pane's rows do ----

  private final class PaneHost implements ReviewPane.Host {
    @Override
    public String setAcceptNotice() {
      var block = acceptBlock();
      return block != null && block.kind() == SetBlock.Kind.CLOSE_FILE ? block.text() : null;
    }

    @Override
    public String solveAction() {
      return solves.batch() != null ? SOLVE_OUT_OF_DATE : links.solveAction();
    }

    @Override
    public String solveUnavailableReason() {
      return links.solveUnavailableReason();
    }

    @Override
    public void changeSelected(ChangeTree.Target target) {
      if (!reviewEvidenceAvailable()) return;
      selection.select(target.element());
      if (scene.lookAt(target)) links.showPane("view3d");
    }

    @Override
    public void changeActivated(ChangeTree.Target target) {
      if (!reviewEvidenceAvailable()) return;
      var element =
          lsp.elements().stream().filter(e -> e.name().equals(target.element())).findFirst();
      if (element.isEmpty()) {
        status.message(
            "The element "
                + target.element()
                + " is not in the design now, so it has no definition to open. Its old text is in"
                + " Files.");
        return;
      }
      links.showPane("editor");
      if (!editor.reveal(element.get()))
        status.message("Cannot open element: invalid source location.");
    }

    @Override
    public void fileActivated(Review.FileDiff file, int line) {
      if (file.kind() == FileChange.Kind.DELETED) {
        status.message(file.path() + " is deleted, so there is no file to open.");
        return;
      }
      links.showPane("editor");
      editor.open(Path.of(file.path()), line, 1);
    }

    @Override
    public void findingActivated(Finding finding) {
      if (reviewEvidenceAvailable()) links.openFinding(finding);
    }

    @Override
    public void viewChosen(ReviewView next) {
      invalidateSavedEvidence();
      if (pane.view() != next) return;
      view = next;
      if (review() != null) scene.show(next, review());
    }

    @Override
    public void addressSelected(AddressChanges.Change change) {
      if (!reviewEvidenceAvailable() || !reviewSession.changes().contains(change)) return;
      links.showAddress(change.designAddress());
      if (pane.showingAgent()) showComparison();
      scene.lookAt(change);
    }
  }

  /// A click on drawn cells in the 3D view selects their row, and does not move the camera.
  private boolean picked(ChangeTree.Target target) {
    if (view != ReviewView.BEFORE && !reviewEvidenceAvailable()) return false;
    pane.showChangesTab();
    if (target instanceof ChangeTree.Target.OfCells row)
      pane.selectCellsQuietly(row.element(), row.cells());
    else pane.selectElementQuietly(target.element());
    selection.select(target.element());
    return true;
  }

  // ---- the status bar ----

  /// Adds the item that says a proposal is open, which a click opens the review from.
  void fillStatus(StatusBar bar) {
    if (!isOpen()) {
      bar.setAgent(null);
      return;
    }
    var item =
        Ui.small(
            pane.showingAgent()
                ? "Agent changes · "
                    + count(pane.proposalFiles.pending().size(), "file")
                    + " to decide"
                : "Proposal open",
            "accent-text");
    item.setName("proposalStatus");
    item.setIcon(Icons.get("proposal", StudioTheme.px("icon-sm"), "accent-text"));
    item.setToolTipText("Review the proposal");
    item.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
    item.addMouseListener(
        new java.awt.event.MouseAdapter() {
          @Override
          public void mouseClicked(java.awt.event.MouseEvent event) {
            links.actions().run(REVIEW);
          }
        });
    bar.setAgent(item);
  }

  // ---- recovering a saved copy ----

  /// Asks which saved copy to recover, or empty to cancel.
  @FunctionalInterface
  interface RecoveryChoice {
    Optional<Long> choose(List<CheckpointStore.Saved> saved);
  }

  /// Asks whether to make a recovery, showing what it writes and deletes.
  @FunctionalInterface
  interface RecoveryConfirmation {
    boolean confirm(CheckpointStore.Recovery recovery, long backup);
  }

  private RecoveryChoice recoveryChoice = this::askWhichCopy;
  private RecoveryConfirmation recoveryConfirmation = this::askRecovery;

  void recoveryForTest(RecoveryChoice choice, RecoveryConfirmation confirmation) {
    recoveryChoice = choice;
    recoveryConfirmation = confirmation;
  }

  /// Lists the saved copies, lets the builder choose and confirm one, then puts it back after
  /// saving today's files as a copy of their own. It changes only local files.
  private void recoverCheckpoint() {
    background(
        proposal::savedCheckpoints,
        saved -> {
          if (saved.isEmpty()) {
            status.message(
                "No saved checkpoint to recover. Studio saves one each time it puts files back.");
            return;
          }
          var chosen = recoveryChoice.choose(saved);
          if (chosen.isEmpty()) return;
          background(
              () -> proposal.pendingRecovery(chosen.get()), recovery -> confirmRecovery(recovery));
        });
  }

  private void confirmRecovery(CheckpointStore.Recovery recovery) {
    var plan = recovery.plan();
    if (plan.empty()) {
      status.message("Your files already match checkpoint " + recovery.id() + ".");
      return;
    }
    var approval = new RestoreApproval(editor, plan, proposal.checkpoint());
    var unsaved = approval.unsaved();
    if (!unsaved.isEmpty()) {
      status.message(
          "Save or undo your edits to "
              + unsaved.stream()
                  .map(Path::toString)
                  .collect(java.util.stream.Collectors.joining(", "))
              + " before recovering checkpoint "
              + recovery.id()
              + ".");
      return;
    }
    if (!recoveryConfirmation.confirm(recovery, proposal.nextNumber())) return;
    restore(
        approval,
        () -> checkpoints.recover(proposal, recovery),
        result -> {
          status.message(
              "Checkpoint "
                  + recovery.id()
                  + " recovered. Your files from before are saved as checkpoint "
                  + result.backup()
                  + ".");
        });
  }

  private Optional<Long> askWhichCopy(List<CheckpointStore.Saved> saved) {
    var rows = new javax.swing.DefaultListModel<String>();
    for (var copy : saved)
      rows.addElement(
          "Checkpoint "
              + copy.id()
              + " · "
              + org.assemblyengine.studio.ui.Dates.dayAndTime(copy.created())
              + " · "
              + count(copy.files(), "file"));
    var list = new javax.swing.JList<>(rows);
    list.setName("recoverCheckpointList");
    list.setSelectionMode(javax.swing.ListSelectionModel.SINGLE_SELECTION);
    list.setSelectedIndex(0);
    list.getAccessibleContext().setAccessibleName("Saved checkpoints");
    var chosen = new Long[1];
    var scaffold =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
            .heading("Recover a checkpoint")
            .intro(
                "Studio saves your files as a numbered checkpoint each time it puts files back."
                    + " Choose one to see what recovering it changes.")
            .closeLabel("Cancel");
    scaffold.body(new javax.swing.JScrollPane(list));
    scaffold
        .primary("Review recovery…")
        .addActionListener(e -> {
          int at = list.getSelectedIndex();
          if (at >= 0) chosen[0] = saved.get(at).id();
          scaffold.dismiss();
        });
    scaffold.showModal(SwingUtilities.getWindowAncestor(pane), "Recover checkpoint");
    return Optional.ofNullable(chosen[0]);
  }

  private boolean askRecovery(CheckpointStore.Recovery recovery, long backup) {
    var plan = recovery.plan();
    var lines = new StringBuilder();
    list(lines, "Files to put back", plan.written());
    list(lines, "Files to remove", plan.deleted());
    list(lines, "Folders to restore", plan.createFolders());
    list(lines, "Folders to remove", plan.removeFolders());
    var names = org.assemblyengine.studio.ui.Prose.mono(lines.toString().strip(), "text-primary");
    names.setName("recoverDetails");
    var accepted = new boolean[1];
    var scaffold =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.LOCAL_DESTRUCTIVE)
            .heading("Recover checkpoint " + recovery.id() + "?")
            .intro(
                "Studio saves your files as they are now as checkpoint "
                    + backup
                    + " first, so you can get them back. Nothing changes in the world.")
            .closeLabel("Cancel");
    scaffold.body(names);
    scaffold
        .primary("Recover checkpoint " + recovery.id())
        .addActionListener(e -> {
          accepted[0] = true;
          scaffold.dismiss();
        });
    scaffold.showModal(SwingUtilities.getWindowAncestor(pane), "Recover checkpoint?");
    return accepted[0];
  }

  // ---- dialogs ----

  private boolean confirmReject(Rejection rejection, List<Path> unsaved) {
    if (testConfirmation != null) return testConfirmation.reject(rejection.plan(), unsaved);
    var rejected = new boolean[1];
    var dialog = rejectDialog(rejection, unsaved, () -> rejected[0] = true);
    var plan = rejection.plan();
    dialog.showModal(
        SwingUtilities.getWindowAncestor(pane),
        rejection.view().agentReview()
            ? "Undo changes"
            : rejection.checkpointComparison()
                ? "Restore checkpoint?"
                : plan.written().size() + plan.deleted().size() == 1
                    ? "Reject file?"
                    : "Reject all files?");
    return rejected[0];
  }

  DialogScaffold rejectDialog(Restoration plan, List<Path> unsaved, Runnable reject) {
    return rejectDialog(reviewDecisions().describeRestoration(plan), unsaved, reject);
  }

  private DialogScaffold rejectDialog(Rejection rejection, List<Path> unsaved, Runnable reject) {
    var plan = rejection.plan();
    int n = plan.written().size() + plan.deleted().size();
    var file =
        n == 1 ? (plan.written().isEmpty() ? plan.deleted() : plan.written()).getFirst() : null;
    boolean agent = rejection.view().agentReview();
    var heading =
        agent
            ? file == null
                ? "Undo the agent’s changes?"
                : "Undo the agent’s changes to " + file + "?"
            : n == 1 ? "Restore the local file?" : "Restore the local files?";
    var intro = rejectIntro(rejection, n == 1);
    var scaffold =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.LOCAL_DESTRUCTIVE)
            .heading(heading)
            .intro(intro)
            .closeLabel("Cancel");
    var details = rejectDetails(plan, file);
    var names = org.assemblyengine.studio.ui.Prose.mono(details, "text-primary");
    names.setName("rejectDetails");
    var note = rejectConsequences(rejection, unsaved);
    scaffold.body(
        Ui.column(
            StudioTheme.px("space-12"),
            names,
            org.assemblyengine.studio.ui.Prose.small(note, "text-secondary")));
    scaffold
        .primary(
            agent
                ? file == null ? "Undo changes" : "Undo changes to " + file
                : rejection.checkpointComparison()
                    ? "Restore checkpoint"
                    : file == null ? "Reject all" : "Reject " + file)
        .addActionListener(e -> {
          reject.run();
          scaffold.dismiss();
        });
    return scaffold;
  }

  private static String rejectIntro(Rejection rejection, boolean singleFile) {
    var state = rejection.view();
    return state.agentReview()
        ? "Studio puts "
            + (singleFile ? "this file" : "these files")
            + " back as checkpoint "
            + state.checkpoint().orElseThrow().id()
            + " had "
            + (singleFile ? "it" : "them")
            + ". The agent’s version is saved as checkpoint "
            + state.nextNumber()
            + " first, so you can get it back."
        : "Restore "
            + (singleFile ? "this local file" : "these local files")
            + " from checkpoint "
            + state.checkpoint().orElseThrow().id()
            + "? Studio saves the proposed version as checkpoint "
            + state.nextNumber()
            + " first, so you can get it back.";
  }

  private static String rejectDetails(Restoration plan, String file) {
    var lines = new StringBuilder();
    if (file != null) lines.append(file);
    else {
      list(lines, "Files to restore", plan.written());
      list(lines, "Files to remove", plan.deleted());
    }
    list(lines, "Folders to restore", plan.createFolders());
    list(lines, "Folders to remove", plan.removeFolders());
    return lines.toString().strip();
  }

  private static String rejectConsequences(Rejection rejection, List<Path> unsaved) {
    var note = new StringBuilder();
    var others = rejection.remaining();
    if (!others.isEmpty())
      note.append(String.join(", ", others))
          .append(others.size() == 1 ? " stays" : " stay")
          .append(" open for you to decide. ");
    if (rejection.includesPriorDecisions())
      note.append(
          "This whole-checkpoint restore includes any previously accepted files listed above. ");
    note.append("Nothing changes in the world.");
    if (!unsaved.isEmpty())
      note.append("\nUnsaved edits will be lost in: ")
          .append(
              unsaved.stream()
                  .map(Path::toString)
                  .collect(java.util.stream.Collectors.joining(", ")));
    return note.toString();
  }

  private static void list(StringBuilder text, String title, List<String> files) {
    if (files.isEmpty()) return;
    text.append('\n').append(title).append(" (").append(files.size()).append("):\n");
    for (var file : files) text.append("  ").append(file).append('\n');
  }

  /// Where the builder was working when Review opened: not Review and not the agent, which are
  /// where the decision is made, but the editor, preview or Inspector it interrupted.
  private static java.awt.Component workFocus() {
    var owner = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    for (var up = owner; up != null; up = up.getParent())
      if (up instanceof ToolWindow window
          && ("Review".equals(window.getName()) || "Agent".equals(window.getName()))) return null;
    return owner;
  }

  private void noteWorkFocus() {
    var now = workFocus();
    if (now != null && reviewReturn != null) reviewReturn = reviewReturn.withFocus(now);
  }

  private void restoreFocus(java.awt.Component target) {
    if (GraphicsEnvironment.isHeadless()) return;
    SwingUtilities.invokeLater(() -> {
      if (closed) return;
      if (target != null
          && target.isShowing()
          && target.isFocusable()
          && target.requestFocusInWindow()) return;
      links.focusPane("editor");
    });
  }

  private boolean conflicted() {
    return review() != null && reviewDecisions().conflict(editor.dirtyFiles()) != null;
  }

  private void loadSavedAddresses(Review made) {
    if (reviewSession.readingSaved() || !reviewSession.changes().isEmpty()) return;
    var request = addresses.savedChanges(made, lsp.context().orElse(null));
    reviewSession.trackSaved(request);
    pane.proposalFiles.savedAddressesNote("Reading addresses in the agent’s saved files…");
    request.whenComplete((found, failure) ->
        SwingUtilities.invokeLater(() -> {
          if (closed || !isOpen() || !reviewSession.isSavedRequest(request) || !conflicted())
            return;
          pane.proposalFiles.savedAddressesNote(
              failure == null
                  ? ""
                  : "Studio couldn’t read addresses in the agent’s saved files."
                      + " Refresh review retries the read.");
          if (failure == null) showAddresses(found);
        }));
  }

  private void showAddresses(List<AddressChanges.Change> found) {
    if (!reviewSession.updateChanges(found)) return;
    pane.setAddresses(found);
    showComparison();
  }

  /// Asks the engine what the changed files hold, once it has checked them, and lists the changes
  /// by address. Before that the list is empty, and it never stops the review.
  private void loadAddresses(Review made) {
    if (proposal.reopened() || reviewSession.adopting() || !addresses.canCompare(made.checkpoint()))
      return;
    if (conflicted()) {
      loadSavedAddresses(made);
      return;
    }
    reviewSession.cancelSaved();
    if (!addresses.ready()) return;
    if (reviewingSavedFiles() && !savedAddressEvidenceCurrent()) return;
    requestAddresses(made, addresses.snapshot());
  }

  private void loadAddressesBeforeKeep(Review made) {
    if (!reviewSession.snapshotAsked().equals(addresses.snapshot())) loadAddresses(made);
  }

  private void loadAcceptedAddresses(Review made) {
    if (savedAddressEvidenceCurrent()) {
      loadAddressesBeforeKeep(made);
      return;
    }
    if (!addresses.canCompare(made.checkpoint()) || !addresses.ready()) return;
    var snapshot = addresses.snapshot();
    if (snapshot.isEmpty()) return;
    var checked = ProposedFileCheck.observe(lsp, List::of);
    if (!checked.engine().current()
        || !checked.engine().chosenInputs()
        || savedReviewText(made) != SavedText.MATCHES
        || !checked.stillCurrent(lsp)
        || !snapshot.equals(addresses.snapshot())) return;
    // The accepted files can have a newer check than the pane shows. Give that answer to history
    // without replacing the evidence published for the open pane.
    reviewSession.discardLiveAddresses();
    requestAddresses(made, snapshot);
  }

  private void requestAddresses(Review made, Optional<String> snapshot) {
    var request = reviewSession.requestAddresses(snapshot);
    addresses
        .changes(made, snapshot)
        .thenAccept(
            found -> SwingUtilities.invokeLater(() -> completeAddressReview(request, found)));
  }

  private boolean savedAddressEvidenceCurrent() {
    return savedReviewPublication != null
        && savedReviewPublication.engine().current()
        && savedReviewPublication.engine().chosenInputs()
        && reviewEvidenceAvailable();
  }

  private void completeAddressReview(
      ReviewSession.AddressRequest request, List<AddressChanges.Change> found) {
    if (closed) return;
    if (reviewSession.completeKept(request, found, history.reopened())) showAddresses(found);
    if (!reviewSession.isCurrent(request)) return;
    if (!addresses.ready()
        || !addresses.snapshot().equals(request.snapshot())
        || conflicted()
        || isOpen() && reviewingSavedFiles() && !savedAddressEvidenceCurrent()) {
      reviewSession.retire(request);
      return;
    }
    if (!isOpen()) {
      reviewSession.answerDuringDecision(found);
      return;
    }
    showAddresses(found);
  }

  // ---- helpers and test hooks ----

  private static String count(int number, String noun) {
    return number + " " + noun + (number == 1 ? "" : "s");
  }

  /// Replaces where the design's elements and their members come from, for a test with no engine.
  void addressesForTest(ReviewAddresses.Source source) {
    addresses.source(source);
  }

  /// How many answers about changes by address arrived while a decision was closing Review.
  int answersWhileClosingForTest() {
    return reviewSession.answersWhileClosing();
  }

  /// The decision Undo would undo next, or null.
  DesignHistory.Step lastAcceptanceForTest() {
    return history.last();
  }

  /// What an Undo of `step` lists by address, or null when nothing is kept for it.
  List<AddressChanges.Change> acceptedChangesForTest(DesignHistory.Step step) {
    return reviewSession.keptChanges(step);
  }

  /// Holds the proposal worker until `release` completes, so a test can put an engine answer
  /// between the steps of a decision.
  void holdWorkerForTest(CompletableFuture<Void> release) {
    work.enqueueForTest(release::join);
  }

  /// Signals a test once the worker has returned from the work already queued.
  void afterWorkerForTest(Runnable task) {
    work.enqueueForTest(task);
  }

  /// The changes by address the review lists now.
  List<AddressChanges.Change> addressChangesForTest() {
    return reviewSession.changes();
  }

  /// Whether the earlier members of this checkpoint have been kept.
  boolean addressesCapturedForTest(long checkpoint) {
    return addresses.has(checkpoint);
  }

  /// Replaces the client that asks `ae serve` for jobs, for a test with no service.
  void jobsForTest(JobClient client) {
    results.jobsForTest(client);
  }

  /// Replaces the question that names the job to preview, for a test with no window.
  void jobChoiceForTest(JobChoice next) {
    jobChoice = next;
  }

  /// Replaces where today's design cells come from, for a test with no language service.
  void cellsForTest(CellsSource source) {
    checkpoints.sourceForTest(source);
  }

  /// Replaces the question a reject asks, for a test with no window.
  void confirmationForTest(Confirmation next) {
    testConfirmation = next;
  }

  /// Replaces how a finished restore is told, for a test with no window.
  void noticeForTest(Consumer<String> next) {
    notice = next;
  }

  /// The label of the status bar's proposal item, for tests, or null when none is shown.
  static JLabel statusItem(StatusBar bar) {
    var found = new JLabel[1];
    find(bar, found);
    return found[0];
  }

  private static void find(java.awt.Component component, JLabel[] found) {
    if (component instanceof JLabel label && "proposalStatus".equals(label.getName()))
      found[0] = label;
    if (component instanceof java.awt.Container container)
      for (var child : container.getComponents()) find(child, found);
  }

  @Override
  public void close() {
    if (closed) return;
    closed = true;
    cancelStaleSolve();
    solves.cancelDeferred();
    solves.clear();
    clearSolvePreview();
    reviewSession.cancelSaved();
    addresses.close();
    checkpoints.closeCells();
    previews.discardAll();
    history.close();
    agent.close();
    unsubscribeAvailability.run();
    results.unsubscribeProgress();
    refreshTimer.stop();
    scene.close();
    work.close();
  }
}
