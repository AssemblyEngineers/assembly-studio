package org.assemblyengine.studio.workspace.review;

import java.awt.Component;
import java.awt.Cursor;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.HierarchyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.actions.ActionContext.CommandTargets;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.checkpoint.FileChange;
import org.assemblyengine.studio.checkpoint.LeftAlone;
import org.assemblyengine.studio.checkpoint.RestoreConflict;
import org.assemblyengine.studio.checkpoint.SavedKits;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics.Interaction;
import org.assemblyengine.studio.diagnostics.TraceOnly;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.documents.ReviewDraft;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.lsp.FindingPlace;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.proposal.AgentHandoff;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.Proposal.FileDecision;
import org.assemblyengine.studio.proposal.Proposal.RedoKeep;
import org.assemblyengine.studio.proposal.ProposalView;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.proposal.SolverOffer;
import org.assemblyengine.studio.review.ChangeTree;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shapes.AddressChanges;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.dock.ToolWindow;
import org.assemblyengine.studio.workspace.editor.DesignHistory;
import org.assemblyengine.studio.workspace.editor.EditorComparison;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.RestoreApproval;
import org.assemblyengine.studio.workspace.editor.RestoredTabs;
import org.assemblyengine.studio.workspace.editor.TabRevisions;
import org.assemblyengine.studio.workspace.review.DecisionSubject.Outcome;
import org.assemblyengine.studio.workspace.review.ProposalWork.EditorApproval;
import org.assemblyengine.studio.workspace.review.ProposalWork.EditorCommit;
import org.assemblyengine.studio.workspace.review.ProposalWork.PreparedKeep;
import org.assemblyengine.studio.workspace.review.ReviewDecisions.Admission;
import org.assemblyengine.studio.workspace.review.ReviewDecisions.Block;
import org.assemblyengine.studio.workspace.review.ReviewDecisions.Command;
import org.assemblyengine.studio.workspace.review.ReviewDecisions.Decision;
import org.assemblyengine.studio.workspace.review.ReviewDecisions.KeepAdmission;
import org.assemblyengine.studio.workspace.review.ReviewDecisions.KeepDecision;
import org.assemblyengine.studio.workspace.review.ReviewDecisions.ReinstateKeep;
import org.assemblyengine.studio.workspace.review.ReviewDecisions.Rejection;
import org.assemblyengine.studio.workspace.review.ReviewDecisions.Target;
import org.assemblyengine.studio.workspace.review.ReviewDecisions.UndoKeep;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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
public final class ProposalController
    implements AutoCloseable, ReviewIntake, AgentReview, StaleSolves {
  private static final Logger LOG = LoggerFactory.getLogger(ProposalController.class);
  public static final String SAVE_CHECKPOINT = "checkpoint.save";
  public static final String REVIEW = "proposal.review";
  static final String REFRESH = "proposal.refresh";
  static final String REVIEW_FILES = "proposal.review-files";
  static final String OPEN_KIT = "proposal.open-kit";
  static final String RESUME_COMPARISON = "Resume comparison";
  public static final String ACCEPT = "proposal.accept";

  /// The comparison has its own action IDs so commands for a selected change stay distinct from
  /// commands for the whole proposal.
  static final String ACCEPT_CHANGE = "review.accept-change";

  static final String REJECT_CHANGE = "review.reject-change";
  public static final String UNDO_KEEP = "review.undo-keep";
  public static final String REDO_KEEP = "review.redo-keep";
  public static final String CLOSE_UNCHANGED = "review.close-unchanged";
  public static final String SAVE_COPIES = "review.save-copies";
  static final String REVEAL_CHANGE = "review.reveal-change";
  static final String RETURN_TO_CHAT = EditorComparison.RETURN_TO_CHAT;

  static final String RECOVER = "checkpoint.recover";
  static final String CANCEL_ACCEPT = "proposal.cancel-accept";
  static final String SEND_BACK = "proposal.send-back";
  static final String REJECT = "proposal.reject";
  static final String UNDO_ACCEPT = "proposal.undo-accept";
  static final String PREVIEW_JOB = "job.preview-result";
  public static final String TOGGLE_PREVIEW = "proposal.togglePreview";

  /// The checkpoint reserved before a prompt, and whether this turn opened the proposal.
  ///
  /// @param leftAlone the files Studio cannot restore, which the agent is told to leave
  public record AgentTurn(long checkpoint, boolean created, List<LeftAlone> leftAlone) {
    public AgentTurn(long checkpoint, boolean created) {
      this(checkpoint, created, List.of());
    }
  }

  /// What the controller asks of its window.
  public interface Links extends SolvePresentation.Surface, ReviewReturn.Panes {
    /// Waits for file operations, including reads, to publish their results to the editor.
    void afterFilePublication(Runnable ready);

    /// Opens the place of a finding in the editor.
    void openFinding(Finding finding);

    void openRelated(Diagnostic diagnostic, FindingPlace place);

    /// The action the run widget runs to solve the selected element, or null when it has none.
    @Nullable String solveAction();

    /// Why the run widget cannot solve the current selection.
    String solveUnavailableReason();

    /// Outlines and frames the cells a run stopped at, until the returned handle closes.
    Registration outlineRunStop(Span span);

    /// Equal for as long as the site's files and the world in use are unchanged.
    Object siteState();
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

  static final String SOLVE_OUT_OF_DATE = "solve.out-of-date";
  static final String SET_CHANGED = "The design changed after these solves. Solve again.";
  static final String DESIGN_CHANGED = "The design changed after this solve. Solve again.";
  static final String SOLVE_UNAVAILABLE = "This solve is no longer available. Solve again.";

  static String unavailable(SolveReviews.Single review) {
    return review.survey()
        ? "This survey is no longer available. Run the survey again."
        : SOLVE_UNAVAILABLE;
  }

  static String designChanged(SolveReviews.Single review) {
    return review.survey()
        ? "The design changed after this survey. Run the survey again."
        : DESIGN_CHANGED;
  }

  private final SolveReviews solves = new SolveReviews();
  private final SolveResults results;
  private final JobResultOpening jobs;
  private final StaleSolveRun staleRun;
  private final SolveAcceptPress acceptPress;

  /// Answers `ae solve --stale` in place of the engine.
  void staleSolveForTest(Function<@Nullable Invocation, StaleSolveEvents.Outcome> runner) {
    results.staleSolveForTest(runner);
  }

  /// Binds a set's elements in place of the language service.
  void setBindingsForTest(Function<String, JobClient.Binding> bindings) {
    results.setBindingsForTest(bindings);
  }

  /// Whether the running solve of everything out of date was told to stop.
  boolean staleSolveCancelledForTest() {
    return staleRun.cancelledForTest();
  }

  static final String NO_PROPOSAL = ReviewDecisions.NO_PROPOSAL;
  static final String SAVE_FIRST =
      "Save the open files first. A checkpoint copies the files on disk.";
  private static final int REFRESH_DELAY_MILLIS = 300;
  private final DemoSite site;
  private final @Nullable StudioPreferences preferences;
  private final LanguageServer lsp;
  private final EditorPanel editor;
  private final StatusBar status;
  private final ElementSelection selection;
  private final ReviewScene scene;
  private final ReviewSite reviewSite;
  private final Links links;
  private final ReviewPane pane;
  private final SolvePresentation solveView;
  private final Runnable unsubscribeAvailability;
  private final ReviewSteps steps;
  private final Timer refreshTimer;
  private BiPredicate<Rejection, List<Path>> undoConfirmation;
  private final JobPreviews previews;
  // How many notices of design changes were heard. Their times can go back, to that of an earlier
  // write, so the times can't say whether one was heard in between.
  private long designChanges;
  private int solveStarts;

  private final OpenReview open;
  private final ProposalHistory history;
  private final LinkedHashSet<String> checkpointStores = new LinkedHashSet<>();
  private @Nullable String failure;
  private boolean loaded;
  private final AgentReviewTurn agent = new AgentReviewTurn();
  private Supplier<AgentHandoff> handoff = () -> AgentHandoff.NONE;
  private Consumer<String> agentReviewNotice = notice -> {};
  // Where the Agent pane hears what became of the agent's changes.
  private Consumer<String> agentOutcome = says -> {};
  private final ReviewSession reviewSession = new ReviewSession();
  private final ReviewAddresses addresses;
  private final CheckpointReview checkpoints;
  private final ReviewNavigation reviewNavigation;
  private final ReviewReturn reviewReturn;
  private final ReviewComparison comparison;
  private final DisplayedReview displayed;
  private final CheckpointRestore restores;
  private final CheckpointDialogs dialogs;
  private @Nullable PendingRestore pendingRestore;
  private boolean ready;
  private @Nullable Runnable whenOpened;

  public ProposalController(
      DemoSite site,
      @Nullable StudioPreferences preferences,
      LanguageServer lsp,
      EditorPanel editor,
      StatusBar status,
      ElementSelection selection,
      ReviewScene scene,
      ReviewSite reviewSite,
      Links links) {
    this.site = site;
    results = new SolveResults(new SiteScope(site), lsp, reviewSite::solveEngine);
    previews = results.previews();
    this.preferences = preferences;
    this.lsp = lsp;
    this.editor = editor;
    this.status = status;
    this.selection = selection;
    this.scene = scene;
    this.reviewSite = reviewSite;
    this.links = links;
    this.open = new OpenReview(solves, links::changed);
    this.reviewNavigation = new ReviewNavigation(editor, selection, links::selectedTaskPane);
    this.checkpoints =
        new CheckpointReview(
            site,
            lsp,
            context -> site.isDemo() ? null : reviewSite.openEngine(context),
            () -> SwingUtilities.invokeLater(this::refreshSoon));
    this.addresses =
        new ReviewAddresses(
            ReviewAddresses.Source.of(lsp),
            !site.isDemo() && preferences != null,
            reviewSite::openEngine);
    this.history = new ProposalHistory(editor, lsp, reviewSession, addresses, new HistoryView());
    this.pane = new ReviewPane(links.actions(), new PaneHost(), site.world().isPresent());
    this.steps =
        new ReviewSteps(
            status,
            pane,
            editor::reserveSiteWrite,
            editor::queueReviewWrite,
            open::closed,
            this::reviewStepStarted,
            this::reviewStepSettled,
            () -> this.site.root());
    this.solveView = new SolvePresentation(solves, pane, status, links);
    this.comparison =
        new ReviewComparison(
            pane,
            editor,
            scene,
            reviewNavigation,
            reviewSession,
            links,
            open::closed,
            () -> openedProposal().reopened(),
            () -> reviewCommandReason(RETURN_TO_CHAT),
            this::updateSourceCellNotice);
    this.displayed = displayedReview();
    this.reviewReturn =
        new ReviewReturn(
            reviewNavigation,
            editor,
            selection,
            lsp,
            site::designFiles,
            this::reviewOwns,
            this::agentReturnAvailable,
            links,
            comparison);
    this.jobs = jobResults();
    this.staleRun = staleSolveRun();
    this.acceptPress = acceptPress();
    dialogs = new CheckpointDialogs(pane);
    undoConfirmation = dialogs::confirmUndo;
    this.restores = restores(dialogs);
    connectComparison();
    followActions();
    this.unsubscribeAvailability = links.actions().onAvailabilityChanged(open::refreshActions);
    this.refreshTimer = new Timer(REFRESH_DELAY_MILLIS, event -> refresh());
    refreshTimer.setRepeats(false);
    scene.onPick(this::picked);
    if (!site.isDemo() && preferences != null) results.connect();
    followPaneVisibility();
  }

  private StaleSolveRun staleSolveRun() {
    return new StaleSolveRun(
        results,
        solves,
        editor,
        status,
        steps,
        pane,
        scene,
        solveView,
        open,
        reviewReturn,
        new RunStopOutline(links::outlineRunStop, this::stopState));
  }

  /// What a run's stop was found in. Any part changing means it may no longer hold.
  private Object stopState() {
    return Arrays.asList(
        status.standingProblem(),
        editor.designEditGeneration(),
        designChanges,
        solveStarts,
        links.siteState());
  }

  /// Built once the decision's return exists, which an acceptance holds and ends.
  private SolveAcceptPress acceptPress() {
    return new SolveAcceptPress(
        solves,
        results,
        editor,
        solveView,
        history,
        open,
        reviewReturn,
        steps,
        status,
        pane,
        previews);
  }

  /// Built once the comparison exists, which it shows the review in.
  private DisplayedReview displayedReview() {
    return new DisplayedReview(
        pane,
        comparison,
        scene,
        open,
        reviewSession,
        steps,
        history,
        editor::dirtyFiles,
        site,
        lsp,
        addresses,
        solves,
        reviewSite::liveFindings);
  }

  /// The comparison was built before the review it shows, so it reaches the review on screen
  /// through here.
  private void updateSourceCellNotice(boolean reviewVisible) {
    displayed.updateSourceCellNotice(reviewVisible);
  }

  /// Built once Review can be brought forward and the solve view exists. Whether a result may open
  /// and how it is shown stay the controller's.
  private JobResultOpening jobResults() {
    return new JobResultOpening(
        results,
        solves,
        lsp,
        status,
        steps,
        pane,
        solveView,
        open,
        reviewReturn,
        () -> unavailableReason(PREVIEW_JOB),
        this::showJobReview);
  }

  /// Built once the decision's return and the job results exist, which a restore ends and offers.
  private CheckpointRestore restores(CheckpointDialogs dialogs) {
    return new CheckpointRestore(
        editor,
        checkpoints,
        open,
        reviewReturn,
        steps,
        status,
        dialogs,
        reviewSite::published,
        jobs::scheduleWaiting,
        this::restoreStopped,
        this::restoreBlocked);
  }

  /// A restore interrupted in this window needs the same confirmation as a stopped open. Keep the
  /// write barrier in place while the editor publishes the steps that already finished.
  private void restoreStopped(RestoreConflict conflict) {
    var pending = Objects.requireNonNull(pendingRestore);
    pending.pause(CheckpointReview.stopped(conflict));
    if (review() != null) closeReview();
    open.changed();
  }

  /// The editor's comparison commands and the pane's file list both act on the comparison.
  private void connectComparison() {
    editor.comparisonActions(links.actions(), comparison::openSource, comparison::pause);
    pane.proposalFiles.selected =
        () -> {
          pane.updateAbout();
          comparison.show();
        };
  }

  /// What Review's commands show, in the order they have always been brought up to date, and what
  /// reads the review again when it may be out of date.
  private void followActions() {
    open.onEnd(this::closeReview);
    open.onStale(this::refreshSoon);
    open.onActionsChanged(pane::refreshActions);
    open.onActionsChanged(comparison::refreshActions);
    open.onActionsChanged(this::updateAgentReviewNotice);
    open.onActionsChanged(this::refreshUndo);
  }

  /// A pane that becomes visible shows what the site is now, not what it was when last looked at.
  private void followPaneVisibility() {
    pane.addHierarchyListener(event -> {
      if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0) {
        comparison.show();
        if (pane.isShowing() && isOpen()) refreshSoon();
      }
    });
    pane.addComponentListener(
        new ComponentAdapter() {
          @Override
          public void componentShown(ComponentEvent e) {
            comparison.show();
          }

          @Override
          public void componentHidden(ComponentEvent e) {
            comparison.show();
          }
        });
  }

  /// The pane the window docks.
  public ReviewPane pane() {
    return pane;
  }

  public void jobStarted(String id, String component, JobClient.Binding binding) {
    jobStarted(id, component, binding, System.nanoTime());
  }

  /// @param requestedAt the [System#nanoTime] before the engine was asked for the solve
  public void jobStarted(String id, String component, JobClient.Binding binding, long requestedAt) {
    solveStarted();
    previews.started(id, component, lsp.connectionGeneration(), binding, requestedAt);
  }

  /// Records a survey's job, so that its result can be reviewed.
  public void surveyStarted(String id, String component, String survey) {
    solveStarted();
    previews.surveyStarted(id, component, lsp.connectionGeneration(), survey);
  }

  public void solveStarted() {
    solveStarts++;
    solveView.clearAccepted();
  }

  public void designFileChanged(long observedAt) {
    if (open.closed()) return;
    designChanges++;
    solveView.designFileChanged(observedAt);
    // Kept whatever is under review: a set whose solves are still running has yet to open.
    solves.heardDesignChange(observedAt);
    if (!steps.changingFiles() && solves.designFileChanged(observedAt)) staleRun.noteChanged();
    noteDesignChangedAfterSolve();
  }

  @Override
  public JobPreviews previews() {
    return previews;
  }

  @Override
  public Registration registerCheckpointStore(String directory) {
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
    if (proposal() != null) proposal().setCheckpointStores(List.copyOf(checkpointStores));
  }

  /// Opens the proposal of the site, off the event thread, and finishes a restore that a crash cut
  /// short. Until it has, the commands say they are waiting.
  public void begin(Runnable whenOpened) {
    if (open.closed()) return;
    pane.refreshActions();
    if (site.isDemo() || preferences == null) {
      whenOpened.run();
      return;
    }
    var root = preferences.checkpointsDirectory();
    this.whenOpened = whenOpened;
    pendingRestore =
        new PendingRestore(
            steps,
            checkpoints,
            dialogs,
            status,
            () -> editor.isBusy() || editor.dirty(),
            this::opened,
            root);
    steps.siteStep(
        () -> checkpoints.open(root),
        pane::refreshActions,
        (opened, problem) -> {
          if (open.closed()) return;
          if (problem == null) opened(opened);
          else
            opened(
                new CheckpointReview.Opened(
                    null,
                    "Checkpoints are unavailable: " + problem.getMessage(),
                    DemoSite.Listing.none(),
                    null));
        });
  }

  private void opened(CheckpointReview.Opened opened) {
    var pending = Objects.requireNonNull(pendingRestore);
    boolean resumed = pending.pending();
    var result = opened.proposal();
    open.opened(result);
    loaded = true;
    if (pending.pause(opened)) {
      showIdleReview();
      open.changed();
      return;
    }
    if (isOpen()) checkpoints.openCells();
    updateCheckpointStores();
    failure = opened.reason();
    if (result != null && result.reopened()) history.adoptReopened(result);
    if (result != null && result.closedStaleReview())
      status.message(
          "This site’s files changed outside Studio; earlier reviews for it were closed.");
    if (result != null) {
      restores.reportStartup(result, opened.files());
      if (resumed && result.recovered().isEmpty() && result.interruptedRestore().isEmpty())
        restores.refreshAfterRestore(opened.files());
    }
    if (isOpen() && pane.isShowing()) refreshSoon();
    else showIdleReview();
    // When another opener finished the journal, the tab refresh is a read. Its publication
    // must precede both lifting the write barrier and starting the extension session.
    links.afterFilePublication(this::finishedOpening);
  }

  private void finishedOpening() {
    if (open.closed()) return;
    Objects.requireNonNull(pendingRestore).close();
    ready = true;
    open.changed();
    var ready = whenOpened;
    whenOpened = null;
    if (ready != null && !open.closed()) ready.run();
  }

  /// Whether a proposal is open.
  public boolean isOpen() {
    return open.isOpen();
  }

  /// What a button that opens Review calls the decision waiting there, or null when none waits. A
  /// set of solves that has to run again waits for that run, not for a decision.
  public @Nullable String decisionLabel() {
    if (!isOpen()) return null;
    if (solves.batch() != null) return solves.needsRerun() ? null : "Review the solves";
    if (solves.single() != null) return "Review the job result";
    var proposal = openedProposal();
    if (proposal.agentReview()) return "Review the agent’s changes";
    if (proposal.namedSource().isPresent()) return "Review the proposed changes";
    return proposal.reopened() ? "Review the changes" : "Review changes since your checkpoint";
  }

  /// The site remains readable while the lock is busy or a restore needs a decision.
  public @Nullable String restoreReason() {
    var reason = pendingRestore == null ? null : pendingRestore.reason();
    if (reason != null || site.world().isEmpty()) return reason;
    if (preferences == null) return "Studio has no folder for checkpoints here.";
    if (failure != null) return failure;
    return ready ? null : "Studio is still checking this world for unfinished changes.";
  }

  /// Whether a step is running or a solve acceptance is waiting for a file operation.
  boolean busy() {
    return steps.busy() || solveAcceptanceDeferred();
  }

  /// A checkpoint can be in flight before the editor starts writing or after it has reloaded.
  public boolean changingFiles() {
    return steps.changingFiles();
  }

  public boolean solveAcceptanceDeferred() {
    return solves.deferred();
  }

  /// The proposal, or null while it is being opened or when the site has none.
  @Nullable Proposal proposal() {
    return open.proposal();
  }

  /// The proposal, for a command or step that runs only once it has opened. Commands are refused
  /// until then, and a site's proposal stays once set.
  private Proposal openedProposal() {
    return Objects.requireNonNull(proposal());
  }

  /// The review last shown, or null.
  @Nullable Review review() {
    return reviewSession.review();
  }

  // ---- commands ----

  public @Nullable String previewUnavailable() {
    if (!solveView.canSwitchPreview())
      return "Open a job result with a before and proposed preview first.";
    return busy() ? "Wait for the current proposal step to finish." : null;
  }

  public void togglePreview() {
    if (previewUnavailable() == null) reviewNavigation.reveal(solveView::togglePreview);
  }

  /// Why the command with this id cannot run now, or null when it can.
  @Override
  public @Nullable String unavailableReason(String id) {
    if (id.startsWith("review.")) return reviewCommandReason(id);
    if (id.equals(RECOVER)) {
      if (pendingRecovery()) return steps.waitReason();
      var general = generalReason(id);
      if (general != null) return general;
      return isOpen() ? "Decide the open review before recovering a checkpoint." : null;
    }
    // Cancel of a waiting accept answers only to the wait, whatever else is open.
    if (id.equals(CANCEL_ACCEPT) && !site.isDemo() && setupReason() == null)
      return solveAcceptanceDeferred() ? null : "No solve is waiting to be accepted.";
    var general = generalReason(id);
    if (general != null) return general;
    if (id.equals(OPEN_KIT))
      return proposedKits().isEmpty() ? "No review on screen proposes a kit." : null;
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

  /// The kit files the review on screen would add. Only a survey's result has data files.
  private List<SolverOffer.Artifact> proposedKits() {
    var review = solves.single();
    if (review == null) return List.of();
    return review.offer().data().stream()
        .filter(file -> file.to().toString().endsWith(".aekit"))
        .toList();
  }

  /// Opens the proposed kit that accepting would write at `destination`, or all of them when null.
  private void openProposedKits(@Nullable Path destination) {
    var review = solves.single();
    var chosen =
        proposedKits().stream()
            .filter(file -> destination == null || file.to().equals(destination))
            .toList();
    steps.background(
        () -> {
          var acceptance = results.acceptance();
          var texts = new ArrayList<String>();
          for (var file : chosen) texts.add(acceptance.proposedText(file));
          return texts;
        },
        texts -> {
          if (solves.single() != review) return;
          for (int i = 0; i < chosen.size(); i++)
            solveView.showKit(chosen.get(i).from(), chosen.get(i).to(), texts.get(i));
        },
        failure ->
            status.message("Studio couldn’t open the proposed kit. " + failure.getMessage()));
  }

  /// The pane shows a notice only when an unsaved change is what blocks acceptance.
  record SetBlock(Kind kind, String text) {
    enum Kind {
      WAIT,
      OUT_OF_DATE,
      UNSAVED_FILE
    }
  }

  /// Why Accept cannot take the open review set now, or null when it can or no set is open.
  @Nullable SetBlock acceptBlock() {
    if (solves.batch() == null) return null;
    var general = generalReason(ACCEPT);
    return general != null ? new SetBlock(SetBlock.Kind.WAIT, general) : setAcceptBlock();
  }

  /// The reasons that hold for every proposal command before any review is consulted. Why a
  /// change-level command cannot run. The native host verifies an agent's work a file at a time, so
  /// the smallest unit it can decide alone is the file that holds the selected change; a solve or a
  /// checkpoint comparison is decided whole.
  private @Nullable String reviewCommandReason(String id) {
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
      case UNDO_KEEP, REDO_KEEP -> keepChangeReason(id.equals(REDO_KEEP));
      case CLOSE_UNCHANGED -> closeUnchangedReason();
      case SAVE_COPIES -> saveCopiesReason();
      case REVEAL_CHANGE ->
          !displayed.evidenceAvailable()
                  || (pane.addresses().selected() == null && pane.changeTree().selected().isEmpty())
              ? "Select a change to show it in the preview."
              : null;
      case RETURN_TO_CHAT ->
          isOpen() && openedProposal().agentProposal()
              ? null
              : "Only changes from the agent have a conversation to return to.";
      default -> "This action is unavailable in this workspace.";
    };
  }

  private void runReviewCommand(String id) {
    switch (id) {
      case ACCEPT_CHANGE -> run("proposal.accept-file");
      case REJECT_CHANGE -> run("proposal.reject-file");
      case UNDO_KEEP, REDO_KEEP -> changeKeep(id.equals(REDO_KEEP));
      case CLOSE_UNCHANGED -> closeUnchangedReview();
      case SAVE_COPIES -> saveCopiesAndClose();
      case REVEAL_CHANGE -> {
        if (pane.showingAgent() && comparison.paused()) reviewReturn.showReview(false);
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
        comparison.show();
      }
      default -> {}
    }
  }

  private @Nullable String generalReason(String id) {
    if (site.isDemo())
      return id.equals(PREVIEW_JOB)
          ? "A job’s result is applied to the site’s files, which requires a local site. The demo"
              + " changes no files."
          : "Proposals require a local site. The demo changes no files.";
    var setup = setupReason();
    if (setup != null) return setup;
    if (agent.reserved() && !id.equals(REVIEW) && !id.equals(REFRESH))
      return "Wait for the agent to finish. Studio is keeping the files from before its changes.";
    return steps.waitReason();
  }

  /// Whether the controller can take any proposal command at all, apart from the demo.
  private @Nullable String setupReason() {
    if (restoreReason() != null) return restoreReason();
    if (preferences == null) return "Studio has no folder for checkpoints here.";
    if (failure != null) return failure;
    if (!loaded) return "Studio is still checking for an open proposal.";
    if (open.closed()) return "The workspace is closed.";
    return null;
  }

  private @Nullable String proposalReason(String id) {
    var single = solves.single();
    if (single != null)
      return switch (id) {
        case REJECT, REVIEW -> null;
        case PREVIEW_JOB ->
            single.offer().job().equals(results.lastJob())
                ? null
                : "Accept or discard the open job result first.";
        case ACCEPT -> acceptPress.reason(single);
        default -> "Accept or discard the open job result first.";
      };
    boolean open = openedProposal().isOpen();
    return switch (id) {
      case PREVIEW_JOB -> open ? "Decide the changes in Review first." : editorReason(false);
      case SAVE_CHECKPOINT ->
          open
              ? "A proposal is already open. Accept it, send it back or reject it first."
              : editorReason(true);
      case REVIEW -> open || openedProposal().manualCheckpoint() ? null : NO_PROPOSAL;
      case REFRESH, REVIEW_FILES -> open ? null : NO_PROPOSAL;
      case "proposal.open-conflicting-file" ->
          displayed.decisions().conflict(editor.dirtyFiles()) == null
              ? "No file has both your edits and the agent’s changes."
              : editorReason(false);
      case "proposal.accept-file", "proposal.reject-file", ACCEPT, REJECT ->
          decisionReason(decisionCommand(id));
      case SEND_BACK ->
          !open
              ? NO_PROPOSAL
              : openedProposal().reopened()
                  ? "These changes are not in your files now. Keep them or undo them first."
                  : !openedProposal().agentProposal()
                      ? "Only changes from the agent can be sent back."
                      : null;
      case UNDO_ACCEPT ->
          open
              ? "A proposal is open, so there is no accept to undo."
              : history.last() != null
                  ? editor.historyReason(history.last(), false)
                  : openedProposal().canUndoAccept() ? null : "There is no accept to undo.";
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

  private @Nullable String decisionReason(Command command) {
    return switch (displayed
        .decisions()
        .admit(command, pane.proposalFiles.selectedPath(), editor.dirtyFiles())) {
      case Block block -> block.reason();
      case Decision decision -> decisionEditorReason(decision);
    };
  }

  private @Nullable String closeUnchangedReason() {
    if (solves.open() || !pane.showingAgent()) return "Open the agent’s changes in Review.";
    var block = displayed.decisions().closeUnchangedBlock();
    return block == null ? agentFinishReason() : block.reason();
  }

  private @Nullable String saveCopiesReason() {
    var shown = review();
    if (solves.open() || shown == null || shown.compared().unrestored().isEmpty())
      return "No kit is holding this review open.";
    if (agentOwnsDisk()) return "Wait for Studio to finish opening the agent’s changes.";
    // It takes a checkpoint, as keeping a whole one does, so it needs the files saved.
    return saveCopiesAdmission() instanceof Block block ? block.reason() : editorReason(true);
  }

  private @Nullable String agentFinishReason() {
    if (agentOwnsDisk()) return "Wait for Studio to finish opening the agent’s changes.";
    if (displayed.needsRefresh()) return "Refresh Review before finishing this review.";
    return editorReason(false);
  }

  private @Nullable String keepChangeReason(boolean redo) {
    if (solves.open() || !pane.showingAgent() || !comparison.reviewSelected())
      return "Open the agent’s changed files in Review.";
    if (agentOwnsDisk()) return "Wait for Studio to finish opening the agent’s changes.";
    return switch (keepChange(redo)) {
      case Block block -> block.reason();
      case KeepDecision ignored -> editorReason(false);
    };
  }

  private KeepAdmission keepChange(boolean redo) {
    return displayed
        .decisions()
        .admitKeep(
            redo, pane.proposalFiles.selectedRow(), displayed.redoKeep(), editor.dirtyFiles());
  }

  public String keepActionName(String id, String name) {
    if (unavailableReason(id) != null) return name;
    return name + " for " + pane.proposalFiles.selectedPath();
  }

  public String actionCaption(String id) {
    if (id.equals(RECOVER) && pendingRestore != null && pendingRestore.pending())
      return pendingRestore.caption();
    if (!id.equals(REVIEW_FILES)) return pane.actionCaption(id);
    // Hiding Review unmounts the comparison but leaves its paused source available to resume.
    return !open.closed() && isOpen() && comparison.resumable() ? RESUME_COMPARISON : "";
  }

  public CommandTargets captureReviewFileTarget() {
    return displayed.captureTargets();
  }

  private @Nullable String decisionEditorReason(Decision decision) {
    if (decision.target() == Target.KEPT_FILES) return agentFinishReason();
    if (!decision.command().keeps() || decision.target() != Target.HELD_REVIEW)
      return editorReason(decision.command().keeps() && decision.target() == Target.CHECKPOINT);
    return history.reopened() == null
        ? "This review can’t be kept again."
        : editor.historyReason(history.reopened(), true);
  }

  private @Nullable String editorReason(boolean needsSaved) {
    if (editor.opening()) return "Opening design files.";
    if (editor.isBusy()) return "Updating design files.";
    return needsSaved && editor.dirty() ? SAVE_FIRST : null;
  }

  /// Why a new prompt cannot reserve a checkpoint now. Called on the event thread after saving.
  @Nullable String agentTurnUnavailableReason() {
    if (restoreReason() != null) return restoreReason();
    if (open.closed()) return "The workspace is closed.";
    if (site.isDemo()) return "Agent turns require a local site.";
    if (preferences == null) return "Studio has no folder for checkpoints here.";
    if (failure != null) return failure;
    if (!loaded || proposal() == null) return "Studio is still checking for an open proposal.";
    if (solves.single() != null) return "Accept or discard the open job result first.";
    if (solves.batch() != null) return "Accept or reject the open solves first.";
    if (agent.reserved()) return "Wait for the current agent turn to finish.";
    if (steps.busy()) return ReviewSteps.WAIT;
    if (isOpen() && !proposal().agentProposal()) return "Decide the changes in Review first.";
    return editorReason(true);
  }

  /// Whether an agent turn may be writing the site's files, from the checkpoint it reserves until
  /// its files are published to Review, which then reports any conflict with open edits.
  public boolean agentOwnsDisk() {
    return agent.reserved() || reviewSession.adopting() && isOpen();
  }

  @Override
  public boolean agentTaskSelected() {
    return "agent".equals(links.selectedTaskPane());
  }

  /// Reserves the proposal checkpoint before the agent may write. All disk work finishes before the
  /// returned future resolves, on the event thread.
  @Override
  public CompletableFuture<AgentTurn> prepareAgentTurn() {
    var why = agentTurnUnavailableReason();
    if (why != null) return CompletableFuture.failedFuture(new IllegalStateException(why));
    agent.reserve();
    displayed.retireChoices();
    var boundaries = editor.historyBoundaries();
    var prepared = agent.<AgentTurn>begin();
    steps.siteWrite(
        () -> checkpoints.prepareTurn(openedProposal()),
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

  @Override
  public CompletableFuture<String> finishAgentTurn(AgentTurn turn, BooleanSupplier openComparison) {
    if (open.closed())
      return CompletableFuture.failedFuture(new IllegalStateException("The workspace is closed."));
    if (!agent.canFinish(turn))
      return CompletableFuture.failedFuture(
          new IllegalStateException("This agent turn does not own the proposal checkpoint."));
    var result = agent.<CheckpointReview.FinishedTurn>begin();
    steps.siteStep(
        () -> checkpoints.finishTurn(openedProposal(), turn),
        this::agentStepStarted,
        agentResult(result, finished -> publishFinishedTurn(turn, finished, openComparison), true));
    return result.thenApply(CheckpointReview.FinishedTurn::message);
  }

  private void publishFinishedTurn(
      AgentTurn turn, CheckpointReview.FinishedTurn finished, BooleanSupplier openComparison) {
    if (finished.review() != null) {
      boolean openNow = openComparison.getAsBoolean();
      if (openNow) reviewReturn.remember();
      var adopting = finished.review();
      reviewSession.beginAdoption(adopting);
      editor.adoptProposed(
          finished.liveChanges(),
          () -> {
            if (!reviewSession.finishAdoption(adopting) || open.closed() || !isOpen()) return;
            reviewSite.published(finished.files());
            refreshSoon();
            if (review() != null) displayed.requests().load(review());
          });
      show(finished.review(), finished.compile(), openedProposal().view());
      if (openNow) reviewReturn.showReview(false);
      comparison.show();
    } else if (turn.created()) closeReview();
    status.message(finished.message());
  }

  /// Where the Agent pane is told what became of the agent's changes: kept or undone, in the words
  /// the status bar uses. The status bar's word goes with its next message, and after a Keep the
  /// pane where the builder asked for the changes said nothing.
  @Override
  public void agentOutcomes(Consumer<String> outcome) {
    agentOutcome = Objects.requireNonNull(outcome);
  }

  @Override
  public void agentReviewNotice(Consumer<String> notice) {
    agentReviewNotice = Objects.requireNonNull(notice);
    updateAgentReviewNotice();
  }

  private void updateAgentReviewNotice() {
    if (review() == null && !agent.reserved() && isOpen() && openedProposal().agentReview()) {
      agentReviewNotice.accept("Agent edits are ready to review.");
      return;
    }
    int pending =
        review() == null || proposal() == null || !proposal().agentReview()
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

  /// Reload can fail after the copy is saved. Publish both outcomes together so the recovery action
  /// remains attached to the backup.
  private void restored(boolean agent, String outcome, long backup, RestoredTabs tabs) {
    var text = tabs.addedTo(outcome);
    status.message(
        text, RECOVER, "Recover checkpoint " + backup + "…", () -> recoverCheckpoint(backup));
    if (agent) agentOutcome.accept(text);
  }

  /// A recovery is never the agent's.
  private void recoveryRestored(String outcome, long backup, RestoredTabs tabs) {
    restored(false, outcome, backup, tabs);
  }

  /// Recovers the saved copy numbered `id`, after the same review as one chosen from the list.
  void recoverCheckpoint(long id) {
    var why = unavailableReason(RECOVER);
    if (why != null) {
      status.message(why);
      return;
    }
    steps.background(
        () -> openedProposal().pendingRecovery(id),
        recovery -> restores.confirmRecovery(recovery, this::recoveryRestored));
  }

  void recoveryForTest(
      CheckpointRestore.RecoveryChoice choice,
      CheckpointRestore.RecoveryConfirmation confirmation) {
    restores.recoveryForTest(choice, confirmation);
  }

  /// Why no restore can start now: the one question of a restore only Review's commands answer.
  private @Nullable String restoreBlocked() {
    if (agentOwnsDisk())
      return "Wait for the agent to finish, then review the changes before restoring.";
    return busy() || solves.open() ? CheckpointRestore.CHANGED : null;
  }

  /// Keeps agent delivery on the event thread, after the send-back disk step releases busy.
  void handoff(AgentHandoff next) {
    Objects.requireNonNull(next);
    handoff = () -> next;
  }

  @Override
  public void handoffForReview(Supplier<AgentHandoff> next) {
    handoff = Objects.requireNonNull(next);
  }

  private void agentStepStarted() {
    refreshTimer.stop();
    present(pane::refreshActions);
    present(open::changed);
  }

  private <T> BiConsumer<T, @Nullable Throwable> agentResult(
      CompletableFuture<T> future, Consumer<T> done, boolean finishing) {
    return (value, problem) -> {
      if (open.closed() || !agent.finished(future, finishing || problem != null)) return;
      // A completed checkpoint is not an agent failure if its presentation fails.
      if (problem == null) present(() -> done.accept(value));
      present(pane::refreshActions);
      present(open::changed);
      jobs.scheduleWaiting();
      if (problem == null) future.complete(value);
      else future.completeExceptionally(problem);
    };
  }

  private static void present(Runnable update) {
    try {
      update.run();
    } catch (RuntimeException failure) {
      LOG.warn("Proposal presentation failed; lifecycle continues", TraceOnly.of(failure));
    }
  }

  /// Runs the command with this id, which [#unavailableReason] has said is available.
  public void run(String id) {
    var single = solves.single();
    if (id.equals(ACCEPT) && single != null) {
      var general = generalReason(id);
      if (general == null) acceptPress.press(single);
      else status.message(general);
      return;
    }
    var why = unavailableReason(id);
    if (why != null) {
      status.message(why);
      return;
    }
    if (id.startsWith("review.")) {
      runReviewCommand(id);
      return;
    }
    if (id.equals(RECOVER)) {
      requestRecovery();
      return;
    }
    // Opening a kit decides nothing, whichever review it is from.
    if (id.equals(OPEN_KIT)) {
      openProposedKits(null);
      return;
    }
    if (id.equals(ACCEPT)
        || id.equals(REJECT)
        || id.equals("proposal.accept-file")
        || id.equals("proposal.reject-file")) beginReviewDecision();
    if (solves.batch() != null) runSetCommand(id);
    else if (solves.single() != null) runStoreCommand(id);
    else runProposalCommand(id);
  }

  private boolean pendingRecovery() {
    return pendingRestore != null && pendingRestore.pending();
  }

  private void requestRecovery() {
    if (pendingRecovery()) Objects.requireNonNull(pendingRestore).request();
    else if (restoreReason() == null) restores.recover(this::recoveryRestored);
  }

  private void runSetCommand(String id) {
    switch (id) {
      case REVIEW -> reviewReturn.showReview(true);
      // Only a set on screen comes here.
      case ACCEPT ->
          acceptPress.accept(Objects.requireNonNull(solves.batch()), editor.designEditGeneration());
      case REJECT -> staleRun.decline("Solves rejected. No files changed.");
      default -> {}
    }
  }

  private void runStoreCommand(String id) {
    switch (id) {
      case REVIEW, PREVIEW_JOB -> reviewReturn.showReview(true);
      case REJECT -> jobs.decline("Job result rejected. No files changed.");
      case CANCEL_ACCEPT -> {
        solveView.cancelWaiting();
        endReviewDecision();
        open.refreshActions();
        open.changed();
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
        var path = displayed.decisions().conflict(editor.dirtyFiles());
        comparison.pause();
        links.showPane("inspector");
        editor.selectPath(path);
        links.focusPane("editor");
      }
      case PREVIEW_JOB -> jobs.choose();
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
    long observed = designChanges;
    steps.checkpointStep(
        () -> checkpoints.save(openedProposal()),
        idSaved -> {
          history.markDraft(idSaved, boundaries);
          addresses
              .captureWhenCurrent(
                  idSaved,
                  () ->
                      observed == designChanges
                          && !editor.dirty()
                          && tabs.matchesOpenTabs(editor.openTabs()))
              .thenRun(() -> {
                var made = review();
                if (!open.closed() && made != null && made.checkpoint() == idSaved)
                  present(() -> displayed.requests().load(made));
              });
          showIdleReview();
          status.message("Checkpoint " + idSaved + " saved.");
        });
  }

  private void openCheckpointReview() {
    if (!isOpen() && openedProposal().manualCheckpoint())
      steps.checkpointStep(
          () -> {
            openedProposal().compareCheckpoint();
            return true;
          },
          opened -> openReview());
    else openReview();
  }

  private void showReviewFiles() {
    reviewReturn.showReview(true);
    if (!pane.showingAgent()) pane.showFilesTab();
    if (editor.comparing()) editor.focusText();
  }

  private void openReview() {
    checkpoints.openCells();
    reviewReturn.showReview(true);
    refresh();
  }

  public void focusReviewTab() {
    if (isOpen()) reviewReturn.showReview(true);
    else links.focusPane("review");
  }

  // ---- a job's result ----

  /// Opens the review of a completed, module-owned job right away, through the same steps as
  /// Preview job result but without asking for its id. Nothing is applied until the reviewer
  /// accepts. When a review cannot open now, the result waits and opens as soon as Review is free:
  /// a module holds Solve until its result is decided, so a result must never wait unseen.
  @Override
  public void offerJob(String jobId) {
    jobs.offer(jobId);
  }

  /// The extension can leave at any point. Until a write succeeds, this checkpoint is provisional
  /// and declining the request must leave every file in the site alone.
  @Override
  public void reviewExtension(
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
    steps.beginFileChange();
    var boundaries = editor.historyBoundaries();
    steps.checkpointStep(
        () -> checkpoints.startNamed(openedProposal(), source),
        note -> {
          long checkpoint = openedProposal().checkpoint().orElseThrow().id();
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
          steps.endFileChange();
          done.accept(Optional.of(new WorkspaceEditApplier.Refused(problem.toString())));
        });
  }

  private record ExtensionDraft(
      long checkpoint,
      Proposal.NamedSource source,
      String note,
      Consumer<Optional<WorkspaceEditApplier.Refused>> done) {}

  private void publishExtension(ExtensionDraft draft, ReviewDraft result) {
    reviewReturn.remember();
    steps.checkpointStep(
        () -> {
          openedProposal().publishDraft(draft.checkpoint());
          return site.discoverDesignFiles();
        },
        files -> {
          steps.endFileChange();
          reviewSession.clearReview();
          reviewSite.published(files);
          reviewReturn.showReview(true);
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
          steps.endFileChange();
          steps.problem(
              NewerWorld.afterWrite(
                  problem, "The proposal is open, but Studio couldn’t refresh its files.", null),
              problem.toString(),
              "Retry",
              REFRESH,
              this::refresh);
          refresh();
          draft.done().accept(result.refusal());
        });
  }

  private void abandonExtension(ExtensionDraft draft, WorkspaceEditApplier.Refused refusal) {
    steps.checkpointStep(
        () -> {
          openedProposal().abandonDraft(draft.checkpoint());
          return refusal;
        },
        result -> {
          steps.endFileChange();
          closeReview();
          draft.done().accept(Optional.of(result));
        },
        problem -> {
          steps.endFileChange();
          steps.problem(
              NewerWorld.afterWrite(
                  problem,
                  "Studio couldn’t close the unused checkpoint. Review the site files.",
                  null),
              problem.toString(),
              null,
              null,
              null);
          draft.done().accept(Optional.of(refusal));
        });
  }

  private void showJobReview(SolveResults.PreviewResult prepared, JobPreviews.Data data) {
    StudioDiagnostics.interaction(Interaction.SOLVE_REVIEW);
    var fetched = prepared.fetched();
    // Only a result with a solve to review is shown.
    var review = Objects.requireNonNull(fetched.store());
    solveView.clearAccepted();
    solves.show(review, () -> putOnScreen(prepared, data), this::takeDownUnshown);
  }

  private void putOnScreen(SolveResults.PreviewResult prepared, JobPreviews.Data data) {
    var fetched = prepared.fetched();
    // Only a result with a solve to review is shown.
    var review = Objects.requireNonNull(fetched.store());
    scene.clear();
    steps.retireRefresh();
    var preview = solveView.attachPreview(review, data, prepared.preview());
    pane.showStore(
        DisplayedReview.reviewSource(review.origin().source(), ReviewPane.Source.JOB),
        fetched.report(),
        review.offer(),
        review.files(),
        review.designs(),
        preview,
        prepared.previewFailed());
    noteDesignChangedAfterSolve();
    if (open.closed() || solves.single() != review) return;
    reviewReturn.showReview(true);
    solveView.showProposed(review.designs());
    reviewNavigation.reveal(() -> solveView.reveal(review));
    open.changed();
  }

  private void takeDownUnshown() {
    open.end();
    status.message(SolveReviews.UNSHOWN);
    open.changed();
  }

  /// Turns a press of Accept the dispatcher refused into a wait for the editor, when only the
  /// editor's check stands in the way.
  public boolean deferSolveAcceptance(String ignoredDispatchMessage) {
    return generalReason(ACCEPT) == null && acceptPress.defer();
  }

  // ---- a review set ----

  /// Why Solve everything out of date cannot run now, or null when it can.
  @Override
  public @Nullable String solveOutOfDateReason(boolean engineReady) {
    if (restoreReason() != null) return restoreReason();
    if (site.isDemo()) return "Solving requires a local site. The demo changes no files.";
    if (!results.canRun(engineReady)) return "The engine is not ready.";
    var setup = setupReason();
    if (setup != null) return setup;
    if (results.running() != null) return "Studio is solving everything out of date.";
    if (solves.batch() != null && !solves.needsRerun())
      return "Accept or reject the open solves first.";
    if (solves.single() != null) return "Accept or discard the open job result first.";
    if (agent.reserved()) return "Wait for the current agent turn to finish.";
    if (steps.busy()) return ReviewSteps.WAIT;
    if (openedProposal().isOpen()) return "Decide the changes in Review first.";
    // The engine solves the saved design files.
    return editorReason(true);
  }

  /// Runs `ae solve --stale` and opens its review set. A set that can no longer be accepted is
  /// replaced; nothing is written until Accept.
  @Override
  public void solveOutOfDate(@Nullable Invocation invocation) {
    var why = solveOutOfDateReason(invocation != null);
    if (why != null) {
      status.message(why);
      return;
    }
    staleRun.start(invocation);
  }

  /// Whether a solve of everything out of date is running, which Cancel solve stops.
  @Override
  public boolean staleSolveRunning() {
    return staleRun.running();
  }

  /// Stops a running solve of everything out of date, from Cancel solve.
  @Override
  public void cancelStaleSolve() {
    staleRun.cancel();
  }

  private @Nullable SetBlock setAcceptBlock() {
    var block =
        solves.batchBlock(
            editor.designEditGeneration(),
            design -> editor.dirtyFiles().contains(design),
            editor::solveAdmission);
    return switch (block) {
      case null -> null;
      case SolveReviews.Block.OutOfDate ignored ->
          new SetBlock(SetBlock.Kind.OUT_OF_DATE, SET_CHANGED);
      case SolveReviews.Block.Unsaved file ->
          new SetBlock(
              SetBlock.Kind.UNSAVED_FILE,
              "Save or discard the change in "
                  + file.design()
                  + " to accept. These solves were made from the saved file.");
      case SolveReviews.Block.EditorUnavailable blocked ->
          // Only an admission that refuses blocks, and each of those says why.
          new SetBlock(SetBlock.Kind.WAIT, Objects.requireNonNull(blocked.admission().reason()));
    };
  }

  public void fileOperationsChanged() {
    if (open.closed()) return;
    displayed.invalidateSavedEvidence();
    staleRun.noteChanged();
    solveView.designEdited(editor.designEditGeneration());
    noteDesignChangedAfterSolve();
    open.refreshActions();
    acceptPress.resumeWaiting();
    jobs.scheduleWaiting();
  }

  /// A solve whose design changed after it can never be accepted, so Review says so as soon as it
  /// does, not once Accept is pressed. The result's preview ends, as a refused Accept ends it, so
  /// Solve can run again and its result takes this one's place.
  private void noteDesignChangedAfterSolve() {
    var review = solves.single();
    if (review == null
        || steps.changingFiles()
        || solveAcceptanceDeferred()
        || review.survey()
        || !review.designChanged(
                editor.openVersion(Objects.requireNonNull(review.offer().design())))
            && !solves.changedSinceStart(review)) return;
    pane.solveOutOfDate(DESIGN_CHANGED);
    if (solves.needsRerun()) return;
    solves.requireRerun(review);
    previews.revokeData(review.offer().job(), review.origin(), "discarded");
    open.changed();
  }

  private void refreshUndo() {
    var proposal = proposal();
    solveView.refreshUndo(history.last(), !isOpen() && proposal != null && proposal.canUndoSolve());
  }

  private void decide(Command command) {
    switch (displayed
        .decisions()
        .admit(command, pane.proposalFiles.selectedPath(), editor.dirtyFiles())) {
      case Block block -> {
        endReviewDecision();
        status.message(block.reason());
      }
      case Decision decision -> {
        // The subject is fixed here, at the press, and every later step checks against it.
        var subject =
            DecisionSubject.capture(
                command.keeps() ? Outcome.KEEP : Outcome.UNDO,
                subjectFiles(decision),
                displayed.revision(),
                editor);
        if (command.keeps()) keep(decision, subject);
        else undo(decision, subject);
      }
    }
  }

  /// A whole-checkpoint Keep accepts every compared file. A whole-checkpoint Undo restores the
  /// store's plan, which the confirmation shows and the store verifies, and a held review replays
  /// editor history, which checks its own files.
  private static List<Review.FileDiff> subjectFiles(Decision decision) {
    return switch (decision.target()) {
      case FILES, KEPT_FILES -> decision.files();
      // Keep waits for the comparison.
      case CHECKPOINT ->
          decision.command().keeps()
              ? Objects.requireNonNull(decision.comparison()).files()
              : List.of();
      case HELD_REVIEW -> List.of();
    };
  }

  private void keep(Decision decision, DecisionSubject subject) {
    switch (decision.target()) {
      case HELD_REVIEW ->
          editor
              .replayHistory(history.reopened(), true)
              .thenAccept(refusal -> refusal.ifPresent(status::message));
      case FILES -> keepFiles(decision, subject);
      case KEPT_FILES -> finishKeptReview(decision, subject);
      case CHECKPOINT -> keepCheckpoint(decision, subject);
    }
  }

  private void closeUnchangedReview() {
    var owner = openedProposal();
    var shown = displayed.agentPublication();
    beginReviewDecision();
    steps.checkpointStep(
        () -> {
          owner.discardUnchanged(shown);
          return null;
        },
        ignored -> {
          closeReview();
          decided(true, "Review closed. The saved files match the checkpoint.");
        },
        problem -> finishAgentReviewFailed(problem, "Studio couldn’t close the unchanged review."));
  }

  /// Closes a held review by way of copies. That accepts the files as they are, so it is admitted
  /// and remembered as Keep is.
  private void saveCopiesAndClose() {
    switch (saveCopiesAdmission()) {
      case Block block -> {
        endReviewDecision();
        status.message(block.reason());
      }
      case Decision decision -> closeWithCopies(decision);
    }
  }

  private Admission saveCopiesAdmission() {
    return displayed
        .decisions()
        .admit(Command.KEEP_CHANGES, pane.proposalFiles.selectedPath(), editor.dirtyFiles());
  }

  private void closeWithCopies(Decision decision) {
    var owner = openedProposal();
    var view = decision.view();
    boolean agent = view.agentReview();
    // Keep waits for the comparison.
    var shown =
        view.reopened()
            ? List.<Review.FileDiff>of()
            : Objects.requireNonNull(decision.comparison()).files();
    var subject = DecisionSubject.capture(Outcome.KEEP, shown, displayed.revision(), editor);
    // The accept also takes in the files kept one by one, and a held review's own changes.
    var historyFiles = new LinkedHashSet<>(subject.paths());
    view.decidedFiles()
        .forEach((file, state) -> {
          if (state == FileDecision.KEPT) historyFiles.add(Path.of(file));
        });
    // A reopened review holds the acceptance it reopened.
    if (view.reopened())
      Objects.requireNonNull(view.held())
          .files()
          .changes()
          .forEach(change -> historyFiles.add(Path.of(change.path())));
    beginReviewDecision();
    keepWithEditorApproval(
        subject,
        historyFiles,
        () ->
            approval -> {
              approval.reserve();
              return checkpoints.closeWithCopies(owner);
            },
        closed -> {
          if (view.reopened()) history.dropReopened();
          history.remember(owner, closed.value().accepted(), List.of(), closed.admission());
          closeReview();
          var keptBefore =
              view.reopened() ? Objects.requireNonNull(view.held()).files().changes().size() : 0;
          var says = copiesMessage(closed.value(), keptBefore, owner.closedRespelled());
          // Kept until dismissed, since it is the one place that says where the copies are.
          status.result(says);
          if (agent) agentOutcome.accept(says);
        },
        problem ->
            finishAgentReviewFailed(problem, problem.getMessage() + " The review stays open."));
  }

  /// Kept short, since the status bar cuts a long message and the last part says how to get back.
  ///
  /// @param keptBefore as for [HeldKits#show]: changes that the close lets go of for good
  private static String copiesMessage(
      Proposal.ClosedByCopies closed, int keptBefore, Map<String, String> respelled) {
    var saved = closed.copies();
    var undo = " Undo " + DesignHistory.acceptanceTitle(closed.accepted());
    var said =
        keptBefore == 0
            ? copiesMade(saved) + " Your files are kept." + undo + " brings the review back."
            : lost(saved, keptBefore) + undo + " restores only the checkpoint." + unread(saved);
    return "Review closed. " + said + ProposalHistory.respelledNote(respelled);
  }

  private static String copiesMade(SavedKits saved) {
    var made = "";
    if (saved.kits().size() == 1)
      made = "A copy of " + saved.kits().getFirst() + " is in " + saved.folder() + ".";
    else if (!saved.kits().isEmpty())
      made = "Copies of " + saved.kits().size() + " kits are in " + saved.folder() + ".";
    var said = (made + unread(saved)).strip();
    return said.isEmpty() ? "Every kit it held is on the site." : said;
  }

  /// What goes with a review that had been kept and undone, and where the kits that do not are.
  private static String lost(SavedKits saved, int keptBefore) {
    var copied =
        saved.kits().isEmpty()
            ? ""
            : ", except the "
                + (saved.kits().size() == 1 ? "kit" : "kits")
                + " in "
                + saved.folder();
    return "Earlier changes to " + HeldKits.files(keptBefore) + " are lost" + copied + ".";
  }

  /// The kits no copy could be made of, or nothing when there are none.
  private static String unread(SavedKits saved) {
    if (saved.unread().isEmpty()) return "";
    return " Studio couldn’t read its own stored copy of "
        + String.join(", ", saved.unread())
        + ", so no copy of "
        + (saved.unread().size() == 1 ? "that kit" : "those kits")
        + " was saved.";
  }

  private void finishKeptReview(Decision decision, DecisionSubject subject) {
    var owner = openedProposal();
    keepFileStep(
        decision,
        subject,
        () -> {
          if (owner.view() != decision.view())
            throw new CheckpointStore.StaleReview(
                "The review changed. Review the kept files again.");
          // Kept files come from a comparison.
          var comparison = Objects.requireNonNull(decision.comparison());
          return approval -> owner.finishKeptReview(decision.view(), comparison, approval);
        },
        problem -> finishAgentReviewFailed(problem, "Studio couldn’t finish keeping the changes."));
  }

  private void finishAgentReviewFailed(Throwable problem, String headline) {
    endReviewDecision();
    if (!isOpen()) {
      closeReview();
      steps.failed(problem);
      return;
    }
    displayed.refreshFailed();
    if (decisionMoved(problem)) return;
    if (problem instanceof CheckpointStore.StaleReview) {
      status.message(problem.getMessage());
      refresh();
    } else steps.problem(headline, problem, "Refresh review", REFRESH, this::refresh);
  }

  private void keepCheckpoint(Decision decision, DecisionSubject subject) {
    var owner = openedProposal();
    // Keep waits for the comparison.
    var published = Objects.requireNonNull(decision.comparison());
    boolean agent = decision.view().agentReview();
    // The check can become usable between publishing Review and pressing Keep. Give history the
    // address request while the accepted files still describe that check.
    if (!agent) present(() -> displayed.requests().loadBeforeKeep(published));
    keepWithEditorApproval(
        subject,
        Set.copyOf(subject.paths()),
        () ->
            approval -> {
              approval.reserve();
              return checkpoints.accept(owner, published);
            },
        kept -> {
          if (!agent) present(() -> displayed.requests().loadAccepted(published));
          history.remember(owner, kept.value(), List.of(), kept.admission());
          closeReview();
          decided(agent, "Changes kept.");
        },
        this::keepFailed);
  }

  private void keepFailed(Throwable problem) {
    endReviewDecision();
    if (decisionMoved(problem)) return;
    if (problem instanceof CheckpointStore.StaleReview)
      steps.problem(
          "The saved files don’t match this comparison. Refresh Review and try again.",
          problem.getMessage(),
          "Refresh review",
          REFRESH,
          this::refresh);
    else steps.problem("Studio couldn’t accept these changes.", problem, null, null, null);
  }

  private void sendBack() {
    var comment = pane.comment();
    if (comment.isEmpty()) {
      reviewReturn.showReview(true);
      pane.focusComment();
      status.message("Write a comment in the review pane, then send the proposal back.");
      return;
    }
    var message = comment.orElseThrow();
    var conversation = handoff.get();
    steps.checkpointStep(
        () -> openedProposal().sendBack(List.of(message)),
        kept -> {
          pane.clearComment();
          status.message("Saved " + count(kept.size(), "comment") + " for the agent.");
          refresh();
          if ("review".equals(links.selectedTaskPane())) links.focusPane("agent");
          conversation.handOff(kept.getFirst().proposal().orElseThrow(), kept);
        });
  }

  private void keepFiles(Decision decision, DecisionSubject subject) {
    var owner = openedProposal();
    keepFileStep(
        decision, subject, () -> checkpoints.prepareFileKeep(owner, decision), this::keepFailed);
  }

  private void keepFileStep(
      Decision decision,
      DecisionSubject subject,
      ProposalWork.Operation<PreparedKeep<Proposal.@Nullable Acceptance>> prepare,
      Consumer<Throwable> failed) {
    var owner = openedProposal();
    var historyFiles = new LinkedHashSet<>(subject.paths());
    // Ordinary Keep approves the pending selection. If it finishes the review, its history
    // also covers files that were kept by an earlier decision.
    decision
        .view()
        .decidedFiles()
        .forEach((file, state) -> {
          if (state == FileDecision.KEPT) historyFiles.add(Path.of(file));
        });
    // Files are kept only from a comparison.
    var comparison = Objects.requireNonNull(decision.comparison());
    for (var file : comparison.compared().referencedData().keySet())
      historyFiles.add(Path.of(file));
    keepWithEditorApproval(
        subject,
        Set.copyOf(historyFiles),
        prepare,
        kept -> finishKeepingFiles(owner, decision, kept),
        failed);
  }

  private void finishKeepingFiles(
      Proposal owner, Decision decision, EditorCommit<Proposal.@Nullable Acceptance> kept) {
    if (isOpen()) {
      endReviewDecision();
      refresh();
    } else {
      if (kept.value() != null) history.remember(owner, kept.value(), List.of(), kept.admission());
      closeReview();
    }
    var says =
        decision.command().singleFile()
            ? "Kept " + decision.files().getFirst().path() + "."
            : "Changes kept.";
    decided(decision.view().agentReview(), says);
  }

  private void changeKeep(boolean redo) {
    if (!(keepChange(redo) instanceof KeepDecision decision)) return;
    var owner = openedProposal();
    var subject =
        DecisionSubject.capture(
            Outcome.CHANGE_KEEP, List.of(decision.file()), displayed.revision(), editor);
    this.<@Nullable RedoKeep>keepWithEditorApproval(
        subject,
        Set.of(),
        () -> prepareKeepChange(owner, decision)::commit,
        kept -> finishKeepChange(decision, kept.value()),
        failure -> keepChangeFailed(decision, failure));
  }

  /// The final check runs at the front of the editor's file queue, after every save the builder
  /// started before pressing. The editor admits the comparison and its revision together with the
  /// history boundary in one event-thread turn, then the proposal checks the saved bytes under its
  /// lock.
  private <T extends @Nullable Object> void keepWithEditorApproval(
      DecisionSubject subject,
      Set<Path> historyFiles,
      ProposalWork.Operation<PreparedKeep<T>> prepare,
      Consumer<EditorCommit<T>> done,
      Consumer<Throwable> failed) {
    long generation = displayed.generation();
    var root = site.root();
    EditorApproval approval =
        () -> {
          var screen = new AtomicReference<DecisionSubject.Moved>();
          var admitted =
              editor.reserveReviewedRevisions(
                  subject.editor(),
                  () -> {
                    if (open.closed() || generation != displayed.generation()) return false;
                    var moved = subject.movedOnScreen(displayed.revision());
                    moved.ifPresent(screen::set);
                    return moved.isEmpty();
                  },
                  historyFiles);
          if (admitted != null) return admitted;
          throw new DecisionSubject.SubjectMoved(
              screen.get() != null ? screen.get() : subject.editorMoved());
        };
    ProposalWork.Operation<PreparedKeep<T>> explained =
        () -> {
          var write = prepare.run();
          return admission -> subject.explainRefusal(root, () -> write.commit(admission));
        };
    steps.editorWrite(subject, explained, approval, done, failed);
  }

  private static Proposal.KeepChange prepareKeepChange(Proposal owner, KeepDecision decision)
      throws IOException {
    return switch (decision) {
      case UndoKeep undo -> owner.prepareUndoKeep(undo.view(), undo.file());
      case ReinstateKeep redo -> owner.prepareRedoKeep(redo.token());
    };
  }

  private void finishKeepChange(KeepDecision decision, @Nullable RedoKeep token) {
    displayed.offerRedo(token);
    // The old rows stay mounted until a fresh comparison can publish with the committed decisions.
    refresh();
    var file = decision.file().path();
    decided(
        true,
        decision instanceof ReinstateKeep
            ? "Kept " + file + " again."
            : file + " needs review again.");
  }

  /// A moved subject wrote nothing. Say what moved, then show the comparison as it is now.
  private boolean decisionMoved(Throwable failure) {
    if (!(failure instanceof DecisionSubject.SubjectMoved moved)) return false;
    endReviewDecision();
    refreshAfterKeepRefusal(moved);
    return true;
  }

  private void keepChangeFailed(KeepDecision decision, Throwable failure) {
    if (decisionMoved(failure)) return;
    if (failure instanceof CheckpointStore.StaleReview) {
      if (failure instanceof CheckpointStore.StaleReview && decision instanceof ReinstateKeep)
        displayed.offerRedo(null);
      refreshAfterKeepRefusal(failure);
    } else steps.failed(failure);
  }

  private void refreshAfterKeepRefusal(Throwable failure) {
    status.message(failure.getMessage());
    refresh();
  }

  private void undo(Decision decision, DecisionSubject subject) {
    var owner = openedProposal();
    if (decision.target() == Target.FILES)
      confirmUndo(checkpoints.prepareFileUndo(owner, decision), subject);
    else
      steps.background(
          () -> checkpoints.prepareCheckpointUndo(owner, decision),
          undo -> {
            if (currentUndo(decision, subject)) confirmUndo(undo, subject);
          },
          failure -> {
            endReviewDecision();
            steps.failed(failure);
          });
  }

  private void confirmUndo(CheckpointReview.Undo undo, DecisionSubject subject) {
    var decision = undo.decision();
    var plan = undo.plan();
    var approval = new RestoreApproval(editor.openTabs(), plan, decision.view().checkpoint());
    var rejection = decision.rejection(plan).leaving(undo.leftAlone());
    if (!plan.empty()
        && !reviewNavigation.confirm(() -> undoConfirmation.test(rejection, approval.unsaved()))) {
      endReviewDecision();
      if (rejection.checkpointComparison()) status.message("Checkpoint restore cancelled.");
      else if (decision.target() != Target.FILES) status.message("The proposal is kept.");
      return;
    }
    if (!currentUndo(decision, subject)) return;
    var root = site.root();
    ProposalWork.Operation<CheckpointReview.Restored> apply =
        () -> subject.explainRefusal(root, undo.apply());
    restores.restore(
        subject,
        approval,
        apply,
        (result, failures) -> finishUndo(decision, result, failures),
        this::decisionMoved);
  }

  /// A modal confirmation can dispatch other actions, typing and a refresh. The pressed subject
  /// must still be the one on screen and in the editor before the restore is queued.
  private boolean currentUndo(Decision decision, DecisionSubject subject) {
    if (open.closed()) return false;
    if (displayed.decisions().recheck(decision, editor.dirtyFiles()) instanceof Block block) {
      endReviewDecision();
      status.message(block.reason());
      return false;
    }
    var moved = subject.movedOnScreen(displayed.revision());
    if (moved.isEmpty()) moved = subject.movedInEditor(editor);
    if (moved.isPresent()) {
      endReviewDecision();
      status.message(moved.orElseThrow().message());
      return false;
    }
    return true;
  }

  private void finishUndo(Decision decision, CheckpointReview.Restored result, RestoredTabs tabs) {
    boolean agent = decision.view().agentReview();
    switch (decision.target()) {
      case FILES -> {
        if (isOpen()) {
          endReviewDecision();
          refresh();
        } else closeReview();
        var says =
            decision.command().singleFile()
                ? "Undid the agent’s changes to " + decision.files().getFirst().path() + ". "
                : "Changes undone. ";
        var spelled = closingSpellings();
        restored(
            agent,
            says
                + "The agent’s version is saved as checkpoint "
                + result.backup()
                + "."
                + result.notRestored()
                + spelled,
            result.backup(),
            tabs);
      }
      case CHECKPOINT -> {
        // Review stays open for a kit the checkpoint holds and could not put back.
        if (isOpen()) {
          endReviewDecision();
          refresh();
        } else closeReview();
        restored(
            agent,
            restoreMessage(decision.rejection(result.restoration()), result)
                + result.notRestored()
                + closingSpellings(),
            result.backup(),
            tabs);
      }
      case HELD_REVIEW -> finishHeldUndo(agent, result, tabs);
      case KEPT_FILES -> throw new IllegalStateException("Kept files have no restore decision.");
    }
  }

  /// Undo in a held review changes no file but a missing kit it can put back.
  private void finishHeldUndo(boolean agent, CheckpointReview.Restored result, RestoredTabs tabs) {
    var written = result.restoration().written();
    var putBack = written.isEmpty() ? "" : " Studio put back " + String.join(", ", written) + ".";
    String says;
    // Review stays open for a kit the checkpoint holds and could not put back.
    if (isOpen()) {
      endReviewDecision();
      refresh();
      says = (putBack + result.notRestored()).strip();
    } else {
      history.dropReopened();
      closeReview();
      var without = openedProposal().closedWithout();
      var lost =
          without.isEmpty()
              ? ""
              : " Studio couldn’t read its own stored copy of "
                  + String.join(", ", without)
                  + ", so "
                  + (without.size() == 1 ? "that kit was" : "those kits were")
                  + " not put back.";
      says = "Review closed. Your current files are kept." + putBack + lost + closingSpellings();
    }
    decided(agent, tabs.addedTo(says));
  }

  /// Which kits a review that has just closed leaves under another spelling, or nothing while it is
  /// still open.
  private String closingSpellings() {
    return isOpen() ? "" : ProposalHistory.respelledNote(openedProposal().closedRespelled());
  }

  private static String restoreMessage(Rejection rejection, CheckpointReview.Restored result) {
    var done = result.restoration();
    if (rejection.checkpointComparison())
      return "Checkpoint "
          + rejection.view().checkpoint().orElseThrow().id()
          + " restored. Your previous files are saved as checkpoint "
          + result.backup()
          + ".";
    boolean agent = rejection.view().agentReview();
    return (agent ? "Changes undone. " : "Proposal rejected. ")
        + count(done.written().size(), "file")
        + " put back, "
        + count(done.deleted().size(), "file")
        + (agent ? " removed. The agent’s version" : " deleted. The proposed version")
        + " is saved as checkpoint "
        + result.backup()
        + ".";
  }

  public String acceptUndoName() {
    var title = history.undoableTitle(proposal());
    return title == null ? Actions.get(UNDO_ACCEPT).name() : "Undo " + title;
  }

  private void undoAccept() {
    history.adoptLast(openedProposal());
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
      steps.beginFileChange();
      open.changed();
    }

    @Override
    public void replayFinished(
        Proposal.Acceptance decision, boolean redo, @Nullable String problem) {
      completeAcceptanceReplay(decision, redo, problem);
    }
  }

  private void completeAcceptanceReplay(
      Proposal.Acceptance decision, boolean redo, @Nullable String problem) {
    steps.endFileChange();
    if (problem != null) endReviewDecision();
    if (problem == null && !open.closed()) {
      if (decision.solve()) {
        solveView.clearAccepted();
        // Keyboard history can replay an earlier solve while another result is in Review.
        // Its receipt must not replace that review's pane or release its comparison.
        if (!solves.open()) showIdleReview();
        staleRun.noteChanged();
        noteDesignChangedAfterSolve();
        status.message(
            redo
                ? ProposalHistory.accepted(decision) + " accepted again."
                : ProposalHistory.undone(decision));
      } else if (redo) {
        closeReview();
        sayKept(decision);
      } else {
        // The decision comes back where the builder is working: Command Z does not
        // move focus into Review.
        reviewReturn.showReview(false);
        refresh();
        decided(decision.agent(), ProposalHistory.reopenedReviewMessage(decision));
      }
      open.refreshActions();
      open.changed();
    }
  }

  /// A file Keep left is named in the message until the next step, and Details lists every one,
  /// since the status bar cuts a long list short.
  private void sayKept(Proposal.Acceptance decision) {
    var says = ProposalHistory.keptMessage(decision) + closingSpellings();
    var left = ProposalHistory.leftByKeep(decision);
    if (left.isEmpty()) decided(decision.agent(), says);
    else {
      steps.problem(says, LeftAlone.list(left, Integer.MAX_VALUE, "\n"), null, null, null);
      if (decision.agent()) agentOutcome.accept(says);
    }
  }

  private void reviewStepStarted() {
    open.changed();
    pane.refreshActions();
  }

  /// After every Review step's continuation, in the order the window has always been told.
  private void reviewStepSettled() {
    pane.refreshActions();
    open.changed();
    jobs.scheduleWaiting();
  }

  private void showIdleReview() {
    var proposal = proposal();
    if (proposal == null) pane.showNone(false);
    else
      proposal
          .lastAcceptedSolve()
          .ifPresentOrElse(
              pane::showAcceptedSolve, () -> pane.showNone(proposal.manualCheckpoint()));
  }

  /// The proposal ended, so the pane, the 3D view and the findings stop showing it.
  private void closeReview() {
    displayed.retireChoices();
    displayed.ended();
    var returning = reviewReturn.closing();
    solveView.clear();
    jobs.scheduleWaiting();
    reviewSession.closeReview();
    displayed.clearEvidence();
    comparison.clear();
    editor.resetComparisonSearch();
    checkpoints.closeCells();
    steps.retireRefresh();
    scene.clear();
    pane.setFindings(List.of());
    showIdleReview();
    comparison.show();
    updateAgentReviewNotice();
    returning.finish();
  }

  private boolean agentReturnAvailable() {
    return !pane.showingAgent()
        || !comparison.paused()
            && (editor.comparing()
                || pane.isShowing()
                || "review".equals(links.selectedTaskPane()));
  }

  // ---- the review ----

  /// Makes the review again from the files and design cells as they are now, off the event thread.
  /// A read of the agent's saved files that failed is asked again, possibly of a different engine.
  /// A solve under review, one or a set, is not compared: it has no checkpoint proposal to compare.

  void refresh() {
    if (open.closed() || solves.open()) return;
    if (!isOpen()) {
      if (review() != null) closeReview();
      return;
    }
    reviewSession.retryFailedSaved();
    var owner = openedProposal();
    steps.refresh(
        () -> {
          var compared = owner.view();
          return new ReviewRead(checkpoints.read(owner), compared);
        },
        result -> refreshWrite(owner, result),
        this::publishRefresh);
  }

  private record ReviewRead(CheckpointReview.Read comparison, ProposalView view) {}

  private static Optional<ProposalWork.Operation<ReviewRead>> refreshWrite(
      Proposal owner, ReviewRead result) {
    var invalidations = result.comparison().invalidations();
    if (invalidations.isEmpty()) return Optional.empty();
    return Optional.of(() ->
        owner
            .applyInvalidations(result.view(), invalidations)
            .map(view -> new ReviewRead(result.comparison(), view))
            .orElse(result));
  }

  private void publishRefresh(ReviewRead result, @Nullable Throwable problem) {
    if (problem != null) {
      displayed.refreshFailed();
      steps.problem(
          NewerWorld.words(problem, "Studio couldn’t refresh Review.", null),
          problem.getMessage() == null ? problem.toString() : problem.getMessage(),
          "Retry",
          REFRESH,
          this::refresh);
      open.changed();
    } else if (openedProposal().view() != result.view()) refresh();
    else show(result.comparison().review(), result.comparison().compile(), result.view());
  }

  private void refreshSoon() {
    if (!open.closed()) refreshTimer.restart();
  }

  /// The language service changed: when the review is on screen it follows.
  public void languageChanged() {
    if (open.closed()) return;
    previews.languageChanged(lsp);
    displayed.requests().languageChanged();
    displayed.invalidateSavedEvidence();
    if (isOpen()
        && (openedProposal().reopened() || comparison.reviewSelected() || pane.showingAgent()))
      refreshSoon();
    displayed.requests().askAgainIfStale(review());
  }

  /// Shows `made` and tells the agent's notice and the window, in the order they have always heard.
  private void show(Review made, Optional<ReviewCompile> cellsCompile, ProposalView state) {
    displayed.show(made, cellsCompile, state);
    updateAgentReviewNotice();
    open.changed();
  }

  // ---- what the pane's rows do ----

  private final class PaneHost implements ReviewPane.Host {
    @Override
    public @Nullable String openText(Path file) {
      return editor.openDesignText(file).orElse(null);
    }

    @Override
    public void openProposedKit(Path file) {
      openProposedKits(file);
    }

    @Override
    public @Nullable String setAcceptNotice() {
      var block = acceptBlock();
      return block != null && block.kind() == SetBlock.Kind.UNSAVED_FILE ? block.text() : null;
    }

    @Override
    public @Nullable String solveAction() {
      return solves.batch() != null ? SOLVE_OUT_OF_DATE : links.solveAction();
    }

    @Override
    public String solveUnavailableReason() {
      return links.solveUnavailableReason();
    }

    @Override
    public void changeSelected(ChangeTree.Target target) {
      if (!displayed.evidenceAvailable()) return;
      reviewNavigation.reveal(() -> {
        selection.select(target.element(), null, ElementSelection.Origin.PICKED);
        boolean framed = scene.lookAt(target);
        // Selecting checkpoint source in a folded task pane must leave its navigator open.
        if (pane.showingCheckpoint())
          displayed.revealCheckpointSource(target.element(), displayed.checkpointSourceSide());
        else if (framed) links.showPane("view3d");
      });
    }

    @Override
    public void changeActivated(ChangeTree.Target target) {
      if (!displayed.evidenceAvailable()) return;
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
      reviewNavigation.revealSource(() -> {
        links.showPane("editor");
        if (!editor.reveal(element.get()))
          status.message("Cannot open element: invalid source location.");
      });
    }

    @Override
    public void fileActivated(Review.FileDiff file, int line) {
      if (pane.showingCheckpoint()) {
        var reason = comparison.sourceReason();
        if (reason == null) comparison.openFile(file, () -> line);
        else status.message(reason);
        return;
      }
      if (file.kind() == FileChange.Kind.DELETED) {
        status.message(file.path() + " is deleted, so there is no file to open.");
        return;
      }
      reviewNavigation.revealSource(() -> {
        links.showPane("editor");
        editor.open(Path.of(file.path()), line, 1);
      });
    }

    @Override
    public void checkpointFileSelected() {
      comparison.resume();
      open.changed();
    }

    @Override
    public void findingActivated(Finding finding) {
      if (displayed.evidenceAvailable())
        reviewNavigation.revealSource(() -> links.openFinding(finding));
    }

    @Override
    public void relatedActivated(Diagnostic diagnostic, FindingPlace place) {
      if (displayed.evidenceAvailable())
        reviewNavigation.revealSource(() -> links.openRelated(diagnostic, place));
    }

    @Override
    public void viewChosen(ReviewView next) {
      displayed.viewChosen(next);
    }

    @Override
    public void addressSelected(AddressChanges.Change change) {
      if (!displayed.evidenceAvailable() || !reviewSession.changes().contains(change)) return;
      reviewNavigation.reveal(() -> {
        links.showAddress(change.designAddress());
        if (pane.showingAgent()) comparison.show();
        scene.lookAt(change);
        displayed.revealCheckpointSource(
            change.element(),
            change.kind() == AddressChanges.Kind.REMOVED
                ? DiffView.Side.BEFORE
                : DiffView.Side.AFTER);
      });
    }
  }

  /// A click on drawn cells in the 3D view selects their row, and does not move the camera.
  private boolean picked(ChangeTree.Target target) {
    if (displayed.view() != ReviewView.BEFORE && !displayed.evidenceAvailable()) return false;
    pane.showChangesTab();
    if (target instanceof ChangeTree.Target.OfCells row)
      pane.selectCellsQuietly(row.element(), row.cells());
    else pane.selectElementQuietly(target.element());
    reviewNavigation.reveal(() -> {
      selection.select(target.element(), null, ElementSelection.Origin.PICKED);
      displayed.revealCheckpointSource(target.element(), displayed.checkpointSourceSide());
    });
    return true;
  }

  // ---- the status bar ----

  /// Adds the item that says a proposal is open, which a click opens the review from.
  public void fillStatus(StatusBar bar) {
    if (!isOpen()) {
      bar.setAgent(null);
      return;
    }
    var item = Ui.small(reviewStatusText(), "accent-text");
    item.setName("proposalStatus");
    item.setIcon(Icons.get("proposal", StudioTheme.px("icon-sm"), "accent-text"));
    item.setToolTipText(
        checkpointReviewOpen() ? "Review checkpoint changes" : "Review the proposal");
    item.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    item.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent event) {
            links.actions().run(REVIEW);
          }
        });
    bar.setAgent(item);
  }

  private String reviewStatusText() {
    if (openedProposal().reopened() && openedProposal().agentReview())
      return "Saved review · Keep or undo changes";
    if (pane.showingAgent())
      return "Agent changes · " + count(pane.proposalFiles.pending().size(), "file") + " to decide";
    return checkpointReviewOpen() ? "Checkpoint review open" : "Proposal open";
  }

  private boolean checkpointReviewOpen() {
    return !solves.open()
        && openedProposal().isOpen()
        && !openedProposal().agentReview()
        && openedProposal().namedSource().isEmpty();
  }

  /// Whether a focused component is where a decision is made (Review, the agent or the comparison)
  /// rather than the editor, preview or Inspector that Review interrupted.
  private boolean reviewOwns(Component owner) {
    if (editor.comparisonHasFocus(owner)) return true;
    for (var up = owner; up != null; up = up.getParent())
      if (up == pane || up instanceof ToolWindow window && "Agent".equals(window.getName()))
        return true;
    return false;
  }

  private void beginReviewDecision() {
    reviewReturn.beginDecision();
  }

  private void endReviewDecision() {
    reviewReturn.endDecision();
  }

  // ---- helpers and test hooks ----

  private static String count(int number, String noun) {
    return number + " " + noun + (number == 1 ? "" : "s");
  }

  /// Replaces where the design's elements and their members come from, for a test with no engine.
  void addressesForTest(ReviewAddresses.Source source) {
    addresses.source(source);
  }

  /// Whether a checkpoint keeps no cells only because the engine was checking the design then.
  boolean savedDuringACheckForTest(long checkpoint) {
    return checkpoints.savedDuringACheckForTest(checkpoint);
  }

  /// Changes how long a checkpoint waits for the design's cells.
  void cellsWaitForTest(Duration limit) {
    checkpoints.cellsWaitForTest(limit);
  }

  /// Changes how long a turn waits for the addresses it will be compared with.
  void addressCaptureLimitForTest(Duration limit) {
    addresses.captureLimit(limit);
  }

  /// How many answers about changes by address arrived while a decision was closing Review.
  int answersWhileClosingForTest() {
    return reviewSession.answersWhileClosing();
  }

  /// The decision Undo would undo next, or null.
  DesignHistory.@Nullable Step lastAcceptanceForTest() {
    return history.last();
  }

  /// What an Undo of `step` lists by address, or null when nothing is kept for it.
  @Nullable List<AddressChanges.Change> acceptedChangesForTest(DesignHistory.Step step) {
    return reviewSession.keptChanges(step);
  }

  /// Holds the proposal worker until `release` completes, so a test can put an engine answer
  /// between the steps of a decision.
  void holdWorkerForTest(CompletableFuture<Void> release) {
    steps.holdWorkerForTest(release);
  }

  /// Signals a test once the worker has returned from the work already queued.
  void afterWorkerForTest(Runnable task) {
    steps.afterWorkerForTest(task);
  }

  /// Lets the test deliver review evidence after Keep commits on disk and before it publishes.
  void afterKeepCommitForTest(Runnable task) {
    steps.afterKeepCommitForTest(task);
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
  void jobChoiceForTest(JobResultOpening.Choice next) {
    jobs.choiceForTest(next);
  }

  /// Replaces where today's design cells come from, for a test with no language service.
  void cellsForTest(CellsSource source) {
    checkpoints.sourceForTest(source);
  }

  /// Replaces the question a reject asks, for a test with no window.
  void confirmationForTest(Confirmation next) {
    undoConfirmation = (rejection, unsaved) -> next.reject(rejection.plan(), unsaved);
  }

  /// Replaces how a finished restore is told, for a test with no window.
  void noticeForTest(Consumer<String> next) {
    restores.noticeForTest(next);
  }

  @Override
  public void close() {
    if (open.closed()) return;
    open.close();
    whenOpened = null;
    if (pendingRestore != null) pendingRestore.close();
    displayed.retireChoices();
    reviewReturn.close();
    editor.reviewDiff(null);
    jobs.close();
    staleRun.close();
    solves.cancelDeferred();
    solves.clear();
    solveView.clear();
    displayed.requests().close();
    checkpoints.closeCells();
    previews.discardAll();
    history.close();
    agent.close();
    unsubscribeAvailability.run();
    results.unsubscribeProgress();
    refreshTimer.stop();
    scene.close();
    steps.close();
  }
}
