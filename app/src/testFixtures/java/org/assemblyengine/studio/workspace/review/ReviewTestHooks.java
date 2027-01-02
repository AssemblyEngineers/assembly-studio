package org.assemblyengine.studio.workspace.review;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.lsp.FindingPlace;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.AgentHandoff;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.ProposalView;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.review.AddressList;
import org.assemblyengine.studio.review.ChangeTree;
import org.assemblyengine.studio.review.DesignChanges;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.shapes.AddressChanges;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.view3d.LayeredScene;
import org.assemblyengine.studio.view3d.ReviewMarks;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.editor.DesignHistory;
import org.assemblyengine.studio.workspace.preview.SceneMarks;

/// Reaches the review package's package-private seams from tests in other packages, so the seams
/// stay out of the public surface the window uses. Each view below wraps one review class:
/// [Proposals] the controller, [Pane] the Review pane, [Files] its list of proposed files and
/// [Scene] the review's marks in the 3D view.
public final class ReviewTestHooks {
  public static final String ACCEPT_CHANGE = ProposalController.ACCEPT_CHANGE;
  public static final String CANCEL_ACCEPT = ProposalController.CANCEL_ACCEPT;
  public static final String RECOVER = ProposalController.RECOVER;
  public static final String REFRESH = ProposalController.REFRESH;
  public static final String REJECT = ProposalController.REJECT;
  public static final String RETURN_TO_CHAT = ProposalController.RETURN_TO_CHAT;
  public static final String REVEAL_CHANGE = ProposalController.REVEAL_CHANGE;
  public static final String REVIEW_FILES = ProposalController.REVIEW_FILES;
  public static final String SEND_BACK = ProposalController.SEND_BACK;
  public static final String UNDO_ACCEPT = ProposalController.UNDO_ACCEPT;

  public static final String DESIGN_CHANGED = ProposalController.DESIGN_CHANGED;
  public static final String SET_CHANGED = ProposalController.SET_CHANGED;
  public static final String NO_PROPOSAL = ProposalController.NO_PROPOSAL;
  public static final String SAVE_FIRST = ProposalController.SAVE_FIRST;
  public static final String KEPT_CONFLICT = ReviewDecisions.Block.KEPT_CONFLICT.reason();
  public static final String REFRESHING_COMPARISON =
      ReviewDecisions.Block.REFRESHING_COMPARISON.reason();

  private ReviewTestHooks() {}

  public static Proposals proposals(ProposalController controller) {
    return new Proposals(controller);
  }

  /// The pane a test found by its dock id, such as `review`.
  public static Pane pane(JComponent component) {
    return new Pane((ReviewPane) component);
  }

  /// The words under a file list when `stopping` changed files lie outside the review.
  public static String elsewhereText(long stopping) {
    return ProposalFiles.elsewhereText(stopping);
  }

  /// The marks a review draws for `changes` by address, before and after.
  public static ReviewMarks marks(List<AddressChanges.Change> changes) {
    return ReviewScene.marks(changes);
  }

  /// What the agent's finish button does for `comparison`: `UNCHANGED`, or another
  /// [ReviewDecisions.Finish] name, and the advice shown beside it.
  public static List<String> agentFinish(ProposalView view, Review comparison) {
    var decisions = new ReviewDecisions(view, comparison);
    return List.of(decisions.agentFinish().name(), decisions.presentation().finishAdvice());
  }

  /// The question a reject asks before it undoes `path`, or every change when `wholeChange`.
  public static DialogScaffold undoDialog(
      ProposalController controller, String path, boolean wholeChange) {
    var decisions = new ReviewDecisions(controller.proposal().view(), controller.review());
    var command =
        wholeChange ? ReviewDecisions.Command.UNDO_CHANGES : ReviewDecisions.Command.UNDO_FILE;
    var undo = (ReviewDecisions.Decision) decisions.admit(command, path, List.of());
    var plan = Review.restorationFor(undo.files());
    return CheckpointDialogs.undo(undo.rejection(plan), List.of(), () -> {});
  }

  /// The previews of job results for the site at `site`, with no window.
  public static JobPreviews jobPreviews(Path site) {
    return new JobPreviews(site);
  }

  /// The identity of the preview a job's result offers, compared by identity in tests.
  public static Object origin(JobPreviews previews, String job, long generation) {
    return previews.origin(job, generation);
  }

  /// What the previews wait for under connection `generation`, or null when nothing.
  public static String waiting(JobPreviews previews, long generation) {
    return previews.waiting(generation);
  }

  public static Scene scene(View3dPane preview, LayeredScene layers, SceneMarks marks) {
    return new Scene(new ReviewScene(preview, layers, marks));
  }

  /// Where the design's elements and their members come from, for a test with no engine. The same
  /// questions as the review's own source, so a test can answer them itself.
  public interface AddressSource {
    List<LanguageServer.Element> elements();

    Optional<String> snapshot();

    boolean ready();

    default boolean checking() {
      return false;
    }

    CompletableFuture<WorkspaceClient.Members> members(
        LanguageServer.Element element, String snapshot);

    /// The language service's own answers.
    static AddressSource of(LanguageServer lsp) {
      var live = ReviewAddresses.Source.of(lsp);
      return new AddressSource() {
        @Override
        public List<LanguageServer.Element> elements() {
          return live.elements();
        }

        @Override
        public Optional<String> snapshot() {
          return live.snapshot();
        }

        @Override
        public boolean ready() {
          return live.ready();
        }

        @Override
        public boolean checking() {
          return live.checking();
        }

        @Override
        public CompletableFuture<WorkspaceClient.Members> members(
            LanguageServer.Element element, String snapshot) {
          return live.members(element, snapshot);
        }
      };
    }
  }

  private static ReviewAddresses.Source source(AddressSource source) {
    return new ReviewAddresses.Source() {
      @Override
      public List<LanguageServer.Element> elements() {
        return source.elements();
      }

      @Override
      public Optional<String> snapshot() {
        return source.snapshot();
      }

      @Override
      public boolean ready() {
        return source.ready();
      }

      @Override
      public boolean checking() {
        return source.checking();
      }

      @Override
      public CompletableFuture<WorkspaceClient.Members> members(
          LanguageServer.Element element, String snapshot) {
        return source.members(element, snapshot);
      }
    };
  }

  /// Where today's design cells are, for a test with no language service.
  @FunctionalInterface
  public interface CellsSource {
    String path() throws java.io.IOException, InterruptedException;
  }

  /// The answer to the question a reject asks, for a test with no window.
  @FunctionalInterface
  public interface Confirmation {
    boolean reject(Restoration plan, List<Path> unsaved);
  }

  /// The proposal controller, with the seams a test drives it through.
  public static final class Proposals {
    private final ProposalController controller;

    private Proposals(ProposalController controller) {
      this.controller = controller;
    }

    /// The controller itself, for code that takes one.
    public ProposalController controller() {
      return controller;
    }

    public Pane pane() {
      return new Pane(controller.pane());
    }

    public boolean isOpen() {
      return controller.isOpen();
    }

    public boolean busy() {
      return controller.busy();
    }

    public boolean agentOwnsDisk() {
      return controller.agentOwnsDisk();
    }

    public boolean agentTaskSelected() {
      return controller.agentTaskSelected();
    }

    public boolean changingFiles() {
      return controller.changingFiles();
    }

    public ActionContext.CommandTargets captureReviewFileTarget() {
      return controller.captureReviewFileTarget();
    }

    public void jobStarted(String id, String component, JobClient.Binding binding) {
      controller.jobStarted(id, component, binding);
    }

    public void offerJob(String jobId) {
      controller.offerJob(jobId);
    }

    public void languageChanged() {
      controller.languageChanged();
    }

    public String unavailableReason(String id) {
      return controller.unavailableReason(id);
    }

    public void run(String id) {
      controller.run(id);
    }

    public void close() {
      controller.close();
    }

    public Proposal proposal() {
      return controller.proposal();
    }

    public Review review() {
      return controller.review();
    }

    public JobPreviews previews() {
      return controller.previews();
    }

    public void handoff(AgentHandoff next) {
      controller.handoff(next);
    }

    public String agentTurnUnavailableReason() {
      return controller.agentTurnUnavailableReason();
    }

    public CompletableFuture<ProposalController.AgentTurn> prepareAgentTurn() {
      return controller.prepareAgentTurn();
    }

    public CompletableFuture<String> finishAgentTurn(ProposalController.AgentTurn turn) {
      return controller.finishAgentTurn(turn);
    }

    public CompletableFuture<String> finishAgentTurn(
        ProposalController.AgentTurn turn, BooleanSupplier openComparison) {
      return controller.finishAgentTurn(turn, openComparison);
    }

    public int answersWhileClosingForTest() {
      return controller.answersWhileClosingForTest();
    }

    public DesignHistory.Step lastAcceptanceForTest() {
      return controller.lastAcceptanceForTest();
    }

    public List<AddressChanges.Change> acceptedChangesForTest(DesignHistory.Step step) {
      return controller.acceptedChangesForTest(step);
    }

    public boolean savedDuringACheckForTest(long checkpoint) {
      return controller.savedDuringACheckForTest(checkpoint);
    }

    public void cellsWaitForTest(Duration limit) {
      controller.cellsWaitForTest(limit);
    }

    public void addressCaptureLimitForTest(Duration limit) {
      controller.addressCaptureLimitForTest(limit);
    }

    public List<AddressChanges.Change> addressChangesForTest() {
      return controller.addressChangesForTest();
    }

    public boolean addressesCapturedForTest(long checkpoint) {
      return controller.addressesCapturedForTest(checkpoint);
    }

    public void addressesForTest(AddressSource source) {
      controller.addressesForTest(source(source));
    }

    public void holdWorkerForTest(CompletableFuture<Void> release) {
      controller.holdWorkerForTest(release);
    }

    public void afterWorkerForTest(Runnable task) {
      controller.afterWorkerForTest(task);
    }

    public void afterKeepCommitForTest(Runnable task) {
      controller.afterKeepCommitForTest(task);
    }

    public void jobsForTest(JobClient client) {
      controller.jobsForTest(client);
    }

    public void jobChoiceForTest(Function<String, Optional<String>> next) {
      controller.jobChoiceForTest(next::apply);
    }

    public void cellsForTest(CellsSource source) {
      controller.cellsForTest(source::path);
    }

    public void confirmationForTest(Confirmation next) {
      controller.confirmationForTest(next::reject);
    }

    public void noticeForTest(Consumer<String> next) {
      controller.noticeForTest(next);
    }

    public void recoveryForTest(
        Function<List<CheckpointStore.Saved>, Optional<Long>> choice,
        java.util.function.BiPredicate<CheckpointStore.Recovery, Long> confirmation) {
      controller.recoveryForTest(choice::apply, confirmation::test);
    }

    public void staleSolveForTest(Function<Invocation, StaleSolveEvents.Outcome> runner) {
      controller.staleSolveForTest(runner);
    }

    public void setBindingsForTest(Function<String, JobClient.Binding> bindings) {
      controller.setBindingsForTest(bindings);
    }

    public boolean staleSolveCancelledForTest() {
      return controller.staleSolveCancelledForTest();
    }
  }

  /// The Review pane.
  public static final class Pane {
    private final ReviewPane pane;

    private Pane(ReviewPane pane) {
      this.pane = pane;
    }

    /// The pane as a component, for finding, sizing and painting it.
    public JComponent component() {
      return pane;
    }

    public Files files() {
      return new Files(pane.proposalFiles);
    }

    public boolean showingAgent() {
      return pane.showingAgent();
    }

    public boolean showingCheckpoint() {
      return pane.showingCheckpoint();
    }

    public Review.FileDiff checkpointFile() {
      return pane.checkpointFile();
    }

    public AddressList addresses() {
      return pane.addresses();
    }

    public JButton button(String actionId) {
      return pane.button(actionId);
    }

    public ChangeTree changeTree() {
      return pane.changeTree();
    }

    public JTextArea commentArea() {
      return pane.commentArea();
    }

    public DiffView diffView() {
      return pane.diffView();
    }

    public JList<Review.FileDiff> fileList() {
      return pane.fileList();
    }

    public JList<Finding> findingList() {
      return pane.findingList();
    }

    public JTabbedPane tabs() {
      return pane.tabs();
    }

    public Review review() {
      return pane.review();
    }

    /// The name of what the 3D view shows: `CHANGES`, `BEFORE` or `AFTER`.
    public String view() {
      return pane.view().name();
    }

    public void chooseView(String view) {
      pane.chooseView(ReviewView.valueOf(view));
    }

    public void selectFile(String path) {
      pane.selectFile(path);
    }

    public void selectElementQuietly(String element) {
      pane.selectElementQuietly(element);
    }

    public void selectCellsQuietly(String element, DesignChanges.CellChange cells) {
      pane.selectCellsQuietly(element, cells);
    }

    public void showChangesTab() {
      pane.showChangesTab();
    }

    public void showNone(boolean checkpoint) {
      pane.showNone(checkpoint);
    }

    public void showAcceptedSolve(Proposal.AcceptedSolve solve) {
      pane.showAcceptedSolve(solve);
    }

    public void showAgentReview(Review review) {
      pane.showReview(review, ReviewPane.Source.AGENT);
    }

    public void setFindings(List<Finding> findings) {
      pane.setFindings(findings);
    }
  }

  /// The pane's list of proposed files.
  public static final class Files {
    private final ProposalFiles files;

    private Files(ProposalFiles files) {
      this.files = files;
    }

    public List<Review.FileDiff> pending() {
      return files.pending();
    }

    public JComponent diff() {
      return files.diff();
    }

    public Review.FileDiff selectedFile() {
      return files.selectedFile();
    }

    public String selectedPath() {
      return files.selectedPath();
    }

    public Review.FileDiff selectedRow() {
      return files.selectedRow();
    }
  }

  /// The review's marks and picks in a 3D view.
  public static final class Scene {
    private final ReviewScene scene;

    private Scene(ReviewScene scene) {
      this.scene = scene;
    }

    public void onPick(Predicate<ChangeTree.Target> selector) {
      scene.onPick(selector);
    }

    /// Shows the changes of `review` with its cells marked as under review.
    public void showChanges(Review review) {
      scene.show(ReviewView.CHANGES, review, ReviewScene.CellNotice.IN_REVIEW);
    }

    public void close() {
      scene.close();
    }
  }

  /// A Review pane on its own, with no window: actions do nothing and Accept is blocked by
  /// `acceptNotice`, as an open design file blocks a review set, or not blocked when it is null.
  /// Call on the event thread.
  static ReviewPane newPane(String acceptNotice) {
    var context =
        new ActionContext() {
          @Override
          public void run(String id) {}

          @Override
          public String commandLine(String id) {
            return null;
          }

          @Override
          public void status(String text) {}

          @Override
          public String unavailableReason(String id) {
            return ProposalController.ACCEPT.equals(id) ? acceptNotice : null;
          }
        };
    return new ReviewPane(
        context,
        new ReviewPane.Host() {
          @Override
          public void openProposedKit(java.nio.file.Path file) {}

          @Override
          public void changeSelected(ChangeTree.Target t) {}

          @Override
          public void changeActivated(ChangeTree.Target t) {}

          @Override
          public void fileActivated(Review.FileDiff file, int line) {}

          @Override
          public void findingActivated(Finding finding) {}

          @Override
          public void relatedActivated(LanguageServer.Diagnostic diagnostic, FindingPlace place) {}

          @Override
          public void viewChosen(ReviewView view) {}

          @Override
          public void addressSelected(AddressChanges.Change change) {}

          @Override
          public String setAcceptNotice() {
            return acceptNotice;
          }
        });
  }
}
