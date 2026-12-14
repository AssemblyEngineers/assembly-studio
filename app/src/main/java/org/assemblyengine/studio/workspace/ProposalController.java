package org.assemblyengine.studio.workspace;

import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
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
import org.assemblyengine.studio.cli.StaleSolve;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics.Interaction;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.extensions.ExtensionCalls;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.AgentHandoff;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.proposal.SolverAcceptance;
import org.assemblyengine.studio.proposal.SolverOffer;
import org.assemblyengine.studio.review.ChangeTree;
import org.assemblyengine.studio.review.DesignChanges;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.Span;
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
  private static final String RESOLVE_AGENT_CONFLICT =
      "Resolve the file with both your edits and the agent’s changes first.";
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

  private record FinishedTurn(Review review, DemoSite.Listing files, String message) {}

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

    void revealProposalOverlay(org.assemblyengine.studio.view3d.View3dPane.ProposalSlices slices);

    /// A separate check that never sees the builder's open buffers.
    LanguageServer openReviewEngine(org.assemblyengine.studio.lsp.LanguageContext context);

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

  /// What the worker found out about a job's result, and the proposal it started for it.
  private record StoreReview(
      SolverOffer.Request request,
      SolverOffer offer,
      JobPreviews.Origin origin,
      List<SolverAcceptance.FileSummary> files) {}

  private record DeferredSolveAccept(StoreReview review, long designGeneration) {}

  static final String SOLVE_OUT_OF_DATE = "solve.out-of-date";
  static final String SET_CHANGED = "The design changed after these solves. Solve again.";

  /// One proposal of a review set, in solve order, with what accepting it saves.
  private record SetMember(
      StaleSolveEvents.Job job,
      SolverOffer.Request request,
      SolverOffer offer,
      List<SolverAcceptance.FileSummary> files,
      JobReport report) {}

  /// The proposals of one `ae solve --stale` run. They are accepted or rejected together, never one
  /// alone: each was solved against the proposals before it.
  ///
  /// @param designGeneration the design edits Studio had counted when the run started
  /// @param started when the run started, to tell a design file change that came after it
  private record ReviewSet(List<SetMember> members, long designGeneration, long started) {}

  private record PreparedSet(StaleSolveEvents.Outcome outcome, List<SetMember> members) {}

  private ReviewSet reviewSet;
  private boolean setNeedsRerun;
  private StaleSolve staleRun;
  private java.util.function.Function<
          org.assemblyengine.studio.cli.Invocation, StaleSolveEvents.Outcome>
      staleRunner;
  private java.util.function.Function<String, JobClient.Binding> setBindings;

  /// Answers `ae solve --stale` in place of the engine.
  void staleSolveForTest(
      java.util.function.Function<
              org.assemblyengine.studio.cli.Invocation, StaleSolveEvents.Outcome>
          runner) {
    staleRunner = runner;
  }

  /// Binds a set's elements in place of the language service.
  void setBindingsForTest(java.util.function.Function<String, JobClient.Binding> bindings) {
    setBindings = bindings;
  }

  private StoreReview storeReview;
  private DeferredSolveAccept deferredSolveAccept;
  private Jobs.Preview solvePreview;
  private Jobs.PreviewSide previewSide;
  private Registration previewOverlay;
  private boolean solveNeedsRerun;
  private boolean waitingJobQueued;

  private record Fetched(JobReport report, WorkspaceEdit edit, StoreReview store) {}

  private record PreviewResult(
      Fetched fetched,
      Jobs.Preview preview,
      org.assemblyengine.studio.view3d.View3dPane.ProposalSlices slices,
      boolean previewFailed) {}

  private static final Pattern JOB_ID = Pattern.compile("[0-9a-f]{64}");
  private static final int JOB_WAIT_SECONDS = 120;
  private static final int DISCARD_WAIT_SECONDS = 30;
  // The first characters of a job's id that the status bar and the pane name it by.
  private static final int SHORT_JOB = 12;
  static final String NO_PROPOSAL =
      "Nothing is waiting for review. Save a checkpoint to compare your own edits.";
  static final String SAVE_FIRST =
      "Save the open files first. A checkpoint copies the files on disk.";
  private static final int REFRESH_DELAY_MILLIS = 300;
  private static final int CELLS_WAIT_SECONDS = 30;
  // The most the Engine takes of a region, on each axis.
  private static final long REGION_LIMIT = 30_000_000L;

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
  private final ExecutorService worker =
      Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "studio-proposal");
        thread.setDaemon(true);
        return thread;
      });
  private final Timer refreshTimer;
  private CellsSource cells = this::liveCells;
  private Confirmation confirmation = this::askReject;
  private Consumer<String> notice = text -> showNotice("Restore finished", text);
  private JobClient jobs;
  private JobChoice jobChoice = this::askJob;
  private Runnable unsubscribeProgress = () -> {};
  private volatile String lastJob = "";
  private final JobPreviews previews;
  private boolean previewing;

  // The live source remembers the compile it last asked for, so a refresh that finds the compile
  // unchanged asks the Engine for nothing.
  private String askedCompile;
  private String askedPath;
  // Why a checkpoint keeps no cells, by its id, as found when it was made. Not kept across
  // restarts: a checkpoint read from disk only knows that it has none.
  private final Map<Long, Review.Unread> unreadCheckpoints =
      new java.util.concurrent.ConcurrentHashMap<>();
  private String parsedPath;
  private DesignCellsFile parsed;

  private Proposal proposal;
  private DesignHistory.Step lastAcceptance;
  private DesignHistory.Step reopenedAcceptance;
  private long draftCheckpoint;
  private Map<Path, Object> draftBoundaries = Map.of();
  private final LinkedHashSet<String> checkpointStores = new LinkedHashSet<>();
  private String failure;
  private boolean loaded;
  private boolean busy;
  private boolean publishingAgentFiles;
  private boolean closed;
  private boolean agentReserved;
  private AgentTurn agentTurn;
  private CompletableFuture<?> agentOperation;
  private java.util.function.Supplier<AgentHandoff> handoff = () -> AgentHandoff.NONE;
  private Consumer<String> agentReviewNotice = notice -> {};
  // Where the Agent pane hears what became of the agent's changes.
  private Consumer<String> agentOutcome = says -> {};
  private long generation;
  private Review review;
  private Review agentComparison;
  private final ReviewAddresses addresses;
  private final CheckpointCells checkpointCells;
  private List<AddressChanges.Change> addressChanges = List.of();
  private long addressRound;
  // The compile the last request for the review's address lines was made against. The list is
  // asked again when the engine binds a different one, so it fills when the engine's reply
  // arrives, whenever that is and whether or not Review is on screen.
  private Optional<String> addressesAskedAt = Optional.empty();
  // Keeps made while the engine was still answering what changed by address, by the round of the
  // request they wait for. The answer belongs to each of them, so an Undo of one shows the list it
  // would have shown had the answer come first. Later decisions do not replace earlier ones.
  private final Map<Long, List<DesignHistory.Step>> keptAwaitingAddresses =
      new java.util.HashMap<>();
  // How many answers arrived while a decision had closed Review and not yet saved its list.
  private int answersWhileClosing;

  private record SavedReview(long checkpoint, List<Review.FileDiff> files) {
    SavedReview(Review review) {
      this(review.checkpoint(), review.files());
    }
  }

  private SavedReview addressFiles;
  private CompletableFuture<List<AddressChanges.Change>> savedAddressRequest;

  // The changes by address of each accept, so an accept that is undone lists them again.
  private final Map<DesignHistory.Step, List<AddressChanges.Change>> acceptedChanges =
      new java.util.WeakHashMap<>();

  private record AcceptedStanding(java.util.Set<String> elements, java.util.Set<String> pending) {}

  private final Map<DesignHistory.Step, AcceptedStanding> acceptedStanding =
      new java.util.WeakHashMap<>();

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
    previews = new JobPreviews(site.root());
    this.preferences = preferences;
    this.lsp = lsp;
    this.editor = editor;
    this.status = status;
    this.selection = selection;
    this.scene = scene;
    this.links = links;
    this.checkpointCells =
        new CheckpointCells(
            site.root(), context -> site.isDemo() ? null : links.openReviewEngine(context));
    this.addresses =
        new ReviewAddresses(
            ReviewAddresses.Source.of(lsp),
            !site.isDemo() && preferences != null,
            links::openReviewEngine);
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
    if (!site.isDemo() && preferences != null) {
      jobs = new JobClient(ServeChannel.over(lsp));
      try {
        // A running job's progress is how Studio learns its id, which the dialog suggests.
        unsubscribeProgress = jobs.subscribeProgress(p -> lastJob = p.job(), malformed -> {});
      } catch (RuntimeException unavailable) {
        // The service has nothing to subscribe to; the id is then typed.
      }
    }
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
    boolean selected =
        pane.isShowing()
            || (GraphicsEnvironment.isHeadless() && "review".equals(links.selectedTaskPane()));
    boolean compare = selected && pane.showingAgent() && !closed && !comparisonPaused;
    editor.reviewDiff(compare ? pane.proposalFiles.diff() : null);
    pane.comparisonPaused(comparisonPaused);
    refreshComparisonActions();
    scene.compare(
        compare ? agentComparison : null,
        addressChanges,
        pane.proposalFiles.addresses().selected());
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
    if (showingSolveConfirmation && observedAt - acceptedAtNanos >= 0) clearSolveConfirmation();
    if (reviewSet != null && !previewing && observedAt - reviewSet.started() >= 0) {
      setNeedsRerun = true;
      noteSetChanged();
    }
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
    worker.execute(() -> {
      Proposal opened = null;
      String problem = null;
      try {
        opened = Proposal.open(root, site.root());
      } catch (IOException | RuntimeException e) {
        problem = "Checkpoints are unavailable: " + e.getMessage();
      }
      var result = opened;
      var reason = problem;
      var files = DemoSite.Listing.none();
      if (result != null && result.recovered().isPresent()) {
        try {
          files = site.discoverDesignFiles();
        } catch (RuntimeException unreadable) {
          // The tree catches up at the next refresh of the site's files.
        }
      }
      var discovered = files;
      SwingUtilities.invokeLater(() -> {
        if (closed) return;
        opened(result, reason, discovered);
        whenOpened.run();
      });
    });
  }

  private void opened(Proposal result, String reason, DemoSite.Listing files) {
    proposal = result;
    if (isOpen()) checkpointCells.open();
    updateCheckpointStores();
    failure = reason;
    loaded = true;
    if (result != null && result.closedStaleReview())
      status.message(
          "This site's files changed outside Studio; earlier reviews for it were closed.");
    if (result != null && result.recovered().isPresent())
      recovered(result.recovered().get(), files);
    if (isOpen() && pane.isShowing()) refreshSoon();
    else showIdleReview();
    links.changed();
  }

  /// A restore the last run of Studio did not finish was finished now. Saying so once, here, is the
  /// only time the person hears of it.
  private void recovered(Restoration done, DemoSite.Listing files) {
    var text =
        "Studio finished a restore that was cut short. It wrote "
            + count(done.written().size(), "file")
            + " and deleted "
            + count(done.deleted().size(), "file")
            + " to put the proposal's checkpoint back. The proposal is closed.";
    status.message("Finished a restore that was cut short.");
    links.sitePublished(files);
    editor.syncAfterRestore(paths(done.written()), paths(done.deleted()), failures -> {});
    notice.accept(text);
  }

  private void showNotice(String title, String text) {
    if (GraphicsEnvironment.isHeadless()) return;
    SwingUtilities.invokeLater(
        () -> Messages.inform(SwingUtilities.getWindowAncestor(pane), title, text));
  }

  /// Whether a proposal is open.
  boolean isOpen() {
    return storeReview != null || reviewSet != null || proposal != null && proposal.isOpen();
  }

  /// Whether a step is running or a solve acceptance is waiting for a file operation.
  boolean busy() {
    return busy || previewing || solveAcceptanceDeferred();
  }

  boolean solveAcceptanceDeferred() {
    return deferredSolveAccept != null;
  }

  /// The proposal, or null while it is being opened or when the site has none.
  Proposal proposal() {
    return proposal;
  }

  /// The review last shown, or null.
  Review review() {
    return review;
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
        storeReview.origin().component(), "show solve preview", () -> preview.shown().accept(side));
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
      return isOpen() || storeReview != null || reviewSet != null
          ? "Decide the open review before recovering a checkpoint."
          : null;
    }
    // Cancel of a waiting accept answers only to the wait, whatever else is open.
    if (id.equals(CANCEL_ACCEPT) && !site.isDemo() && setupReason() == null)
      return solveAcceptanceDeferred() ? null : "No solve is waiting to be accepted.";
    var general = generalReason(id);
    if (general != null) return general;
    if (reviewSet != null)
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

  /// Why Accept cannot take the open review set, typed so Review states only what the builder has
  /// to do, and leaves waits and an out of date set to the button and the banner.
  record SetBlock(Kind kind, String text) {
    enum Kind {
      /// A step is running or the workspace is not ready; it passes without the builder.
      WAIT,
      /// The design changed after the run; the banner offers to solve again.
      OUT_OF_DATE,
      /// A design file of the set is open; the builder closes it.
      CLOSE_FILE
    }
  }

  /// Why Accept cannot take the open review set now, or null when it can or no set is open.
  SetBlock acceptBlock() {
    if (reviewSet == null) return null;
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
    boolean open = isOpen() || storeReview != null || reviewSet != null;
    if (!open) return NO_PROPOSAL;
    return switch (id) {
      case ACCEPT_CHANGE, REJECT_CHANGE -> {
        if (storeReview != null || reviewSet != null)
          yield "A solve is kept or rejected whole, with its companion files.";
        if (!pane.showingAgent())
          yield "This review is decided as a whole. Use Accept changes or Reject changes.";
        yield proposalReason(
            id.equals(ACCEPT_CHANGE) ? "proposal.accept-file" : "proposal.reject-file");
      }
      case REVEAL_CHANGE ->
          pane.addresses().selected() == null && pane.changeTree().selected().isEmpty()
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
    if (agentReserved && !id.equals(REVIEW) && !id.equals(REFRESH))
      return "Wait for the agent to finish. Studio is keeping the files from before its changes.";
    if (busy || previewing) return "Wait for the current proposal step to finish.";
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
    if (storeReview != null)
      return switch (id) {
        case REJECT, REVIEW -> null;
        case PREVIEW_JOB ->
            storeReview.offer().job().equals(lastJob)
                ? null
                : "Accept or discard the open job result first.";
        case ACCEPT ->
            designChangedAfterSolve(storeReview)
                ? DESIGN_CHANGED
                : solveNeedsRerun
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
          !open || !pane.showingAgent() || pane.proposalFiles.conflict() == null
              ? "No file has both your edits and the agent’s changes."
              : editorReason(false);
      case "proposal.accept-file", "proposal.reject-file" ->
          !open || !pane.showingAgent() || pane.proposalFiles.selectedFile() == null
              ? "Select a file that needs review."
              : conflicted()
                  ? RESOLVE_AGENT_CONFLICT
                  : editorReason(id.equals("proposal.accept-file"));
      case SEND_BACK ->
          !open
              ? NO_PROPOSAL
              : proposal.reopened()
                  ? "These changes are not in your files now. Keep them or undo them first."
                  : !proposal.agentProposal()
                      ? "Only changes from the agent can be sent back."
                      : null;
      case ACCEPT, REJECT ->
          !open
              ? NO_PROPOSAL
              : pane.showingAgent() && pane.proposalFiles.pending().isEmpty()
                  ? "Wait for the changed files to appear."
                  : conflicted() ? RESOLVE_AGENT_CONFLICT : editorReason(id.equals(ACCEPT));
      case UNDO_ACCEPT ->
          open
              ? "A proposal is open, so there is no accept to undo."
              : lastAcceptance != null
                  ? editor.historyReason(lastAcceptance, false)
                  : proposal.canUndoAccept() ? null : "There is no accept to undo.";
      default -> "This action is unavailable in this workspace.";
    };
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
    if (storeReview != null) return "Accept or discard the open job result first.";
    if (reviewSet != null) return "Accept or reject the open solves first.";
    if (agentReserved) return "Wait for the current agent turn to finish.";
    if (busy || previewing) return "Wait for the current proposal step to finish.";
    if (isOpen() && !proposal.agentProposal()) return "Decide the changes in Review first.";
    return editorReason(true);
  }

  /// Whether an agent turn may be writing the site's files, from the checkpoint it reserves until
  /// its files are published to Review, which then reports any conflict with open edits.
  boolean agentOwnsDisk() {
    return agentReserved || publishingAgentFiles && isOpen();
  }

  boolean agentTaskSelected() {
    return "agent".equals(links.selectedTaskPane());
  }

  /// Reserves the proposal checkpoint before the agent may write. All disk work finishes before the
  /// returned future resolves, on the event thread.
  CompletableFuture<AgentTurn> prepareAgentTurn() {
    var why = agentTurnUnavailableReason();
    if (why != null) return CompletableFuture.failedFuture(new IllegalStateException(why));
    agentReserved = true;
    var boundaries = editor.historyBoundaries();
    return agentBackground(
            () -> {
              if (proposal.isOpen())
                return new AgentTurn(proposal.checkpoint().orElseThrow().id(), false);
              var found = cellsPath();
              var made = proposal.startAgentTurn(found.path());
              keptCells(made.id(), found);
              return new AgentTurn(made.id(), true);
            },
            turn -> {
              agentTurn = turn;
              if (turn.created()) markDraft(turn.checkpoint(), boundaries);
            },
            false)
        .thenCompose(turn ->
            turn.created()
                ? addresses
                    .captureAgent(turn.checkpoint(), () -> !editor.dirty())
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
    if (!agentReserved || turn == null || turn != agentTurn || agentOperation != null)
      return CompletableFuture.failedFuture(
          new IllegalStateException("This agent turn does not own the proposal checkpoint."));
    return agentBackground(
            () -> finishAgentCheckpoint(turn),
            finished -> publishFinishedTurn(turn, finished, openComparison),
            true)
        .thenApply(FinishedTurn::message);
  }

  private FinishedTurn finishAgentCheckpoint(AgentTurn turn)
      throws IOException, InterruptedException {
    if (proposal.checkpoint().orElseThrow().id() != turn.checkpoint())
      throw new IllegalStateException("The agent turn's proposal checkpoint changed.");
    if (proposal.hasChanges()) {
      var now = cellsFile();
      // The first comparison can use a cached compile. Do not present it as current
      // until clean editor overlays have adopted the files and the engine checks them.
      var made = review(now, "Checking the proposed files…");
      return new FinishedTurn(made, site.discoverDesignFiles(), "Proposal ready for review.");
    }
    if (turn.created()) {
      proposal.discardUnchanged();
      return new FinishedTurn(
          null, DemoSite.Listing.none(), "No design file changes from this turn.");
    }
    return new FinishedTurn(
        null,
        DemoSite.Listing.none(),
        "No new design file changes. The existing proposal stays open.");
  }

  private void publishFinishedTurn(
      AgentTurn turn, FinishedTurn finished, BooleanSupplier openComparison) {
    if (finished.review() != null) {
      boolean openNow = openComparison.getAsBoolean();
      if (openNow) rememberReviewReturn();
      publishingAgentFiles = true;
      editor.adoptProposed(
          finished.review().files(),
          () -> {
            // The hand-over ends whether or not this review is still open.
            publishingAgentFiles = false;
            if (closed || !isOpen()) return;
            links.sitePublished(finished.files());
            refreshSoon();
            if (review != null) loadAddresses(review);
          });
      show(finished.review());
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
    if (review == null && !agentReserved && isOpen() && proposal.agentReview()) {
      agentReviewNotice.accept("Agent edits are ready to review.");
      return;
    }
    int pending =
        review == null || proposal == null || !proposal.agentReview()
            ? 0
            : pane.showingAgent() ? pane.proposalFiles.pending().size() : review.files().size();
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

  private <T> CompletableFuture<T> agentBackground(
      IoWork<T> work, Consumer<T> done, boolean finishing) {
    var future = new CompletableFuture<T>();
    agentOperation = future;
    busy = true;
    generation++;
    refreshTimer.stop();
    present(pane::refreshActions);
    present(links::changed);
    try {
      worker.execute(() -> {
        T result = null;
        Throwable problem = null;
        try {
          result = work.run();
        } catch (IOException | RuntimeException e) {
          problem = e;
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          problem = e;
        }
        var value = result;
        var failed = problem;
        SwingUtilities.invokeLater(() -> {
          if (closed) return;
          busy = false;
          agentOperation = null;
          if (finishing || failed != null) {
            agentReserved = false;
            agentTurn = null;
          }
          if (failed != null) {
            present(pane::refreshActions);
            present(links::changed);
            scheduleWaitingJob();
            future.completeExceptionally(failed);
            return;
          }
          // A completed checkpoint is not an agent failure if its Swing presentation fails.
          present(() -> done.accept(value));
          present(pane::refreshActions);
          present(links::changed);
          scheduleWaitingJob();
          future.complete(value);
        });
      });
    } catch (RuntimeException failed) {
      busy = false;
      agentOperation = null;
      agentReserved = false;
      agentTurn = null;
      present(pane::refreshActions);
      present(links::changed);
      future.completeExceptionally(failed);
    }
    return future;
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
    if (reviewSet != null) runSetCommand(id);
    else if (storeReview != null) runStoreCommand(id);
    else runProposalCommand(id);
  }

  private void runSetCommand(String id) {
    switch (id) {
      case REVIEW -> showReviewTab(true);
      case ACCEPT -> acceptSet();
      case REJECT -> declineSet("Solves rejected. No files changed.");
      default -> {}
    }
  }

  private void runStoreCommand(String id) {
    switch (id) {
      case REVIEW, PREVIEW_JOB -> showReviewTab(true);
      case ACCEPT -> acceptStore(editor.designEditGeneration());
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
      case "proposal.accept-file", "proposal.reject-file" ->
          decideFiles(id.equals("proposal.accept-file"), false);
      case "proposal.open-conflicting-file" -> {
        var path = pane.proposalFiles.conflict();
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
        checkpointCells.retry();
        refresh();
      }
      case REVIEW_FILES -> showReviewFiles();
      case ACCEPT -> {
        if (reopenedAcceptance != null) accept();
        else if (pane.showingAgent()) decideFiles(true, true);
        else accept();
      }
      case SEND_BACK -> sendBack();
      case REJECT -> {
        if (reopenedAcceptance != null) reject();
        else if (pane.showingAgent()) decideFiles(false, true);
        else reject();
      }
      case UNDO_ACCEPT -> undoAccept();
      default -> throw new IllegalArgumentException("Not a proposal command: " + id);
    }
  }

  private void saveReviewCheckpoint() {
    var boundaries = editor.historyBoundaries();
    background(
        () -> {
          var found = cellsPath();
          proposal.saveCheckpoint(found.path());
          keptCells(proposal.nextNumber() - 1, found);
          return proposal.nextNumber() - 1;
        },
        idSaved -> {
          markDraft(idSaved, boundaries);
          addresses.capture(idSaved);
          showIdleReview();
          status.message("Checkpoint " + idSaved + " saved.");
        });
  }

  private void openCheckpointReview() {
    if (!isOpen() && proposal.manualCheckpoint())
      background(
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
    checkpointCells.open();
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
    lastJob = jobId;
    var why = unavailableReason(PREVIEW_JOB);
    if (why == null) {
      previewJob(jobId);
      return;
    }
    var source = previews.origin(jobId, lsp.connectionGeneration());
    String title = source == null ? "The job result" : source.source().title();
    // A solve Review can no longer accept says "Solve again", so the new result takes its place.
    if (storeReview != null && solveNeedsRerun && !busy && !previewing) {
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
      if (waiting != null && unavailableReason(PREVIEW_JOB) == null) previewJob(waiting);
    });
  }

  /// Takes the normal S8 checkpoint before previewing a module's validated local edit. The edit
  /// remains a proposal until the reviewer explicitly accepts or rejects it; the normal undo accept
  /// command reopens the same checkpoint.
  void reviewExtension(
      Proposal.NamedSource source,
      WorkspaceEdit edit,
      BooleanSupplier active,
      Consumer<WorkspaceEditApplier.Outcome> done) {
    if (!SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Proposals must be requested on the event thread.");
    var why = unavailableReason(SAVE_CHECKPOINT);
    if (why != null) {
      done.accept(new WorkspaceEditApplier.Refused(why));
      return;
    }
    previewing = true;
    var boundaries = editor.historyBoundaries();
    background(
        () -> {
          var found = cellsPath();
          keptCells(proposal.startNamed(found.path(), source).id(), found);
          return found.note();
        },
        note -> {
          markDraft(proposal.checkpoint().orElseThrow().id(), boundaries);
          addresses.capture(proposal.checkpoint().orElseThrow().id());
          if (!active.getAsBoolean()) {
            abandonExtension("The extension closed before its proposal was previewed.", done);
            return;
          }
          rememberReviewReturn();
          editor.applyReviewEdit(
              edit,
              outcome -> {
                if (outcome instanceof WorkspaceEditApplier.Refused refused) {
                  abandonExtension(refused.message(), done);
                  return;
                }
                if (!active.getAsBoolean()) {
                  abandonExtension("The extension closed before its proposal was ready.", done);
                  return;
                }
                editor.saveAll(saved -> {
                  if (saved.error() != null
                      || saved.result() != StudioDocument.SaveResult.SAVED
                      || saved.completion() != EditorPanel.SaveCompletion.COMPLETE) {
                    abandonExtension(
                        "The preview's changed files could not be saved"
                            + (saved.error() == null ? "." : ": " + saved.error().getMessage()),
                        done);
                    return;
                  }
                  background(
                      site::discoverDesignFiles,
                      files -> {
                        previewing = false;
                        review = null;
                        links.sitePublished(files);
                        showReviewTab(true);
                        status.message(
                            "Review "
                                + source.title()
                                + ". Accept keeps these local changes; "
                                + "Reject restores the checkpoint."
                                + note);
                        refresh();
                        done.accept(outcome);
                      },
                      problem -> {
                        previewing = false;
                        reviewProblem(
                            "The proposal is open, but Studio couldn’t refresh its files.",
                            problem.toString(),
                            "Retry",
                            REFRESH,
                            this::refresh);
                        refresh();
                        done.accept(outcome);
                      });
                });
              });
        },
        problem -> {
          previewing = false;
          done.accept(new WorkspaceEditApplier.Refused(problem.toString()));
        });
  }

  private void abandonExtension(String why, Consumer<WorkspaceEditApplier.Outcome> done) {
    background(
        proposal::reject,
        restored -> {
          previewing = false;
          closeReview();
          editor.syncAfterRestore(
              paths(restored.written()),
              paths(restored.deleted()),
              failures -> {
                var message = failures.isEmpty() ? why : why + " " + String.join("; ", failures);
                done.accept(new WorkspaceEditApplier.Refused(message));
              });
        },
        problem -> {
          previewing = false;
          reviewProblem(
              "Studio couldn’t restore the earlier files. The proposal remains open.",
              problem.toString(),
              "Reject",
              REJECT,
              () -> run(REJECT));
          done.accept(new WorkspaceEditApplier.Refused(why));
        });
  }

  /// Asks for the id of an earlier job, suggesting the latest one, and previews its result.
  private void previewJob() {
    var chosen = jobChoice.job(lastJob);
    if (chosen.isEmpty()) return;
    var id = chosen.get().strip();
    if (!JOB_ID.matcher(id).matches()) {
      status.message("A job's id is 64 lowercase hexadecimal digits.");
      return;
    }
    previewJob(id);
  }

  /// Nothing is installed until the builder accepts and every guard still holds.
  private void previewJob(String id) {
    lastJob = id;
    long connection = lsp.connectionGeneration();
    var origin = previews.origin(id, connection);
    var received = previews.received(id, connection);
    var preparation = previews.preparation(id, origin);
    background(
        () -> preparePreview(fetch(id, origin, received), preparation),
        prepared -> preview(prepared, connection, origin),
        problem -> {
          previews.decide(id, origin, "discarded");
          if (problem instanceof ServeError.Unknown) {
            reviewProblem(
                "The engine doesn’t have a result for job " + id.substring(0, SHORT_JOB) + ".",
                problem.toString(),
                "Review job result…",
                PREVIEW_JOB,
                this::previewJob);
          } else if (origin != null) {
            reviewProblem(
                "Studio couldn’t open this solve result. Solve again.",
                problem.toString(),
                null,
                null,
                null);
          } else {
            reviewProblem(
                "Studio couldn’t open the result for job " + id.substring(0, SHORT_JOB) + ".",
                problem.toString(),
                "Review job result…",
                PREVIEW_JOB,
                this::previewJob);
          }
        });
  }

  private static PreviewResult preparePreview(Fetched fetched, Callable<Jobs.Preview> prepare) {
    if (fetched.store() == null || prepare == null)
      return new PreviewResult(fetched, null, null, false);
    var result =
        ExtensionCalls.call(
            fetched.store().origin().component(), "prepare solve preview", prepare, () -> null);
    var slices =
        result == null
            ? null
            : new org.assemblyengine.studio.view3d.View3dPane.ProposalSlices(
                result.before(), result.proposed());
    return new PreviewResult(fetched, result, slices, result == null);
  }

  private JobClient jobClient() throws IOException {
    if (jobs == null)
      throw new IOException(
          "Studio is not connected to the engine. Open Engine settings to connect.");
    return jobs;
  }

  /// Gets the result and, when it has an edit, starts the proposal that previews it. Runs off the
  /// event thread.
  private Fetched fetch(String id, JobPreviews.Origin origin, Instant received)
      throws IOException, InterruptedException {
    JobClient.Result result;
    try {
      result = jobClient().result(id).get(JOB_WAIT_SECONDS, TimeUnit.SECONDS);
    } catch (ExecutionException | TimeoutException e) {
      var cause = e.getCause() == null ? e : e.getCause();
      if (cause instanceof org.assemblyengine.studio.serve.MalformedReply) result = null;
      else if (cause instanceof IOException io) throw io;
      else throw new IOException("The engine did not return the job result.", cause);
    }
    var at = received == null ? Instant.now() : received;
    if (result != null && result.edit().isEmpty()) {
      if (!result.job().equals(id))
        throw new IOException("The engine returned a different job's result.");
      return new Fetched(JobReport.of(result, at), null, null);
    }
    var request =
        new SolverOffer.Request(
            id,
            origin == null ? null : origin.component(),
            origin == null ? null : origin.binding(),
            result);
    var acceptance = new SolverAcceptance(site.root());
    var offer =
        acceptance.inspect(
            request,
            () -> origin != null && previews.origin(id, lsp.connectionGeneration()) == origin,
            proposal::checkpointRolledBack);
    var files = acceptance.preview(offer);
    return new Fetched(
        JobReport.of(result, at),
        result.edit().orElseThrow(),
        new StoreReview(request, offer, origin, files));
  }

  private void preview(PreviewResult prepared, long connection, JobPreviews.Origin origin) {
    var fetched = prepared.fetched();
    var report = fetched.report();
    if (connection != lsp.connectionGeneration()
        || previews.origin(report.job(), connection) != origin) {
      // The result can never open now; ending it lets its module solve again.
      previews.revokeData(report.job(), origin, "discarded");
      status.message("This solve was replaced or disconnected. Solve again.");
      return;
    }
    previews.received(report.job(), connection, report.received());
    if (fetched.store() != null && changesNothing(fetched.store().files())) {
      previews.decide(report.job(), origin, "discarded");
      background(
          () -> discard(report.job()),
          note -> status.message("Solved. Same result as before." + note));
      return;
    }
    var data = previews.reviewing(report.job(), fetched.edit());
    if (fetched.store() != null) {
      StudioDiagnostics.interaction(Interaction.SOLVE_REVIEW);
      storeReview = fetched.store();
      solveNeedsRerun = false;
      scene.clear();
      generation++;
      solvePreview = data == null ? null : prepared.preview();
      if (solvePreview != null) data.onPresentationEnd(decision -> clearSolvePreview());
      pane.showStore(
          reviewSource(storeReview.origin().source(), ReviewPane.Source.JOB),
          report,
          storeReview.offer(),
          storeReview.files(),
          solvePreview,
          prepared.previewFailed());
      showReviewTab(true);
      if (solvePreview != null) {
        showPreviewSide(Jobs.PreviewSide.PROPOSED);
        if (solvePreview != null) links.revealProposalOverlay(prepared.slices());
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
    if (reviewSet != null || !EditorPanel.SOLVE_ADMISSION_WAIT.equals(reason)) return false;
    if (!solveAcceptanceDeferred()) {
      noteWorkFocus();
      deferSolveAcceptance(editor.designEditGeneration());
    }
    return true;
  }

  private void deferSolveAcceptance(long designGeneration) {
    deferredSolveAccept = new DeferredSolveAccept(storeReview, designGeneration);
    pane.solveAcceptanceButton(CANCEL_ACCEPT, "Cancel accept");
    showSolveAcceptanceProgress(EditorPanel.SOLVE_ADMISSION_WAIT);
    refreshActions();
    links.changed();
    // The check might have finished between the original refusal and queuing the press.
    SwingUtilities.invokeLater(this::resumeSolveAcceptance);
  }

  private void clearDeferredSolveAcceptance() {
    deferredSolveAccept = null;
    pane.solveAcceptanceButton(ACCEPT, "Accept");
    status.setSolveConfirmation(null);
  }

  private void resumeSolveAcceptance() {
    var waiting = deferredSolveAccept;
    if (closed || waiting == null || editor.solverAcceptanceReason() != null) return;
    clearDeferredSolveAcceptance();
    var review = waiting.review();
    String problem = null;
    if (review != storeReview || !currentOwner(review))
      problem = "This solve was replaced or disconnected. Solve again.";
    else if (waiting.designGeneration() != editor.designEditGeneration())
      problem = "This proposal is out of date: the design changed. Solve again.";
    if (problem != null) {
      solveNeedsRerun = true;
      previews.revokeData(review.offer().job(), review.origin(), "discarded");
      status.problem(REVIEW_PROBLEM, problem, null, null, null);
      refreshActions();
      links.changed();
      return;
    }
    acceptStore(waiting.designGeneration());
  }

  private void showSolveAcceptanceProgress(String message) {
    status.clearProblem(REVIEW_PROBLEM);
    status.message(null);
    var progress = Ui.small(message, "text-secondary");
    progress.setName("solveAcceptanceProgress");
    status.setSolveConfirmation(progress);
  }

  private void acceptStore(long designGeneration) {
    var review = storeReview;
    var offer = review.offer();
    previewing = true;
    showSolveAcceptanceProgress("Saving solve files.");
    pane.solveAcceptanceButton(ACCEPT, "Saving");
    editor.acceptSolver(
        review.request(),
        solverHost(() -> currentOwner(review)),
        (accepted, problem) -> {
          if (closed) return;
          pane.solveAcceptanceButton(ACCEPT, "Accept");
          if (problem != null) {
            previewing = false;
            if (problem.details() == null
                && EditorPanel.SOLVE_ADMISSION_WAIT.equals(problem.message())) {
              deferSolveAcceptance(designGeneration);
              return;
            }
            status.setSolveConfirmation(null);
            if (problem.details() == null) status.message(problem.message());
            else {
              solveNeedsRerun = true;
              previews.revokeData(offer.job(), review.origin(), "discarded");
              reviewProblem(problem.message(), problem.details(), null, null, null);
            }
            pane.refreshActions();
            links.changed();
            return;
          }
          rememberAcceptance(proposal.keepAcceptedSolve(), List.of(accepted.design()));
          var decision = lastAcceptance;
          previews.decide(offer.job(), review.origin(), "accepted");
          storeReview = null;
          previewing = false;
          closeReview();
          showSolveConfirmation();
          links.changed();
          // Discard is engine housekeeping. It must not delay or decide a local accept.
          discardJob(offer.job())
              .whenComplete((ignored, failure) -> {
                if (failure == null) return;
                SwingUtilities.invokeLater(() -> {
                  if (!closed && !isOpen() && lastAcceptance == decision && proposal.canUndoSolve())
                    status.message(discardFailure(offer.job(), failure).strip());
                });
              });
        });
    pane.refreshActions();
    links.changed();
  }

  /// The host an acceptance reports its checkpoints to, for one solve or a review set.
  private SolverAcceptance.Host solverHost(BooleanSupplier current) {
    return new SolverAcceptance.Host() {
      public SolverAcceptance.Buffer buffer(Path path) {
        return editor
            .editBuffer(path)
            .map(b -> new SolverAcceptance.Buffer(b.text(), b.version()))
            .orElse(null);
      }

      public String checkpoint() throws IOException {
        return proposal.checkpointBeforeSolve();
      }

      public void checkpointRolledBack(String before) throws IOException {
        proposal.checkpointRolledBack(before);
      }

      public boolean current() {
        return current.getAsBoolean();
      }

      public void checkpointAccepted(List<SolverOffer> accepted) throws IOException {
        proposal.checkpointAcceptedSolve(accepted);
      }
    };
  }

  // ---- a review set ----

  /// Why Solve everything out of date cannot run now, or null when it can.
  String solveOutOfDateReason(boolean engineReady) {
    if (site.isDemo()) return "Solving requires a local site. The demo changes no files.";
    if (!engineReady && staleRunner == null) return "The engine is not ready.";
    var setup = setupReason();
    if (setup != null) return setup;
    if (staleRun != null) return "Studio is solving everything out of date.";
    if (reviewSet != null && !setNeedsRerun) return "Accept or reject the open solves first.";
    if (storeReview != null) return "Accept or discard the open job result first.";
    if (agentReserved) return "Wait for the current agent turn to finish.";
    if (busy || previewing) return "Wait for the current proposal step to finish.";
    if (proposal.isOpen()) return "Decide the changes in Review first.";
    // The engine solves the saved design files.
    return editorReason(true);
  }

  /// Runs `ae solve --stale` and opens its review set. A set that can no longer be accepted is
  /// replaced; nothing is written until Accept.
  void solveOutOfDate(org.assemblyengine.studio.cli.Invocation invocation) {
    var why = solveOutOfDateReason(invocation != null);
    if (why != null) {
      status.message(why);
      return;
    }
    if (reviewSet != null) {
      reviewSet = null;
      closeReview();
    }
    var run = new StaleSolve();
    staleRun = run;
    long designGeneration = editor.designEditGeneration();
    long started = System.nanoTime();
    solveStarted();
    status.message("Checking what is out of date.");
    background(
        () ->
            prepareSet(
                run,
                staleRunner != null
                    ? staleRunner.apply(invocation)
                    : run.run(
                        invocation,
                        progress -> {
                          if (staleRun == run) status.message(progressText(progress));
                        })),
        prepared -> {
          staleRun = null;
          // Cancel can come after the command ended, while its results are matched to elements.
          // It still holds: the set does not open, and every job of it had finished.
          showSet(
              run.cancelled() && prepared.outcome() instanceof StaleSolveEvents.ReviewSet set
                  ? new PreparedSet(new StaleSolveEvents.Cancelled(set.jobs(), true), List.of())
                  : prepared,
              designGeneration,
              started);
        },
        problem -> {
          staleRun = null;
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
    return staleRun != null;
  }

  /// Stops a running solve of everything out of date, from Cancel solve or when the workspace
  /// closes. The run then ends as [StaleSolveEvents.Cancelled] and offers nothing.
  void cancelStaleSolve() {
    var run = staleRun;
    if (run == null) return;
    if (!closed) status.message("Cancelling the solve.");
    run.cancel();
  }

  /// Where the run is, from its events. The run does not say how many elements it will solve before
  /// it ends, so only the element and its place so far are given.
  static String progressText(StaleSolveEvents.Progress progress) {
    var text = "Solving " + progress.element() + " (element " + progress.job() + ")";
    if (progress.done() >= 0 && progress.total() > 0)
      return text + ". " + progress.done() + " of " + progress.total() + " done.";
    return text + ".";
  }

  /// Binds each result to its element and reads what accepting it would save. Runs off the event
  /// thread. Every offer is checked as it would be on Accept, so a set Studio could never accept
  /// does not open.
  private PreparedSet prepareSet(StaleSolve run, StaleSolveEvents.Outcome outcome)
      throws IOException, InterruptedException {
    if (!(outcome instanceof StaleSolveEvents.ReviewSet set) || set.jobs().isEmpty())
      return new PreparedSet(outcome, List.of());
    var acceptance = new SolverAcceptance(site.root());
    var members = new ArrayList<SetMember>();
    var received = Instant.now();
    for (var job : set.jobs()) {
      // Matching asks the engine once per element; a cancel stops it here rather than at the end.
      if (run.cancelled()) return new PreparedSet(outcome, List.of());
      var result = job.result().orElseThrow();
      var bound = setBindings != null ? setBindings.apply(job.element()) : binding(job.element());
      var request = new SolverOffer.Request(job.id(), job.component(), bound, result);
      var offer = acceptance.inspect(request, () -> true, proposal::checkpointRolledBack);
      members.add(
          new SetMember(
              job, request, offer, acceptance.preview(offer), JobReport.of(result, received)));
    }
    return new PreparedSet(outcome, members);
  }

  /// The element's design file and solved members as the engine has them now, read apart from the
  /// result, so a result cannot name its own destination.
  private JobClient.Binding binding(String element) throws IOException, InterruptedException {
    if (jobs == null)
      throw new IOException(
          "Studio is not connected to the engine. Open Engine settings to connect.");
    var declared =
        lsp.elements().stream()
            .filter(e -> e.name().equals(element))
            .findFirst()
            .orElseThrow(() -> new IOException("The design has no element " + element + " now."));
    try {
      var members =
          new org.assemblyengine.studio.serve.WorkspaceClient(ServeChannel.over(lsp))
              .members(
                  declared.path(),
                  new WorkspaceEdit.Position(declared.first(), declared.firstCharacter()))
              .get(JOB_WAIT_SECONDS, TimeUnit.SECONDS);
      return new JobClient.Binding(
          declared.path(), members.element().name(), members.solved().keySet());
    } catch (ExecutionException | TimeoutException e) {
      throw new IOException("The engine did not describe " + element + ".", e);
    }
  }

  private void showSet(PreparedSet prepared, long designGeneration, long started) {
    switch (prepared.outcome()) {
      case StaleSolveEvents.ReviewSet set when set.jobs().isEmpty() ->
          status.message("Nothing is out of date. No files changed.");
      case StaleSolveEvents.ReviewSet set -> {
        StudioDiagnostics.interaction(Interaction.SOLVE_REVIEW);
        reviewSet = new ReviewSet(prepared.members(), designGeneration, started);
        setNeedsRerun = false;
        scene.clear();
        generation++;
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
    var set = reviewSet;
    if (setNeedsRerun || editor.designEditGeneration() != set.designGeneration())
      return new SetBlock(SetBlock.Kind.OUT_OF_DATE, SET_CHANGED);
    for (var member : set.members()) {
      var design = member.offer().design();
      // A solve made by the command line was made from the saved file, so its offer names no open
      // document version.
      if (editor.hasTab(design) || editor.openVersion(design) != null)
        return new SetBlock(
            SetBlock.Kind.CLOSE_FILE,
            "Close " + design + " to accept. These solves were made from the saved file.");
    }
    var why = editor.solverAcceptanceReason();
    return why == null ? null : new SetBlock(SetBlock.Kind.WAIT, why);
  }

  private void acceptSet() {
    var set = reviewSet;
    previewing = true;
    showSolveAcceptanceProgress("Saving solve files.");
    pane.solveAcceptanceButton(ACCEPT, "Saving");
    editor.acceptSolvers(
        set.members().stream().map(SetMember::request).toList(),
        solverHost(() -> reviewSet == set && !setNeedsRerun),
        (accepted, problem) -> {
          if (closed) return;
          pane.solveAcceptanceButton(ACCEPT, "Accept");
          previewing = false;
          if (problem != null) {
            status.setSolveConfirmation(null);
            if (problem.details() == null) status.message(problem.message());
            else {
              setNeedsRerun = true;
              pane.solveOutOfDate(problem.message());
              reviewProblem(problem.message(), problem.details(), null, null, null);
            }
            refreshActions();
            links.changed();
            return;
          }
          rememberAcceptance(
              proposal.keepAcceptedSolve(),
              accepted.stream().map(SolverOffer::design).distinct().toList());
          reviewSet = null;
          closeReview();
          showSolveConfirmation();
          links.changed();
        });
    pane.refreshActions();
    links.changed();
  }

  private void declineSet(String outcome) {
    reviewSet = null;
    setNeedsRerun = false;
    closeReview();
    status.message(outcome);
    links.changed();
  }

  /// A design edit after the run means the set no longer matches the design, so Review says so at
  /// once and offers to solve again, as a single solve's Review does.
  private void noteSetChanged() {
    var set = reviewSet;
    if (set == null || previewing) return;
    if (!setNeedsRerun && editor.designEditGeneration() == set.designGeneration()) return;
    setNeedsRerun = true;
    pane.solveOutOfDate(SET_CHANGED);
    refreshActions();
    links.changed();
  }

  void fileOperationsChanged() {
    if (closed) return;
    noteSetChanged();
    if (showingSolveConfirmation && acceptedDesignGeneration != editor.designEditGeneration())
      clearSolveConfirmation();
    noteDesignChangedAfterSolve();
    refreshActions();
    if (solveAcceptanceDeferred() && editor.solverAcceptanceReason() == null)
      SwingUtilities.invokeLater(this::resumeSolveAcceptance);
    scheduleWaitingJob();
  }

  static final String DESIGN_CHANGED = "The design changed after this solve. Solve again.";

  /// Whether the open solve's design file is no longer at the version the solve was made from, as
  /// Accept checks first: an edit, a close or a reopen since, which no later step undoes.
  private boolean designChangedAfterSolve(StoreReview review) {
    var offer = review.offer();
    return !java.util.Objects.equals(editor.openVersion(offer.design()), offer.version());
  }

  /// A solve whose design changed after it can never be accepted, so Review says so as soon as it
  /// does, not once Accept is pressed. The result's preview ends, as a refused Accept ends it, so
  /// Solve can run again and its result takes this one's place.
  private void noteDesignChangedAfterSolve() {
    var review = storeReview;
    if (review == null
        || previewing
        || solveAcceptanceDeferred()
        || !designChangedAfterSolve(review)) return;
    pane.solveOutOfDate(DESIGN_CHANGED);
    if (solveNeedsRerun) return;
    solveNeedsRerun = true;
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

  private boolean currentOwner(StoreReview r) {
    return previews.origin(r.offer().job(), lsp.connectionGeneration()) == r.origin();
  }

  private void declineStore() {
    declineStore("Job result rejected. No files changed.");
  }

  private void declineStore(String outcome) {
    if (solveAcceptanceDeferred()) clearDeferredSolveAcceptance();
    var review = storeReview;
    var offer = review.offer();
    if (!currentOwner(review)) {
      previews.revokeData(offer.job(), review.origin(), "discarded");
      storeReview = null;
      closeReview();
      status.message("This solve was replaced or disconnected. No files changed.");
      return;
    }
    background(
        () -> {
          jobClient().discard(offer.job()).join();
          return true;
        },
        discarded -> {
          previews.decide(offer.job(), review.origin(), "rejected");
          storeReview = null;
          closeReview();
          status.message(outcome);
        });
  }

  private void accept() {
    if (reopenedAcceptance != null) {
      editor
          .replayHistory(reopenedAcceptance, true)
          .thenAccept(refusal -> refusal.ifPresent(status::message));
      return;
    }
    boolean agent = proposal.agentReview();
    background(
        () -> proposal.acceptForHistory(cellsPath().path()),
        kept -> {
          rememberAcceptance(kept, List.of());
          closeReview();
          decided(agent, "Changes kept.");
        });
  }

  /// Tells the Engine the job is applied, so it removes the job's directory. Says in words,
  /// starting with a space, how that went.
  private String discard(String job) {
    try {
      discardJob(job).get();
      return "";
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return " The engine was not asked to discard job " + job.substring(0, SHORT_JOB) + ".";
    } catch (ExecutionException e) {
      return discardFailure(job, e);
    }
  }

  private CompletableFuture<Void> discardJob(String job) {
    try {
      return jobClient().discard(job).orTimeout(DISCARD_WAIT_SECONDS, TimeUnit.SECONDS);
    } catch (IOException | RuntimeException e) {
      return CompletableFuture.failedFuture(e);
    }
  }

  private static String discardFailure(String job, Throwable failure) {
    var cause = failure.getCause() == null ? failure : failure.getCause();
    return " The engine did not discard job "
        + job.substring(0, SHORT_JOB)
        + ": "
        + words(cause)
        + ". The accept stands, and the job's directory stays until the session ends.";
  }

  /// What a failure says, without a final period, for a sentence that goes on.
  private static String words(Throwable cause) {
    var text =
        (cause.getMessage() == null ? cause.toString() : cause.getMessage())
            .replace("ae serve", "the engine");
    return text.endsWith(".") ? text.substring(0, text.length() - 1) : text;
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
    background(
        () -> proposal.sendBack(List.of(message)),
        kept -> {
          pane.clearComment();
          status.message("Saved " + count(kept.size(), "comment") + " for the agent.");
          refresh();
          if ("review".equals(links.selectedTaskPane())) links.focusPane("agent");
          conversation.handOff(kept.getFirst().proposal().orElseThrow(), kept);
        });
  }

  private void decideFiles(boolean keep, boolean all) {
    var scope = all ? pane.proposalFiles.pending() : List.of(pane.proposalFiles.selectedFile());
    if (scope.isEmpty()) return;
    if (!keep && !confirmFileRestore(scope)) return;
    long savedNumber = keep ? 0 : proposal.nextNumber();
    boolean agent = proposal.agentReview();
    background(
        () -> {
          var restored = proposal.decide(scope, keep, all);
          return new FileDecision(
              restored, keep && !proposal.isOpen() ? proposal.keepAcceptedProposal() : null);
        },
        decision -> {
          if (keep) finishKeptFiles(decision.acceptance());
          else syncRestoredFiles(decision.restoration());
          var named = scope.size() == 1 ? scope.getFirst().path() : count(scope.size(), "file");
          if (keep) decided(agent, all ? "Changes kept." : "Kept " + named + ".");
          else
            decided(
                agent,
                (all ? "Changes undone. " : "Undid the agent’s changes to " + named + ". ")
                    + "The agent’s version is saved as checkpoint "
                    + savedNumber
                    + ".",
                savedNumber);
        });
  }

  private boolean confirmFileRestore(List<Review.FileDiff> files) {
    var written = new ArrayList<String>();
    var deleted = new ArrayList<String>();
    for (var file : files)
      (file.kind() == FileChange.Kind.ADDED ? deleted : written).add(file.path());
    var dirty =
        editor.dirtyFiles().stream()
            .filter(p -> written.contains(p.toString()) || deleted.contains(p.toString()))
            .toList();
    return confirmation.reject(new Restoration(written, deleted), dirty);
  }

  private void finishKeptFiles(Proposal.Acceptance acceptance) {
    if (isOpen()) {
      refresh();
      return;
    }
    if (acceptance != null) rememberAcceptance(acceptance, List.of());
    closeReview();
  }

  private void syncRestoredFiles(Restoration done) {
    previewing = true;
    editor.syncAfterRestore(
        paths(done.written()),
        paths(done.deleted()),
        errors -> {
          previewing = false;
          if (!isOpen()) closeReview();
          if (!errors.isEmpty()) status.message(String.join("; ", errors));
          background(
              site::discoverDesignFiles,
              files -> {
                links.sitePublished(files);
                if (isOpen()) refresh();
              });
        });
  }

  private record FileDecision(Restoration restoration, Proposal.Acceptance acceptance) {}

  private void reject() {
    background(proposal::pendingReject, this::confirmReject);
  }

  private void confirmReject(Restoration plan) {
    boolean agent = proposal.agentReview();
    long savedNumber = proposal.nextNumber();
    var affected = new ArrayList<Path>();
    for (var path : paths(plan.written())) affected.add(path);
    for (var path : paths(plan.deleted())) affected.add(path);
    var unsaved = editor.dirtyFiles().stream().filter(affected::contains).toList();
    boolean nothing = plan.empty();
    if (!nothing && !confirmation.reject(plan, unsaved)) {
      status.message("The proposal is kept.");
      return;
    }
    background(
        () -> {
          if (!proposal.pendingReject().equals(plan))
            throw new IOException("The files to restore have changed. Review them again.");
          var done = proposal.reject();
          var files = DemoSite.Listing.none();
          try {
            files = site.discoverDesignFiles();
          } catch (RuntimeException unreadable) {
            // The tree catches up at the next refresh of the site's files.
          }
          return new Object[] {done, files};
        },
        result -> {
          var files = (DemoSite.Listing) result[1];
          var done = (Restoration) result[0];
          boolean letGo = reopenedAcceptance != null;
          if (letGo) {
            editor.dropHistory(reopenedAcceptance);
            forgetAcceptance(reopenedAcceptance);
            reopenedAcceptance = null;
          }
          decided(
              agent,
              agent
                  ? letGo
                      ? "Changes undone. Your files are as they were before the agent turn."
                      : "Changes undone. "
                          + count(done.written().size(), "file")
                          + " put back, "
                          + count(done.deleted().size(), "file")
                          + " removed. The agent’s version is saved as checkpoint "
                          + savedNumber
                          + "."
                  : "Proposal rejected. "
                      + count(done.written().size(), "file")
                      + " put back, "
                      + count(done.deleted().size(), "file")
                      + " deleted. The proposed version is saved as checkpoint "
                      + savedNumber
                      + ".",
              savedNumber);
          links.sitePublished(files);
          previewing = true;
          editor.syncAfterRestore(
              paths(done.written()),
              paths(done.deleted()),
              failures -> {
                previewing = false;
                closeReview();
                if (!failures.isEmpty())
                  status.message(
                      "Proposal rejected. Some open files could not be loaded again: "
                          + String.join("; ", failures));
              });
        });
  }

  String acceptUndoName() {
    return lastAcceptance != null
        ? "Undo " + lastAcceptance.name
        : storeReview == null && proposal != null && proposal.canUndoSolve()
            ? "Undo Accept solve"
            : "Undo Accept proposal";
  }

  private void undoAccept() {
    if (lastAcceptance == null) {
      // Checkpoints remember the latest decision across windows, while typing is window-local.
      // Adopt the saved decision into the same history before running its palette/Review route.
      var prior = proposal.lastAcceptedSolve();
      if (prior.isPresent()) {
        var design =
            lsp.elements().stream()
                .filter(element -> element.name().equals(prior.orElseThrow().element()))
                .map(element -> Path.of(element.path()))
                .toList();
        rememberAcceptance(proposal.keepAcceptedSolve(), design);
      } else rememberAcceptance(proposal.keepAcceptedProposal(), List.of());
    }
    if (lastAcceptance == null) {
      status.message("This acceptance did not change any files.");
      return;
    }
    editor
        .replayHistory(lastAcceptance, false)
        .thenAccept(refusal -> refusal.ifPresent(status::message));
  }

  private void markDraft(long checkpoint, Map<Path, Object> boundaries) {
    draftCheckpoint = checkpoint;
    draftBoundaries = boundaries;
  }

  private void rememberAcceptance(Proposal.Acceptance decision, List<Path> designFiles) {
    var files = new LinkedHashSet<>(designFiles);
    for (var file : decision.files().changes()) files.add(Path.of(file.path()));
    if (files.isEmpty()) {
      proposal.releaseAcceptance(decision);
      return;
    }
    if (!decision.solve() && decision.files().before().id() == draftCheckpoint) {
      editor.coalesceAcceptedDraft(files, draftBoundaries);
      draftCheckpoint = 0;
      draftBoundaries = Map.of();
    }
    var owner = proposal;
    var step = new DesignHistory.Step[1];
    step[0] =
        editor.rememberHistory(
            decision.solve()
                ? "Accept solve"
                : decision.agent() ? "Keep agent changes" : "Accept proposal",
            files,
            (redo, discard, done) -> {
              previewing = true;
              links.changed();
              editor.replayCheckpoint(
                  owner,
                  decision,
                  redo,
                  discard == null ? null : checkpointDiscard(files, discard),
                  problem -> {
                    completeAcceptanceReplay(step[0], decision, redo, problem);
                    done.accept(problem);
                  });
            },
            () -> owner.releaseAcceptance(decision),
            discard ->
                owner.checkAcceptanceDiscard(
                    decision, discard == null ? null : checkpointDiscard(files, discard)));
    lastAcceptance = step[0];
    rememberAcceptedReview(step[0], decision);
  }

  private void rememberAcceptedReview(DesignHistory.Step step, Proposal.Acceptance decision) {
    acceptedChanges.put(step, addressChanges);
    // The answer for this review can finish after acceptance and still belongs to this Undo step.
    if (addressChanges.isEmpty()
        && addressesAskedAt.isPresent()
        && addressesAskedAt.equals(addresses.snapshot()))
      keptAwaitingAddresses.computeIfAbsent(addressRound, round -> new ArrayList<>()).add(step);
    if (!decision.solve() && !decision.agent() && review != null && lsp.designCurrent()) {
      var names =
          lsp.elements().stream()
              .map(LanguageServer.Element::name)
              .collect(java.util.stream.Collectors.toUnmodifiableSet());
      var pending =
          lsp.diagnostics().stream()
              .filter(d -> org.assemblyengine.studio.lsp.SolveStanding.of(d).needed())
              .map(LanguageServer.Diagnostic::namedPart)
              .filter(Objects::nonNull)
              .collect(java.util.stream.Collectors.toUnmodifiableSet());
      acceptedStanding.put(step, new AcceptedStanding(names, pending));
    }
  }

  private void completeAcceptanceReplay(
      DesignHistory.Step step, Proposal.Acceptance decision, boolean redo, String problem) {
    previewing = false;
    if (problem == null && !closed) {
      if (redo) lastAcceptance = step;
      if (decision.solve()) {
        clearSolveConfirmation();
        showIdleReview();
        status.message(
            redo ? "Solve accepted again." : "Solve undone. The earlier files are back in place.");
      } else if (redo) {
        reopenedAcceptance = null;
        closeReview();
        decided(decision.agent(), "Changes kept.");
      } else {
        reopenedAcceptance = step;
        review = null;
        addressChanges = acceptedChanges.getOrDefault(step, List.of());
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

  /// A step that left the history has no Undo to reopen it, so nothing may be kept for it.
  private void forgetAcceptance(DesignHistory.Step step) {
    acceptedChanges.remove(step);
    acceptedStanding.remove(step);
    keptAwaitingAddresses.values().forEach(steps -> steps.remove(step));
    keptAwaitingAddresses.values().removeIf(List::isEmpty);
  }

  private static CheckpointStore.Discard checkpointDiscard(
      java.util.Set<Path> files, DesignHistory.Discard discard) {
    return new CheckpointStore.Discard(
        discard.file().toString().replace('\\', '/'),
        discard.laterText(),
        files.stream().map(path -> path.toString().replace('\\', '/')).toList());
  }

  /// Runs `work` on the controller's thread, with the commands unavailable until it ends, then
  /// `done` on the event thread with what it gave. A failure is said on the status bar.
  private <T> void background(IoWork<T> work, Consumer<T> done) {
    background(
        work,
        done,
        problem ->
            reviewProblem(
                "Studio couldn’t finish this Review action.",
                problem.toString(),
                null,
                null,
                null));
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

  private <T> void background(IoWork<T> work, Consumer<T> done, Consumer<Throwable> failedStep) {
    status.clearProblem(REVIEW_PROBLEM);
    busy = true;
    generation++;
    links.changed();
    pane.refreshActions();
    worker.execute(() -> {
      T result = null;
      Throwable problem = null;
      try {
        result = work.run();
      } catch (IOException | RuntimeException e) {
        problem = e;
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        problem = e;
      }
      var value = result;
      var failed = problem;
      SwingUtilities.invokeLater(() -> {
        if (closed) return;
        busy = false;
        try {
          if (failed != null) failedStep.accept(failed);
          else done.accept(value);
        } finally {
          pane.refreshActions();
          links.changed();
          scheduleWaitingJob();
        }
      });
    });
  }

  @FunctionalInterface
  private interface IoWork<T> {
    T run() throws IOException, InterruptedException;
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
    review = null;
    comparisonPaused = false;
    editor.resetComparisonSearch();
    publishingAgentFiles = false;
    agentComparison = null;
    addressFiles = null;
    cancelSavedAddresses();
    checkpointCells.close();
    generation++;
    addressRound++;
    addressesAskedAt = Optional.empty();
    addressChanges = List.of();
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
    if (closed || storeReview != null) return;
    if (!isOpen()) {
      if (review != null) closeReview();
      return;
    }
    if (savedAddressRequest != null && savedAddressRequest.isCompletedExceptionally())
      cancelSavedAddresses();
    long mine = ++generation;
    worker.execute(() -> {
      Review made = null;
      String problem = null;
      try {
        var today = cellsFile();
        made = review(today, today.note());
      } catch (IOException | RuntimeException | InterruptedException e) {
        problem = e.getMessage() == null ? e.toString() : e.getMessage();
      }
      var result = made;
      var failed = problem;
      SwingUtilities.invokeLater(() -> {
        if (closed || mine != generation) return;
        if (failed != null) {
          reviewProblem("Studio couldn’t refresh Review.", failed, "Retry", REFRESH, this::refresh);
          return;
        }
        show(result);
      });
    });
  }

  private void refreshSoon() {
    if (!closed) refreshTimer.restart();
  }

  /// The language service changed: when the review is on screen it follows.
  void languageChanged() {
    previews.languageChanged(lsp);
    addresses.languageChanged();
    if (isOpen() && (proposal.reopened() || pane.isShowing() || pane.showingAgent())) refreshSoon();
    if (isOpen()
        && review != null
        && addresses.ready()
        && !addresses.snapshot().equals(addressesAskedAt)) loadAddresses(review);
  }

  private void show(Review made) {
    if (!proposal.agentReview()) made = withSolveStanding(made);
    review = made;
    resetAddressReviewIfChanged(made);
    boolean inFiles = made.files().stream().noneMatch(f -> f.path().startsWith(".ae/"));
    if (addressChanges.isEmpty() && savedAddressRequest == null)
      pane.proposalFiles.savedAddressesNote("");
    if (proposal.agentReview() && inFiles) presentAgentReview(made);
    else presentCheckpointReview(made);
    loadAddresses(made);
    showComparison();
    updateAgentReviewNotice();
    links.changed();
  }

  private void resetAddressReviewIfChanged(Review made) {
    var files = new SavedReview(made);
    if (files.equals(addressFiles)) return;
    addressFiles = files;
    cancelSavedAddresses();
    if (!proposal.reopened()) addressChanges = List.of();
    addressRound++;
    addressesAskedAt = Optional.empty();
  }

  private void presentAgentReview(Review made) {
    boolean reopened = proposal.reopened();
    if (!pane.showingAgent()) scene.clear();
    var decisions = proposal.decidedFiles();
    var findings = findingsOf(made);
    var conflict = reopened ? null : agentConflict(made);
    var overlay =
        made.files().stream()
            .filter(f -> !"Rejected".equals(decisions.get(f.path())))
            .anyMatch(
                f -> lsp.buffer(Path.of(f.path())).filter(s -> !s.equals(f.after())).isPresent());
    long pendingSolves =
        findings.stream()
            .filter(
                f -> org.assemblyengine.studio.findings.Findings.NEEDS_SOLVE.equals(f.severity()))
            .count();
    boolean cellsPending =
        pendingSolves > 0
            && !reopened
            && !publishingAgentFiles
            && conflict == null
            && !overlay
            && !lsp.checkingDesign();
    // The live compile may describe the builder's open text, not the agent's saved files.
    agentComparison =
        conflict == null
            ? made
            : made.withDesign(
                Optional.empty(),
                "Cells show once your open edits match the agent’s saved file.",
                Optional.empty());
    scene.prepareComparison(agentComparison, cellsPending);
    var check = agentCheckText(reopened, overlay, findings.size(), pendingSolves);
    // The step that has a stopped check run again sits beside the line that says it stopped.
    var checkStep =
        reopened || publishingAgentFiles || overlay
            ? null
            : checkAction(
                lsp.checkingDesign(), lsp.checkedWithChosenInputs(), lsp.checkStop().orElse(null));
    pane.showAgent(
        made,
        proposal.checkpoint().orElseThrow().designFiles().size(),
        decisions,
        check,
        checkStep,
        reopened,
        cellsPending);
    pane.proposalFiles.setFindings(
        findings,
        stoppingElsewhere(links.findings(), findings),
        findingsStanding(
            reopened,
            publishingAgentFiles || overlay,
            lsp.checkingDesign(),
            lsp.checkedWithChosenInputs(),
            lsp.designCurrent(),
            findings.size()));
    pane.proposalFiles.reviewNotices(
        conflict,
        made.files().stream().anyMatch(file -> !file.data() && file.text())
            && !addresses.canCompare(made.checkpoint()));
    pane.setAddresses(addressChanges);
  }

  private String agentCheckText(
      boolean reopened, boolean overlay, int findingCount, long pendingSolves) {
    if (reopened) return "These changes are held for you. Your files are as they were before them.";
    if (publishingAgentFiles) return "Checking the proposed files…";
    if (overlay)
      return "Open files differ from the proposed files on disk. The check is not current.";
    return checkText(
        lsp.checkingDesign(),
        lsp.checkedWithChosenInputs(),
        lsp.designCurrent(),
        findingCount,
        pendingSolves,
        unplaced(lsp.context()),
        lsp.checkStop().orElse(null));
  }

  private void presentCheckpointReview(Review made) {
    agentComparison = null;
    var fallback = proposal.agentReview() ? ReviewPane.Source.AGENT : ReviewPane.Source.CHECKPOINT;
    pane.showReview(made, reviewSource(proposal.namedSource().orElse(null), fallback));
    view = pane.view();
    scene.show(view, made);
    pane.setFindings(findingsOf(made));
    pane.setAddresses(addressChanges);
  }

  private Review withSolveStanding(Review made) {
    if (lsp.checkingDesign() || proposal.reopened() && !lsp.designCurrent())
      return made.withDesign(
          Optional.empty(), "The engine is still checking the design.", made.after());
    if (made.design().isEmpty() || made.design().get().outcome() != DesignChanges.Outcome.COMPARED)
      return made;
    var original = made.design().get();
    var live = lsp.elements();
    var saved = proposal.reopened() ? acceptedStanding.get(reopenedAcceptance) : null;
    if (proposal.reopened()
        && saved == null
        && original.elements().stream()
            .anyMatch(element ->
                element.kind() == DesignChanges.Kind.REMOVED
                    && live.stream().anyMatch(current -> current.name().equals(element.name()))))
      return made.withDesign(
          Optional.empty(),
          "The saved change has no cells to compare. Review the file changes instead.",
          made.after());
    var pending =
        saved == null
            ? livePendingSolves(made, original, live)
            : savedPendingSolves(made, original, live, saved);
    int unchanged = unchangedWithoutPendingSolves(made, original, pending);
    var elements = reviewElementsWithPendingSolves(original, live, saved, pending);
    var design = new DesignChanges(original.outcome(), original.compared(), elements, unchanged);
    var note = made.designNote();
    if (!pending.isEmpty()) {
      if (!note.isEmpty()) note += " ";
      note += "Keep changes, then solve " + String.join(", ", pending) + " to compare the cells.";
    }
    return made.withDesign(Optional.of(design), note, made.after());
  }

  private Set<String> livePendingSolves(
      Review made, DesignChanges original, List<LanguageServer.Element> live) {
    var pending = new TreeSet<String>();
    for (var diagnostic : lsp.diagnostics()) {
      if (!org.assemblyengine.studio.lsp.SolveStanding.of(diagnostic).needed()
          || diagnostic.namedPart() == null) continue;
      if (made.files().stream().noneMatch(file -> file.path().equals(diagnostic.file()))
          && original.elements().stream()
              .noneMatch(element -> element.name().equals(diagnostic.namedPart()))) continue;
      if (live.stream().anyMatch(element -> element.name().equals(diagnostic.namedPart())))
        pending.add(diagnostic.namedPart());
    }
    return pending;
  }

  private static Set<String> savedPendingSolves(
      Review made,
      DesignChanges original,
      List<LanguageServer.Element> live,
      AcceptedStanding saved) {
    var pending = new TreeSet<String>();
    for (var name : saved.pending())
      if (original.elements().stream().anyMatch(element -> element.name().equals(name))
          || live.stream()
              .anyMatch(element ->
                  element.name().equals(name)
                      && made.files().stream()
                          .anyMatch(file -> file.path().equals(element.path())))) pending.add(name);
    return pending;
  }

  private static int unchangedWithoutPendingSolves(
      Review made, DesignChanges original, Set<String> pending) {
    int unchanged = original.unchangedElements();
    for (var name : pending) {
      if (original.elements().stream().anyMatch(element -> element.name().equals(name))) continue;
      var box = original.compared().orElseThrow();
      if (made.before().stream()
              .flatMap(file -> file.runs().stream())
              .anyMatch(run -> inBox(run, name, box))
          && made.after().stream()
              .flatMap(file -> file.runs().stream())
              .anyMatch(run -> inBox(run, name, box))) unchanged--;
    }
    return unchanged;
  }

  private static List<DesignChanges.ElementChange> reviewElementsWithPendingSolves(
      DesignChanges original,
      List<LanguageServer.Element> live,
      AcceptedStanding saved,
      Set<String> pending) {
    var elements = new ArrayList<DesignChanges.ElementChange>();
    for (var element : original.elements()) {
      if (pending.contains(element.name())) continue;
      if (element.kind() == DesignChanges.Kind.REMOVED
          && (saved != null
              ? saved.elements().contains(element.name())
              : live.stream().anyMatch(current -> current.name().equals(element.name())))) {
        elements.add(
            new DesignChanges.ElementChange(
                element.name(),
                DesignChanges.Kind.CHANGED,
                element.cellsAdded(),
                element.cellsRemoved(),
                element.cellsChanged(),
                element.cells()));
      } else elements.add(element);
    }
    // A changed row with no cells means the current solve is pending, not a zero-cell diff.
    for (var name : pending)
      elements.add(
          new DesignChanges.ElementChange(name, DesignChanges.Kind.CHANGED, 0, 0, 0, List.of()));
    elements.sort(java.util.Comparator.comparing(DesignChanges.ElementChange::name));
    return elements;
  }

  private static boolean inBox(DesignCellsFile.Run run, String name, Span box) {
    return run.elements().contains(name)
        && run.x() <= box.max().x()
        && run.lastX() >= box.min().x()
        && run.y() >= box.min().y()
        && run.y() <= box.max().y()
        && run.z() >= box.min().z()
        && run.z() <= box.max().z();
  }

  private static ReviewPane.Source reviewSource(
      Proposal.NamedSource source, ReviewPane.Source fallback) {
    return source == null ? fallback : new ReviewPane.Source(source.title(), source.extension());
  }

  private List<Finding> findingsOf(Review made) {
    var paths = new ArrayList<String>();
    for (var file : made.files())
      if (file.kind() != FileChange.Kind.DELETED) paths.add(file.path());
    var found = new ArrayList<Finding>();
    for (var finding : links.findings())
      if (finding.diagnostic() != null && paths.contains(finding.diagnostic().file()))
        found.add(finding);
    return found;
  }

  // ---- design cells ----

  private record Found(Optional<String> path, String note, Optional<Review.Unread> unread) {}

  private record Today(
      Optional<DesignCellsFile> file, String note, Optional<Review.Unread> unread) {}

  /// The path of today's design cells, or why there is none, in words that end the status line.
  private Found cellsPath() throws InterruptedException {
    try {
      return new Found(Optional.of(cells.path()), "", Optional.empty());
    } catch (IOException none) {
      var unread = unread(none);
      return new Found(
          Optional.empty(),
          " The checkpoint keeps no cells. " + unread.reason(),
          Optional.of(unread));
    }
  }

  /// Remembers why the checkpoint just made keeps no cells, so its review can say so.
  private void keptCells(long checkpoint, Found found) {
    checkpointCells.open();
    if (found.unread().isPresent()) unreadCheckpoints.put(checkpoint, found.unread().get());
    else unreadCheckpoints.remove(checkpoint);
  }

  /// The review of the files and cells as they are now, with why any cells are missing.
  private Review review(Today today, String note) throws IOException {
    var kept = proposal.review(today.file(), note);
    var made =
        kept.withUnread(
            Optional.ofNullable(unreadCheckpoints.get(kept.checkpoint())), today.unread());
    // A checkpoint that kept no cells is read again from its own files once the inputs allow it,
    // so the review can still measure the change.
    var now =
        checkpointCells.cells(
            made, lsp.context(), () -> SwingUtilities.invokeLater(this::refreshSoon));
    if (now.cells().isEmpty()) return made.withBeforeAgain(now.says());
    var again = now.cells().get();
    return made.withBeforeReadAgain(
        again, made.after().map(after -> DesignChanges.compare(again, after)));
  }

  private Today cellsFile() throws InterruptedException {
    try {
      var path = cells.path();
      if (!path.equals(parsedPath)) {
        parsed = DesignCellsFile.read(site.root(), path);
        parsedPath = path;
      }
      // The Engine serves the cells of the compile it last bound, so while the current one has
      // stopped on findings or is still running, the cells do not show the latest edit.
      return new Today(
          Optional.of(parsed),
          !lsp.designCurrent()
              ? "These cells may not include your latest edits."
                  + " The engine is still checking the design."
              : "",
          Optional.empty());
    } catch (IOException none) {
      return new Today(Optional.empty(), Review.CELLS_UNREAD, Optional.of(unread(none)));
    }
  }

  /// Why cells could not be read: the reason the source gave, and the exact answer behind it for
  /// the Details area. A refusal keeps the engine's code, message and data word for word.
  static Review.Unread unread(IOException none) {
    String reason =
        none.getMessage() == null || none.getMessage().isBlank()
            ? "Studio couldn’t read the cells."
            : none.getMessage();
    String detail;
    if (none.getCause() instanceof ServeError refusal)
      detail = "ae/scene/designCells: " + refusal.refusal().details();
    else if (none.getCause() instanceof TimeoutException)
      detail = "ae/scene/designCells: no answer within " + CELLS_WAIT_SECONDS + " seconds";
    else if (none.getCause() != null) detail = none.getCause().toString();
    else if (none.getClass() != IOException.class) detail = none.toString();
    else detail = "";
    return new Review.Unread(reason, detail);
  }

  /// Today's design cells from the language service: the cells of the whole design, from the
  /// retained compile.
  private String liveCells() throws IOException, InterruptedException {
    var compile = lsp.elementsSnapshot();
    if (compile.isEmpty())
      throw new IOException("The engine has not finished checking the design yet.");
    if (compile.get().equals(askedCompile) && askedPath != null) return askedPath;
    var everything =
        new Span(
            new Point(-REGION_LIMIT, -REGION_LIMIT, -REGION_LIMIT),
            new Point(REGION_LIMIT, REGION_LIMIT, REGION_LIMIT));
    try {
      var reply =
          new SceneClient(ServeChannel.over(lsp))
              .designCells(compile.get(), everything)
              .get(CELLS_WAIT_SECONDS, TimeUnit.SECONDS);
      askedCompile = compile.get();
      askedPath = reply.path();
      return reply.path();
    } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
      var cause = e.getCause() == null ? e : e.getCause();
      throw new IOException(reason(cause, lsp.context()), cause);
    }
  }

  /// Why a request for the design cells was refused, in words for the reviewer. The Engine refuses
  /// with `no_design` when the compile has not lowered an element, which is a fact about the site,
  /// not about the request: lowering needs both a stored snapshot and a registry dump, so when one
  /// is not chosen the reviewer is told which.
  static String reason(Throwable cause, Optional<LanguageContext> context) {
    if (cause instanceof ServeError refusal) {
      if (refusal.data().get("finding") instanceof java.util.Map<?, ?> finding
          && "no_design".equals(finding.get("cause"))) {
        if (context.map(LanguageContext::snapshot).isEmpty())
          return "No world snapshot is chosen for design checks, so the engine has placed no"
              + " cells. Choose a snapshot to see them.";
        if (context.map(LanguageContext::registry).isEmpty())
          return "No block list is chosen for design checks, so the engine has placed no cells."
              + " Choose a block list to see them.";
        return "The engine has not placed the cells of any element yet.";
      }
      return "The engine could not provide cells. " + refusal.describe();
    }
    if (cause instanceof TimeoutException)
      return "The engine did not send the cells in time. It may still be checking the design.";
    return "The engine did not return a usable result for the cells.";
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
      return reviewSet != null ? SOLVE_OUT_OF_DATE : links.solveAction();
    }

    @Override
    public String solveUnavailableReason() {
      return links.solveUnavailableReason();
    }

    @Override
    public void changeSelected(ChangeTree.Target target) {
      selection.select(target.element());
      if (scene.lookAt(target)) links.showPane("view3d");
    }

    @Override
    public void changeActivated(ChangeTree.Target target) {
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
      links.openFinding(finding);
    }

    @Override
    public void viewChosen(ReviewView next) {
      view = next;
      if (review != null) scene.show(next, review);
    }

    @Override
    public void addressSelected(AddressChanges.Change change) {
      links.showAddress(change.designAddress());
      if (pane.showingAgent()) showComparison();
      scene.lookAt(change);
    }
  }

  /// A click on drawn cells in the 3D view selects their row, and does not move the camera.
  private void picked(ChangeTree.Target target) {
    pane.showChangesTab();
    if (target instanceof ChangeTree.Target.OfCells row)
      pane.selectCellsQuietly(row.element(), row.cells());
    else pane.selectElementQuietly(target.element());
    selection.select(target.element());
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
    var affected = new ArrayList<Path>(paths(plan.written()));
    affected.addAll(paths(plan.deleted()));
    var unsaved = editor.dirtyFiles().stream().filter(affected::contains).toList();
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
    background(
        () -> proposal.recover(recovery),
        backup -> {
          status.message(
              "Checkpoint "
                  + recovery.id()
                  + " recovered. Your files from before are saved as checkpoint "
                  + backup
                  + ".");
          // The file watcher brings open tabs and the site tree up to date.
          links.changed();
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

  private boolean askReject(Restoration plan, List<Path> unsaved) {
    var rejected = new boolean[1];
    var dialog = rejectDialog(plan, unsaved, () -> rejected[0] = true);
    dialog.showModal(
        SwingUtilities.getWindowAncestor(pane),
        agentChanges()
            ? "Undo changes"
            : comparingCheckpoint()
                ? "Restore checkpoint?"
                : plan.written().size() + plan.deleted().size() == 1
                    ? "Reject file?"
                    : "Reject all files?");
    return rejected[0];
  }

  private boolean agentChanges() {
    return proposal.agentReview();
  }

  private boolean comparingCheckpoint() {
    return !proposal.agentReview() && proposal.namedSource().isEmpty();
  }

  DialogScaffold rejectDialog(Restoration plan, List<Path> unsaved, Runnable reject) {
    int n = plan.written().size() + plan.deleted().size();
    var file =
        n == 1 ? (plan.written().isEmpty() ? plan.deleted() : plan.written()).getFirst() : null;
    boolean agent = agentChanges();
    var heading =
        agent
            ? file == null
                ? "Undo the agent’s changes?"
                : "Undo the agent’s changes to " + file + "?"
            : n == 1 ? "Restore the local file?" : "Restore the local files?";
    var intro = rejectIntro(agent, n == 1);
    var scaffold =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.LOCAL_DESTRUCTIVE)
            .heading(heading)
            .intro(intro)
            .closeLabel("Cancel");
    var details = rejectDetails(plan, file);
    var names = org.assemblyengine.studio.ui.Prose.mono(details, "text-primary");
    names.setName("rejectDetails");
    var note = rejectConsequences(plan, unsaved);
    scaffold.body(
        Ui.column(
            StudioTheme.px("space-12"),
            names,
            org.assemblyengine.studio.ui.Prose.small(note, "text-secondary")));
    scaffold
        .primary(
            agent
                ? file == null ? "Undo changes" : "Undo changes to " + file
                : comparingCheckpoint()
                    ? "Restore checkpoint"
                    : file == null ? "Reject all" : "Reject " + file)
        .addActionListener(e -> {
          reject.run();
          scaffold.dismiss();
        });
    return scaffold;
  }

  private String rejectIntro(boolean agent, boolean singleFile) {
    return agent
        ? "Studio puts "
            + (singleFile ? "this file" : "these files")
            + " back as checkpoint "
            + proposal.checkpoint().orElseThrow().id()
            + " had "
            + (singleFile ? "it" : "them")
            + ". The agent’s version is saved as checkpoint "
            + proposal.nextNumber()
            + " first, so you can get it back."
        : "Restore "
            + (singleFile ? "this local file" : "these local files")
            + " from checkpoint "
            + proposal.checkpoint().orElseThrow().id()
            + "? Studio saves the proposed version as checkpoint "
            + proposal.nextNumber()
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

  private String rejectConsequences(Restoration plan, List<Path> unsaved) {
    var note = new StringBuilder();
    if (pane.showingAgent()) {
      var others =
          pane.proposalFiles.pending().stream()
              .map(Review.FileDiff::path)
              .filter(path -> !plan.written().contains(path) && !plan.deleted().contains(path))
              .toList();
      if (!others.isEmpty())
        note.append(String.join(", ", others))
            .append(others.size() == 1 ? " stays" : " stay")
            .append(" open for you to decide. ");
    }
    if (!pane.showingAgent() && proposal.agentProposal() && !proposal.decidedFiles().isEmpty())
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

  /// Whether accepting would save nothing: every file is what the site already holds.
  private static boolean changesNothing(List<SolverAcceptance.FileSummary> files) {
    return !files.isEmpty() && files.stream().allMatch(f -> "Unchanged".equals(f.change()));
  }

  private Path agentConflict(Review made) {
    for (var path : editor.dirtyFiles()) {
      if (made.files().stream().anyMatch(file -> Path.of(file.path()).equals(path))) return path;
    }
    return null;
  }

  private boolean conflicted() {
    return review != null
        && proposal.agentReview()
        && !proposal.reopened()
        && agentConflict(review) != null;
  }

  private void cancelSavedAddresses() {
    if (savedAddressRequest != null) savedAddressRequest.cancel(false);
    savedAddressRequest = null;
  }

  private void loadSavedAddresses(Review made) {
    if (savedAddressRequest != null || !addressChanges.isEmpty()) return;
    var request = addresses.savedChanges(made, lsp.context().orElse(null));
    savedAddressRequest = request;
    pane.proposalFiles.savedAddressesNote("Reading addresses in the agent’s saved files…");
    request.whenComplete((found, failure) ->
        SwingUtilities.invokeLater(() -> {
          if (closed || !isOpen() || request != savedAddressRequest || !conflicted()) return;
          pane.proposalFiles.savedAddressesNote(
              failure == null
                  ? ""
                  : "Studio couldn’t read addresses in the agent’s saved files."
                      + " Refresh review retries the read.");
          if (failure == null) showAddresses(found);
        }));
  }

  private void showAddresses(List<AddressChanges.Change> found) {
    if (found.equals(addressChanges)) return;
    addressChanges = found;
    pane.setAddresses(found);
    showComparison();
  }

  /// Asks the engine what the changed files hold, once it has checked them, and lists the changes
  /// by address. Before that the list is empty, and it never stops the review.
  private void loadAddresses(Review made) {
    if (proposal.reopened() || publishingAgentFiles || !addresses.canCompare(made.checkpoint()))
      return;
    if (proposal.agentReview() && agentConflict(made) != null) {
      loadSavedAddresses(made);
      return;
    }
    cancelSavedAddresses();
    if (!addresses.ready()) return;
    long mine = ++addressRound;
    var snapshot = addresses.snapshot();
    addressesAskedAt = snapshot;
    addresses
        .changes(made.checkpoint(), made)
        .thenAccept(found ->
            SwingUtilities.invokeLater(() -> completeAddressReview(made, mine, snapshot, found)));
  }

  private void completeAddressReview(
      Review made, long mine, Optional<String> snapshot, List<AddressChanges.Change> found) {
    if (closed) return;
    // Acceptance retains its own review even after a different round takes over the pane.
    var kept = keptAwaitingAddresses.remove(mine);
    if (kept != null)
      for (var step : kept) {
        acceptedChanges.put(step, found);
        if (step.equals(reopenedAcceptance)) showAddresses(found);
      }
    if (mine != addressRound) return;
    if (!addresses.ready()
        || !addresses.snapshot().equals(snapshot)
        || proposal.agentReview() && agentConflict(made) != null) {
      addressesAskedAt = Optional.empty();
      return;
    }
    if (!isOpen()) {
      // A decision closes Review on the worker and saves what Review listed
      // afterwards; this answer is what it lists. Closing Review clears it.
      answersWhileClosing++;
      addressChanges = found;
      return;
    }
    showAddresses(found);
  }

  // ---- helpers and test hooks ----

  private static List<Path> paths(List<String> names) {
    return names.stream().map(Path::of).toList();
  }

  /// What Review says of the engine's check of the proposed files.
  ///
  /// @param checking whether a check is running
  /// @param checkedWithChosenInputs whether the last compile used the snapshot and block list
  ///   chosen now: one of other inputs, such as one from before a block list was chosen, is not a
  ///   check of the files with them
  /// @param current whether the engine's elements describe the files as they are
  /// @param unplaced why the engine placed no cells, or null when it could
  /// @param stopped the stop of the check of the inputs chosen now, or null when it was not stopped
  static String checkText(
      boolean checking,
      boolean checkedWithChosenInputs,
      boolean current,
      int findings,
      long solves,
      String unplaced,
      LanguageServer.CheckStop stopped) {
    if (checking) return "Checking the proposed files…";
    // The check of the inputs chosen now stopped, so nothing is checking and nothing will until
    // the user asks. The older compile's result is still not a check with these inputs.
    if (!checkedWithChosenInputs && stopped != null)
      return stopped.sentence()
          + " The proposed files are not checked with the world snapshot and block list chosen"
          + " now. "
          + nextCheck(stopped);
    if (!checkedWithChosenInputs) return "Checking the proposed files…";
    if (findings == 0 && !current) return "The engine has not checked the proposed files.";
    return changedFilesCheck(findings, solves, unplaced);
  }

  /// Explains when Studio checks files after a stop. [#checkAction] supplies the matching button.
  private static String nextCheck(LanguageServer.CheckStop stopped) {
    if (stopped.retry()) return "Retry design checks to check them.";
    return switch (String.valueOf(stopped.reason())) {
      // The engine refuses to check the same inputs again, and a restarted engine would check
      // them once more for as long.
      case "time_limit" ->
          "The engine checks them again once the design, the world snapshot or the block list"
              + " changes. Restarting the engine checks the same files again, and may stop the"
              + " same way.";
      // The engine starts over by itself after an overflow, so a restart is only for when it
      // does not.
      case "overflow" ->
          "The engine checks them again by itself. Restart the engine if no check follows.";
      case "resource" ->
          "Restart the engine to check them. It may stop the same way while it is short of"
              + " resources.";
      default -> "Restart the engine to check them.";
    };
  }

  /// How the findings stand to the proposed files, by the same conditions [#checkText] words its
  /// line with: they are current exactly when that line reports what the check found.
  ///
  /// @param reopened whether the changes are held and not in the files
  /// @param otherText whether the check is of text other than the proposed files on disk
  static ProposalFiles.Standing findingsStanding(
      boolean reopened,
      boolean otherText,
      boolean checking,
      boolean checkedWithChosenInputs,
      boolean current,
      int findings) {
    if (reopened) return ProposalFiles.Standing.HELD;
    if (otherText || checking || !checkedWithChosenInputs || findings == 0 && !current)
      return ProposalFiles.Standing.STALE;
    return ProposalFiles.Standing.CURRENT;
  }

  /// How many findings that stop a plan are not in the files the review lists: in design files the
  /// agent did not change, or of the site as a whole with no place in any file. The agent may have
  /// caused them all the same: a name it removed in one file is still read in another.
  static long stoppingElsewhere(List<Finding> all, List<Finding> inChangedFiles) {
    return all.stream()
        .filter(Finding::isError)
        .filter(finding -> !inChangedFiles.contains(finding))
        .count();
  }

  /// The action that has the proposed files checked when [#checkText] says their check stopped, or
  /// null when it says anything else.
  static String checkAction(
      boolean checking, boolean checkedWithChosenInputs, LanguageServer.CheckStop stopped) {
    if (checking || checkedWithChosenInputs || stopped == null) return null;
    return stopped.retry() ? "language.retry-design-checks" : "language.restart";
  }

  /// What the check found in the changed files. A pending solve is a step, not a finding.
  ///
  /// @param unplaced why the engine placed no cells, or null when it could: the findings about
  ///   cells, such as blocks left floating, come only from placed cells, so a clean check without
  ///   them must not read as a pass
  static String changedFilesCheck(int findings, long solves, String unplaced) {
    int found = (int) (findings - solves);
    var parts = new ArrayList<String>(2);
    if (found > 0) parts.add(count(found, "finding"));
    if (solves > 0) parts.add(solves + " needs solve");
    if (parts.isEmpty() && unplaced != null)
      return "No findings in the changed files, but their cells were not checked: "
          + unplaced
          + ".";
    if (parts.isEmpty()) return "Checked as proposed. No findings in the changed files.";
    var said = String.join(", ", parts) + " in the changed files.";
    return unplaced == null ? said : said + " Their cells were not checked: " + unplaced + ".";
  }

  /// Why the engine places no cells with these inputs, or null when it can: placing cells needs
  /// both a world snapshot and a block list.
  static String unplaced(Optional<LanguageContext> context) {
    if (context.isEmpty()) return null;
    if (context.get().snapshot() == null) return "no world snapshot is chosen";
    if (context.get().registry() == null) return "no block list is chosen";
    return null;
  }

  private static String count(int number, String noun) {
    return number + " " + noun + (number == 1 ? "" : "s");
  }

  /// Replaces where the design's elements and their members come from, for a test with no engine.
  void addressesForTest(ReviewAddresses.Source source) {
    addresses.source(source);
  }

  /// How many answers about changes by address arrived while a decision was closing Review.
  int answersWhileClosingForTest() {
    return answersWhileClosing;
  }

  /// The decision Undo would undo next, or null.
  DesignHistory.Step lastAcceptanceForTest() {
    return lastAcceptance;
  }

  /// What an Undo of `step` lists by address, or null when nothing is kept for it.
  List<AddressChanges.Change> acceptedChangesForTest(DesignHistory.Step step) {
    return acceptedChanges.get(step);
  }

  /// Holds the proposal worker until `release` completes, so a test can put an engine answer
  /// between the steps of a decision.
  void holdWorkerForTest(CompletableFuture<Void> release) {
    worker.execute(release::join);
  }

  /// The changes by address the review lists now.
  List<AddressChanges.Change> addressChangesForTest() {
    return addressChanges;
  }

  /// Whether the earlier members of this checkpoint have been kept.
  boolean addressesCapturedForTest(long checkpoint) {
    return addresses.has(checkpoint);
  }

  /// Replaces the client that asks `ae serve` for jobs, for a test with no service.
  void jobsForTest(JobClient client) {
    jobs = client;
  }

  /// Replaces the question that names the job to preview, for a test with no window.
  void jobChoiceForTest(JobChoice next) {
    jobChoice = next;
  }

  /// Replaces where today's design cells come from, for a test with no language service.
  void cellsForTest(CellsSource source) {
    cells = source;
  }

  /// Replaces the question a reject asks, for a test with no window.
  void confirmationForTest(Confirmation next) {
    confirmation = next;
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
    deferredSolveAccept = null;
    clearSolvePreview();
    cancelSavedAddresses();
    addresses.close();
    checkpointCells.close();
    previews.discardAll();
    agentReserved = false;
    agentTurn = null;
    busy = false;
    if (agentOperation != null) {
      var pending = agentOperation;
      agentOperation = null;
      pending.completeExceptionally(
          new IllegalStateException("The workspace closed during the turn."));
    }
    unsubscribeAvailability.run();
    unsubscribeProgress.run();
    refreshTimer.stop();
    scene.close();
    worker.shutdownNow();
  }
}
