package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.shapes.AddressFixtures.areas;
import static org.assemblyengine.studio.shapes.AddressFixtures.reply;
import static org.assemblyengine.studio.shapes.AddressFixtures.span;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.AWTEvent;
import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.Dimension;
import java.awt.EventQueue;
import java.awt.KeyboardFocusManager;
import java.awt.Toolkit;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.beans.PropertyChangeListener;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.MenuEvent;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.CommandPaletteTest;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace.Point;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.DemoSiteFixture;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.extensions.ExtensionCalls;
import org.assemblyengine.studio.kits.FakeKitEngine;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.dock.PaneSpec;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.extension.ExtensionJobs;
import org.assemblyengine.studio.workspace.extension.ExtensionTestHooks;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.review.JobPreviews;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.assemblyengine.studio.workspace.run.JobReport;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/// A solver job's result reviewed as a proposal in a window on a local site: the preview that
/// presents the Engine's guarded solve and checks accept, reject and checkpoint undo. The Engine's
/// replies are the composed recordings of `demo/serve/job.jsonl`.
class JobResultWorkspaceTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final Path CHANGES = ROOT.resolve("demo/changes/neotrains-east");
  private static final String BEFORE_CELLS = ".ae/scene/cells/" + "aa".repeat(32) + ".json";
  private static final String AFTER_CELLS = ".ae/scene/cells/" + "bb".repeat(32) + ".json";

  @TempDir Path temp;
  private Path site;
  private StudioPreferences preferences;
  private DemoSite model;
  private WorkspaceView view;
  private SessionOperations operations;
  private JobSite.Channel channel;
  private final AtomicReference<String> cellsPath = new AtomicReference<>(BEFORE_CELLS);
  private Supplier<DemoSite> models = () -> DemoSite.openLocal(site);
  private final AtomicReference<String> chosen = new AtomicReference<>(JobSite.DONE);

  private static final byte[] KIT =
      "# a wall\nstone=s wood=w\n[wall]\nleft |s.| right\n".getBytes(StandardCharsets.UTF_8);
  private static final byte[] NOTE = "what was read\n".getBytes(StandardCharsets.UTF_8);
  private static final String GUARD =
      """

      protection copied {
        box = { min = [10, 4, 2] max = [14, 6, 5] }
      }
      """;

  @BeforeEach
  void open() throws Exception {
    site = JobSite.create(temp);
    Files.createDirectories(site.resolve(".ae/scene/cells"));
    Files.copy(CHANGES.resolve("before.json"), site.resolve(BEFORE_CELLS));
    Files.copy(CHANGES.resolve("after.json"), site.resolve(AFTER_CELLS));
    preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    preferences.setSiteTrust(site, false);
    openWindow(false);
  }

  private void openWindow(boolean discardFails) throws Exception {
    openWindow(discardFails, Theme.DARK);
  }

  private void openWindow(boolean discardFails, Theme theme) throws Exception {
    channel = JobSite.channel(site, discardFails);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      model = models.get();
      var runs = new MutationRuns();
      operations = new SessionOperations();
      view =
          WorkspaceView.of(model)
              .changeTheme(nextTheme -> {})
              .preferences(preferences)
              .mutationRuns(runs)
              .operations(operations)
              .engine(WorkspaceEngine.none())
              .build();
      proposals(view.proposals()).cellsForTest(cellsPath::get);
      proposals(view.proposals()).noticeForTest(text -> {});
      proposals(view.proposals()).confirmationForTest((plan, unsaved) -> true);
      channel.follow(model.lsp()::connectionGeneration);
      proposals(view.proposals()).jobsForTest(new JobClient(channel));
      proposals(view.proposals()).jobChoiceForTest(suggested -> Optional.of(chosen.get()));
      view.view3dPane().setSize(800, 520);
    });
    WorkspaceTestSupport.awaitLoaded(view);
    until(() -> ui(() -> proposals(view.proposals()).proposal() != null));
    SwingUtilities.invokeAndWait(() -> {
      assertNull(view.unavailableReason("job.preview-result"));
      view.proposals().jobStarted(JobSite.DONE, "org.example.solver", JobSite.BINDING);
    });
  }

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(view::dispose);
  }

  /// Whether the proposal and the editor's file operations have both finished. A file operation is
  /// pending until its worker has exited, which can trail the result it published, and a command
  /// pressed before then is refused with "Wait for the current file operation."
  private boolean settled() throws Exception {
    return ui(() -> !proposals(view.proposals()).busy() && !operations.pending());
  }

  private void until(WorkspaceStateTestSupport.Condition condition) throws Exception {
    until("finish the current step", condition);
  }

  private void until(String stage, WorkspaceStateTestSupport.Condition condition) throws Exception {
    if (WorkspaceStateTestSupport.await(view, Duration.ofSeconds(20), condition)) return;
    throw new AssertionError(
        "Timed out waiting to "
            + stage
            + ". Status: "
            + statusText()
            + ". Workspace: "
            + ui(this::solveAdmission));
  }

  private String solveAdmission() {
    var button = solveAcceptButton();
    return "review open="
        + view.proposals().isOpen()
        + ", proposal busy="
        + proposals(view.proposals()).busy()
        + ", editor busy="
        + view.editorPanel().isBusy()
        + ", file operation pending="
        + operations.pending()
        + ", Accept reason="
        + view.unavailableReason(ProposalController.ACCEPT)
        + ", button="
        + (button == null ? "absent" : button.getText() + " (enabled=" + button.isEnabled() + ")");
  }

  private JButton solveAcceptButton() {
    return component(
        proposals(view.proposals()).pane().component(), JButton.class, "reviewSolveAccept");
  }

  private <T> T ui(Supplier<T> read) throws Exception {
    var out = new AtomicReference<T>();
    SwingUtilities.invokeAndWait(() -> out.set(read.get()));
    return out.get();
  }

  private String reason(String id) throws Exception {
    return ui(() -> view.unavailableReason(id));
  }

  /// Checks availability and dispatches on the same EDT turn.
  private void runWhenAvailable(String id) throws Exception {
    runWhenAvailable(id, () -> view.run(id));
  }

  private void runWhenAvailable(String id, Runnable action) throws Exception {
    until(
        "run " + id,
        () ->
            ui(() -> {
              if (view.unavailableReason(id) != null) return false;
              action.run();
              return true;
            }));
  }

  private void step(String id) throws Exception {
    runWhenAvailable(id);
    until("settle after " + id, this::settled);
  }

  private JLabel solveConfirmation() {
    return component(view.statusBar(), JLabel.class, "solveAcceptanceComplete");
  }

  private JLabel solveProgress() {
    return component(view.statusBar(), JLabel.class, "solveAcceptanceProgress");
  }

  private void assertSaving(JButton accept) {
    var progress = solveProgress();
    assertNotNull(progress, this::solveAdmission);
    assertEquals("Saving solve files.", progress.getText(), this::solveAdmission);
    assertEquals("Saving", accept.getText());
    BlockedButtons.assertInert(accept);
    assertNull(solveConfirmation());
  }

  private void acceptSolve() throws Exception {
    runWhenAvailable("proposal.accept");
    awaitSolveAcceptance();
  }

  private void awaitSolveAcceptance() throws Exception {
    until("show Solve accepted", () -> ui(this::solveConfirmation) != null);
    until("release the accepted solve's file operation", this::settled);
  }

  /// Previews the job and waits until the review of its changes is on screen.
  private void preview(String job) throws Exception {
    chosen.set(job);
    step("job.preview-result");
    until("show the solve review", () -> ui(() -> view.proposals().isOpen()));
  }

  private String read(String path) throws Exception {
    return Files.readString(site.resolve(path), StandardCharsets.UTF_8);
  }

  private String statusText() throws Exception {
    return ui(() -> {
      var text = new StringBuilder();
      collect(view.statusBar(), text);
      return text.toString();
    });
  }

  /// The status bar without its link to an open review, which a closed workspace drops whenever it
  /// next refreshes: before the late answer or after it.
  private String closedStatusText() throws Exception {
    return statusText().replace("Proposal open | ", "");
  }

  private void awaitStatus(String expected) throws Exception {
    var shown = new CompletableFuture<Void>();
    var label = ui(() -> component(view.statusBar(), JLabel.class, "statusMessage"));
    Runnable check =
        () -> {
          if (label.getText().contains(expected)) shown.complete(null);
        };
    PropertyChangeListener observe = event -> check.run();
    SwingUtilities.invokeAndWait(() -> {
      label.addPropertyChangeListener("text", observe);
      check.run();
    });
    try {
      shown.get(20, TimeUnit.SECONDS);
    } catch (TimeoutException timeout) {
      throw new AssertionError(
          "Expected status containing " + expected + ". Shown: " + statusText(), timeout);
    } finally {
      SwingUtilities.invokeAndWait(() -> label.removePropertyChangeListener("text", observe));
    }
  }

  private static void collect(Component root, StringBuilder text) {
    if (root instanceof JLabel label && label.getText() != null && !label.getText().isEmpty())
      text.append(label.getText()).append(" | ");
    if (root instanceof Container container)
      for (var child : container.getComponents()) collect(child, text);
  }

  private String paneText(String name) throws Exception {
    return ui(() -> {
      var found = new ArrayList<String>();
      find(proposals(view.proposals()).pane().component(), name, found);
      return String.join("\n", found);
    });
  }

  private static void find(Component root, String name, List<String> found) {
    // A pane holds a panel for each card, and the one not shown keeps what it showed last.
    if (name.equals(root.getName())
        && root instanceof JTextComponent text
        && !text.getText().isEmpty()) found.add(text.getText());
    if (name.equals(root.getName()) && root instanceof JLabel label && !label.getText().isEmpty())
      found.add(label.getText());
    if (root instanceof Container container)
      for (var child : container.getComponents()) find(child, name, found);
  }

  private static <T extends Component> T component(Component root, Class<T> type, String name) {
    if (type.isInstance(root) && (name == null || name.equals(root.getName())))
      return type.cast(root);
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var match = component(child, type, name);
        if (match != null) return match;
      }
    return null;
  }

  @Test
  void reviewListsTheProposedFileWithoutChangingTheSite() throws Exception {
    preview(JobSite.DONE);
    var files = paneText("solveFilePath");
    assertTrue(files.contains(JobSite.DATA), files);
    assertEquals("New", paneText("solveFileStatus"));
    assertFalse(Files.exists(site.resolve(JobSite.DATA)));
    assertArrayEquals(JobSite.BYTES, Files.readAllBytes(site.resolve(JobSite.SOLUTION)));
    assertEquals(JobSite.BEFORE, read("decks.ae"));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void solveReviewShowsProposedBeforeAndRestoresTheSavedResult(Theme theme) throws Exception {
    if (theme != Theme.DARK) {
      SwingUtilities.invokeAndWait(view::dispose);
      openWindow(false, theme);
    }
    var review = new SolveComparison(theme);
    review.openInPlan();
    review.assertProposedThenBefore();
    review.acceptProposed();
    review.undoFromElevation();
    review.rejectFromElevation();
  }

  // Plant: the boxes of what Accept would add stay drawn on the side that shows the last accepted
  // solve, where nothing has been added.
  @Test
  void proposedBoxesAreNotDrawnOnTheBeforeSide() throws Exception {
    channel.offerDesignEdit(site, GUARD);
    var result = new JobClient(channel).result(JobSite.DONE).get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(
        () -> prepareComparison(result, comparisonAt(4, side -> {}), new ArrayList<>()));
    awaitSolveReview();
    assertNotNull(ui(() -> view.view3dPane().proposedBoxesForTest()));

    SwingUtilities.invokeAndWait(() -> previewButton("solvePreviewBefore").doClick());
    assertNull(ui(() -> view.view3dPane().proposedBoxesForTest()));

    SwingUtilities.invokeAndWait(() -> previewButton("solvePreviewProposed").doClick());
    assertNotNull(ui(() -> view.view3dPane().proposedBoxesForTest()));
  }

  private final class SolveComparison {
    private static final String SUMMARY = "Cut 12 cells (+12) · Fill 20 cells (no change)";
    private static final String NEAREST_CHANGE = "view.nearest-changed-layer";
    private final Theme theme;
    private final Path data = site.resolve(JobSite.DATA);
    private final byte[] saved = {9, 8, 7};
    private final JobClient.Result result;
    private final List<Jobs.PreviewSide> shown = new ArrayList<>();
    private final List<String> decisions = new ArrayList<>();
    private final Dimension paneSize = new Dimension(340, 680);
    private final Dimension workspaceSize = new Dimension(1440, 900);
    private final ReviewTestHooks.Pane pane = proposals(view.proposals()).pane();
    private final View3dPane preview = view.view3dPane();
    private final SchematicView slice = preview.sliceView();
    private final Jobs.Preview comparison =
        new Jobs.Preview(
            overlay("Last solve, before your changes", "earth-fill-muted", 6),
            overlay("Proposed", "earth-cut", 7),
            SUMMARY,
            "Cut 12 (+12) · Fill 20",
            shown::add);

    private SolveComparison(Theme theme) throws Exception {
      this.theme = theme;
      Files.createDirectories(data.getParent());
      Files.write(data, saved);
      // The guarded result must bind to the saved bytes this scenario will later undo to.
      channel.enableStore(site);
      result = new JobClient(channel).result(JobSite.DONE).get(5, TimeUnit.SECONDS);
    }

    private void openInPlan() throws Exception {
      SwingUtilities.invokeAndWait(() -> {
        preview.setMode(ViewMode.PLAN);
        preview.restoreSlices(new SiteState.Slice(41, null), new SiteState.Slice(4, null));
        prepareComparison(result, comparison, decisions);
      });
      awaitSolveReview();
    }

    private void assertProposedThenBefore() throws Exception {
      var proposedButton = component(pane.component(), JToggleButton.class, "solvePreviewProposed");
      var beforeButton = component(pane.component(), JToggleButton.class, "solvePreviewBefore");
      assertTrue(ui(proposedButton::isSelected));
      assertEquals("Before: last accepted solve", ui(beforeButton::getText));
      assertEquals("Proposed: this solve", ui(proposedButton::getText));
      assertEquals(List.of(Jobs.PreviewSide.PROPOSED), shown);
      assertEquals(ViewMode.PLAN, ui(preview::mode));
      assertEquals(41, ui(slice::layerY));
      assertEquals(4, ui(slice::sectionZ));
      assertArrayEquals(saved, Files.readAllBytes(data));
      ReviewScreenshotTest.shoot("solve-workspace-proposed", theme, view, workspaceSize);
      assertNull(reason(NEAREST_CHANGE));
      SwingUtilities.invokeAndWait(() -> view.run(NEAREST_CHANGE));
      ReviewScreenshotTest.shoot("solve-preview-proposed", theme, pane.component(), paneSize);

      SwingUtilities.invokeAndWait(() -> clickAt(pane.component(), beforeButton, paneSize));
      assertTrue(ui(beforeButton::isSelected));
      assertEquals(List.of(Jobs.PreviewSide.PROPOSED, Jobs.PreviewSide.BEFORE), shown);
      assertEquals(42, ui(slice::layerY));
      ReviewScreenshotTest.shoot("solve-workspace-before", theme, view, workspaceSize);
      ReviewScreenshotTest.shoot("solve-preview-before", theme, pane.component(), paneSize);
    }

    private void acceptProposed() throws Exception {
      SwingUtilities.invokeAndWait(() -> {
        assertSummaryFitsNarrowPanes();
        var proposed = component(pane.component(), JToggleButton.class, "solvePreviewProposed");
        clickAt(pane.component(), proposed, paneSize);
        assertTrue(proposed.isSelected());
      });
      var frame = new AtomicReference<BufferedImage>();
      until(
          "click the enabled Accept button and show saving",
          () ->
              ui(() -> {
                var accept = solveAcceptButton();
                if (view.unavailableReason(ProposalController.ACCEPT) != null
                    || !Buttons.acts(accept)) return false;
                // Admission, the mouse click and capture share one event thread turn. A watcher or
                // a
                // design check can hold admission, and editor completion cannot overtake the
                // capture.
                frame.set(
                    ReviewScreenshotTest.capture(
                        view,
                        workspaceSize,
                        () -> {
                          assertTrue(
                              Buttons.acts(accept), JobResultWorkspaceTest.this::solveAdmission);
                          clickAt(view, accept, workspaceSize);
                          assertSaving(accept);
                        }));
                return true;
              }));
      ReviewScreenshotTest.writeCapture("solve-accept-saving", theme, frame.get());
      awaitSolveAcceptance();
      assertEquals(List.of("accepted"), decisions);
      assertNotNull(reason(ProposalController.TOGGLE_PREVIEW));
      assertArrayEquals(JobSite.BYTES, Files.readAllBytes(data));
      assertEquals(42, ui(slice::layerY));
      ReviewScreenshotTest.shoot("solve-accepted-confirmation", theme, view, workspaceSize);
      assertTrue(statusText().contains("Solve accepted."));
    }

    private void assertSummaryFitsNarrowPanes() {
      var summary = component(pane.component(), JTextComponent.class, "solvePreviewSummary");
      var report = ExtensionUiFixture.named(pane.component(), "reviewJob");
      for (int width : List.of(300, 340)) {
        pane.component().setSize(width, paneSize.height);
        layout(pane.component());
        assertTrue(summary.isVisible());
        assertEquals(SUMMARY, summary.getText());
        assertTrue(
            summary.getHeight() >= summary.getPreferredSize().height,
            () -> "Summary is clipped at " + width + " px");
        assertEquals(SUMMARY, summary.getAccessibleContext().getAccessibleName());
        var summaryBounds =
            SwingUtilities.convertRectangle(
                summary.getParent(), summary.getBounds(), pane.component());
        var reportBounds =
            SwingUtilities.convertRectangle(
                report.getParent(), report.getBounds(), pane.component());
        assertTrue(summaryBounds.getMaxY() <= reportBounds.y);
      }
    }

    private void undoFromElevation() throws Exception {
      SwingUtilities.invokeAndWait(() -> {
        slice.setLayerY(40);
        preview.setMode(ViewMode.ELEVATION);
        slice.setSectionZ(3);
      });
      SwingUtilities.invokeAndWait(() ->
          clickAt(
              view, component(view.statusBar(), JButton.class, "statusUndoSolve"), workspaceSize));
      until("restore the saved solve", JobResultWorkspaceTest.this::settled);
      assertArrayEquals(saved, Files.readAllBytes(data));
      assertEquals(40, ui(slice::layerY));
      assertEquals(3, ui(slice::sectionZ));
      assertEquals(ViewMode.ELEVATION, ui(preview::mode));
      assertNotNull(reason(ProposalController.TOGGLE_PREVIEW));
    }

    private void rejectFromElevation() throws Exception {
      SwingUtilities.invokeAndWait(() -> prepareComparison(result, comparison, decisions));
      awaitSolveReview();
      assertEquals(3, ui(slice::sectionZ));
      assertNull(reason(NEAREST_CHANGE));
      SwingUtilities.invokeAndWait(() -> view.run(NEAREST_CHANGE));
      assertEquals(5, ui(slice::sectionZ));
      SwingUtilities.invokeAndWait(() ->
          clickAt(
              pane.component(),
              component(pane.component(), JButton.class, "reviewSolveReject"),
              paneSize));
      until(
          "close the rejected solve review",
          () -> ui(() -> !view.proposals().isOpen()) && settled());
      assertEquals(List.of("accepted", "rejected"), decisions);
      assertNotNull(reason(ProposalController.TOGGLE_PREVIEW));
      assertArrayEquals(saved, Files.readAllBytes(data));
      assertEquals(40, ui(slice::layerY));
      assertEquals(5, ui(slice::sectionZ));
    }
  }

  private void awaitSolveReview() throws Exception {
    until(this::settled);
    assertTrue(ui(() -> view.proposals().isOpen()), statusText());
  }

  /// The stub extension prepares the same guarded proposed data a loaded module receives.
  private void prepareComparison(
      JobClient.Result result, Jobs.Preview comparison, List<String> decisions) {
    var proposals = proposals(view.proposals());
    proposals.jobStarted(JobSite.DONE, "org.example.solver", JobSite.BINDING);
    var generation = model.lsp().connectionGeneration();
    Jobs.ProposedData data = proposals.previews().offer("org.example.solver", result, generation);
    data.preparePreview(() -> {
      assertFalse(SwingUtilities.isEventDispatchThread());
      assertArrayEquals(JobSite.BYTES, data.read(64));
      return comparison;
    });
    data.onDecision(decisions::add);
    proposals.offerJob(JobSite.DONE);
  }

  // Plant: a preview's pick run outside the boundary for calls into the module that made it.
  @Test
  void aPickInASolvePreviewThatThrowsIsReportedAsTheExtensions() throws Exception {
    channel.enableStore(site);
    var result = new JobClient(channel).result(JobSite.DONE).get(5, TimeUnit.SECONDS);
    var item =
        new Viewport.Pickable(
            List.of(
                new Viewport.Line(
                    new Point(400, 42, 5), new Point(404, 42, 5), "cad-snap", "stroke-selection")),
            "Fail",
            () -> {
              throw new IllegalStateException("The module refused");
            });
    var preview = new Viewport.Overlay(List.of(item));
    var reported = new ArrayList<String>();
    var listening =
        ExtensionCalls.listen("org.example.solver", notice -> reported.add(notice.message()));
    try {
      SwingUtilities.invokeAndWait(() -> {
        var pane = view.view3dPane();
        pane.setMode(ViewMode.PLAN);
        pane.restoreSlices(new SiteState.Slice(42, null), new SiteState.Slice(5, null));
        prepareComparison(
            result,
            new Jobs.Preview(preview, preview, "One item", "One item", side -> {}),
            new ArrayList<>());
      });
      awaitSolveReview();
      SwingUtilities.invokeAndWait(() -> {
        var slice = view.view3dPane().sliceView();
        slice.setSize(600, 400);
        var image = new BufferedImage(600, 400, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        slice.paint(graphics);
        graphics.dispose();
        var on = slice.shapePixel(402, 42, 5.0);
        int x = (int) Math.round(on[0]);
        int y = (int) Math.round(on[1]);
        for (int id : List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED))
          slice.dispatchEvent(new MouseEvent(slice, id, 1, 0, x, y, 1, false, MouseEvent.BUTTON1));
        assertEquals(
            List.of("org.example.solver couldn’t finish the action."), reported, "picked once");
      });
    } finally {
      listening.close();
    }
  }

  private static Viewport.Overlay overlay(String caption, String token, int x) {
    var column = new Viewport.ShadedColumn(new Point(x, 42, 5), new Point(x + 1, 43, 6), token);
    return new Viewport.Overlay(
        List.of(column), List.of(new Viewport.LegendEntry("Changed cells", token)), caption);
  }

  private static void clickAt(Container pane, Component target, Dimension size) {
    pane.setSize(size);
    layout(pane);
    layout(pane);
    var point =
        SwingUtilities.convertPoint(target, target.getWidth() / 2, target.getHeight() / 2, pane);
    var hit = SwingUtilities.getDeepestComponentAt(pane, point.x, point.y);
    assertNotNull(hit, target.getName());
    assertTrue(hit == target || SwingUtilities.isDescendingFrom(hit, target), target.getName());
    var local = SwingUtilities.convertPoint(pane, point, hit);
    for (int id :
        List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED))
      hit.dispatchEvent(
          new MouseEvent(hit, id, 1, 0, local.x, local.y, 1, false, MouseEvent.BUTTON1));
  }

  private static void layout(Component component) {
    if (component instanceof Container container) {
      container.doLayout();
      for (var child : container.getComponents()) layout(child);
    }
  }

  @Test
  void missingStagedBytesDoNotHideAnEarlierDesignRefusalInReview() throws Exception {
    Files.writeString(site.resolve("decks.ae"), "external");
    Files.delete(site.resolve(JobSite.SOLUTION));
    preview(JobSite.DONE);
    assertEquals("Missing", paneText("solveFileStatus"));
    step("proposal.accept");
    assertTrue(statusText().contains("The saved design file changed."), statusText());
    assertFalse(Files.exists(site.resolve(JobSite.DATA)));
    assertEquals("external", read("decks.ae"));
  }

  @Test
  void aMissingProposedFileShowsAPlainRefusalAndOffersExactDetails() throws Exception {
    var result = new JobClient(channel).result(JobSite.DONE).get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      offerComparison(result).preparePreview(() -> comparisonAt(42, ignored -> {}));
      view.proposals().offerJob(JobSite.DONE);
    });
    awaitSolveReview();
    assertNull(reason(ProposalController.TOGGLE_PREVIEW));
    Files.delete(site.resolve(JobSite.SOLUTION));
    SwingUtilities.invokeAndWait(() -> view.status("Previous status."));
    step("proposal.accept");
    assertComparisonCleared();

    var headline = statusText();
    assertTrue(headline.contains("Studio couldn’t accept the solve for crossing."), headline);
    assertTrue(headline.contains("A proposed file is missing or changed."), headline);
    assertFalse(headline.contains(JobSite.SOLUTION), headline);
    assertFalse(headline.contains("IOException"), headline);
    assertFalse(headline.contains("Previous status."), headline);
    SwingUtilities.invokeAndWait(() -> {
      var details = component(view.statusBar(), JButton.class, "statusRecovery");
      assertTrue(details.isVisible());
      assertEquals("Details", details.getText());
      assertEquals("status.details", details.getActionCommand());
      assertTrue(view.proposals().isOpen());
      assertNull(solveProgress());
      assertNull(solveConfirmation());
      assertNotNull(view.unavailableReason("proposal.undo-accept"));
    });
    assertFalse(Files.exists(site.resolve(JobSite.DATA)));
    assertFalse(channel.methods().contains("ae/job/discard"));
    assertEquals(JobSite.BEFORE, read("decks.ae"));
  }

  // Plant: a checkpoint of the solved files alone leaves the design edit in place after the undo.
  @Test
  void anOfferThatEditsADesignFileIsAcceptedWithItAndUndoneWithIt() throws Exception {
    channel.offerDesignEdit(site);
    preview(JobSite.DONE);
    assertEquals(JobSite.BEFORE, read("decks.ae"), "a review writes nothing");
    assertEquals("New\nEdits design", paneText("solveFileStatus"));
    assertEquals(List.of("\n" + JobSite.BEFORE), proposedTexts());

    acceptSolve();

    assertEquals("\n" + JobSite.BEFORE, read("decks.ae"));
    assertTrue(Files.exists(site.resolve(JobSite.DATA)));
    runWhenAvailable(ReviewTestHooks.UNDO_ACCEPT);
    until(() -> !Files.exists(site.resolve(JobSite.DATA)) && settled());
    assertEquals(JobSite.BEFORE, read("decks.ae"));
  }

  // Plants: a step that takes the saved text from the tab expects what the tab held before the
  // accept wrote, and a tab that reads the write as typing asks about it before it undoes.
  @Test
  void anAcceptedEditToADesignOpenInATabIsUndoneAndRedone() throws Exception {
    openVersionedDesign();
    startedJobForTheDesign();
    channel.offerDesignEdit(site);
    channel.madeFromOpenText();
    preview(JobSite.DONE);
    acceptSolve();
    var written = "\n" + JobSite.BEFORE;
    assertEquals(written, ui(() -> view.editorPanel().currentText()));

    for (boolean redo : List.of(false, true, false)) {
      pressHistory(redo, redo ? "Redo Accept solve" : "Undo Accept solve");
      until(() -> Files.exists(site.resolve(JobSite.DATA)) == redo && settled());
      assertEquals(redo ? written : JobSite.BEFORE, read("decks.ae"));
      assertEquals(redo ? written : JobSite.BEFORE, ui(() -> view.editorPanel().currentText()));
    }
  }

  // Plant: expecting the written text must not pass over text saved after the accept.
  @Test
  void textSavedAfterAnAcceptStillRefusesItsUndo() throws Exception {
    openVersionedDesign();
    startedJobForTheDesign();
    channel.offerDesignEdit(site);
    channel.madeFromOpenText();
    preview(JobSite.DONE);
    acceptSolve();
    var typed = "\n" + JobSite.BEFORE + "# mine\n";
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().selectedEditor().area().append("# mine\n"));
    step("file.save");
    until("save the typed text", () -> typed.equals(read("decks.ae")));

    until(
        "refuse the undo",
        () ->
            ui(() -> view.unavailableReason(ReviewTestHooks.UNDO_ACCEPT)) instanceof String why
                && why.contains("would replace later saved text in decks.ae"));
    assertEquals(typed, read("decks.ae"));
    assertTrue(Files.exists(site.resolve(JobSite.DATA)));
  }

  // Plant: taking the written text without history must not swallow what is typed over it.
  @Test
  void textTypedAfterAnAcceptIsAskedAboutAndUndoneWithIt() throws Exception {
    openVersionedDesign();
    startedJobForTheDesign();
    channel.offerDesignEdit(site);
    channel.madeFromOpenText();
    preview(JobSite.DONE);
    acceptSolve();
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().selectedEditor().area().append("# mine\n"));
    var sheets = observeHistoryConfirmations();

    runWhenAvailable(ReviewTestHooks.UNDO_ACCEPT);

    var confirmation = nextConfirmation(sheets);
    assertEquals(
        "Undoing Accept solve also undoes your later typing in decks.ae.",
        ui(confirmation::headingText));
    SwingUtilities.invokeAndWait(() -> confirmation.primaryButton().doClick(0));
    until(() -> !Files.exists(site.resolve(JobSite.DATA)) && settled());
    assertEquals(JobSite.BEFORE, read("decks.ae"));
    assertEquals(JobSite.BEFORE, ui(() -> view.editorPanel().currentText()));
  }

  // Plant: a step that holds neither the files the offer edits nor what the checkpoint saw change
  // knows nothing of the typing, and Undo takes it without asking.
  @Test
  void textTypedIntoADesignASurveyEditedIsAskedAboutAndUndoneWithIt() throws Exception {
    openVersionedDesign();
    channel.offerSurvey(site, Map.of("data/notes/read.txt", NOTE), GUARD);
    SwingUtilities.invokeAndWait(
        () -> view.proposals().surveyStarted(JobSite.DONE, "org.example.solver", "copy_style"));
    preview(JobSite.DONE);
    acceptSolve();
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().selectedEditor().area().append("# mine\n"));
    var sheets = observeHistoryConfirmations();

    runWhenAvailable(ReviewTestHooks.UNDO_ACCEPT);

    var confirmation = nextConfirmation(sheets);
    assertEquals(
        "Undoing Accept survey also undoes your later typing in decks.ae.",
        ui(confirmation::headingText));
    SwingUtilities.invokeAndWait(() -> confirmation.primaryButton().doClick(0));
    until(() -> !Files.exists(site.resolve("data/notes/read.txt")) && settled());
    assertEquals(JobSite.BEFORE, read("decks.ae"));
    assertEquals(JobSite.BEFORE, ui(() -> view.editorPanel().currentText()));
  }

  /// Opens the design of the offer in a tab, with an engine that has checked the open text.
  private void openVersionedDesign() throws Exception {
    connectSolveStateEngine(site.resolve(JobSite.DATA).toUri().toString());
    var file = Path.of("decks.ae");
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(file));
    until(
        "publish the opened design file's version",
        () -> ui(() -> view.editorPanel().openVersion(file) != null));
  }

  private void startedJobForTheDesign() throws Exception {
    SwingUtilities.invokeAndWait(
        () -> view.proposals().jobStarted(JobSite.DONE, "org.example.solver", JobSite.BINDING));
  }

  /// Presses Undo or Redo in the open tab, which has to name the shared step it moves.
  private void pressHistory(boolean redo, String name) throws Exception {
    until(() -> ui(() -> view.editorPanel().designHistoryReason(redo)) == null);
    SwingUtilities.invokeAndWait(() -> {
      var area = view.editorPanel().selectedEditor().area();
      assertEquals(name, view.historyActionName(redo, area));
      try (var focus = new DesignEditUndoTest.Focus()) {
        focus.press(area, redo ? "edit.redo" : "edit.undo");
      }
    });
  }

  // Plant: a result with no solved file is taken for a broken solve.
  @Test
  void aSurveyIsReviewedAcceptedAndUndone() throws Exception {
    var files = Map.of("data/kits/stone.aekit", KIT, "data/notes/read.txt", NOTE);
    channel.offerSurvey(site, files, GUARD);
    SwingUtilities.invokeAndWait(
        () -> view.proposals().surveyStarted(JobSite.DONE, "org.example.solver", "copy_style"));
    preview(JobSite.DONE);
    assertEquals("Survey Copy Style", paneText("reviewResultTitle"));
    assertEquals("New\nNew\nEdits design", paneText("solveFileStatus"));
    assertEquals(List.of(JobSite.BEFORE + GUARD), proposedTexts());
    assertEquals(List.of("protection copied"), proposedBoxLabels());
    assertEquals(JobSite.BEFORE, read("decks.ae"), "a review writes nothing");
    assertFalse(Files.exists(site.resolve("data/kits/stone.aekit")));

    acceptSolve();

    assertEquals(List.of(), proposedBoxLabels(), "the review ended");
    assertEquals(JobSite.BEFORE + GUARD, read("decks.ae"));
    assertArrayEquals(KIT, Files.readAllBytes(site.resolve("data/kits/stone.aekit")));
    assertArrayEquals(NOTE, Files.readAllBytes(site.resolve("data/notes/read.txt")));
    assertTrue(statusText().contains("Survey accepted."), statusText());
    runWhenAvailable(ReviewTestHooks.UNDO_ACCEPT);
    until(() -> !Files.exists(site.resolve("data/kits/stone.aekit")) && settled());
    assertFalse(Files.exists(site.resolve("data/notes/read.txt")));
    assertEquals(JobSite.BEFORE, read("decks.ae"));
  }

  // Plant: a change heard after a survey started refuses its result, though a survey answers for
  // no element.
  @Test
  void aSurveyIsNotRefusedByALaterDesignChange() throws Exception {
    channel.offerSurvey(site, Map.of("data/notes/read.txt", NOTE), GUARD);
    SwingUtilities.invokeAndWait(
        () -> view.proposals().surveyStarted(JobSite.DONE, "org.example.solver", "copy_style"));
    SwingUtilities.invokeAndWait(() -> view.proposals().designFileChanged(System.nanoTime()));
    preview(JobSite.DONE);

    acceptSolve();

    assertArrayEquals(NOTE, Files.readAllBytes(site.resolve("data/notes/read.txt")));
  }

  // Plant: a change heard while an undo is writing files is not kept, so a result that was asked
  // for before the change can still be accepted.
  @Test
  void aChangeHeardWhileAStepChangesFilesCountsAgainstAnEarlierSolve() throws Exception {
    preview(JobSite.DONE);
    acceptSolve();
    SwingUtilities.invokeAndWait(
        () -> view.proposals().jobStarted(JobSite.DONE, "org.example.solver", JobSite.BINDING));
    var release = ui(() -> EditorTestHooks.holdFileQueue(view.editorPanel()));
    try {
      runWhenAvailable(ReviewTestHooks.UNDO_ACCEPT);
      until("begin the undo", () -> ui(() -> proposals(view.proposals()).changingFiles()));
      SwingUtilities.invokeAndWait(() -> view.proposals().designFileChanged(System.nanoTime()));
    } finally {
      release.run();
    }
    until("finish the undo", () -> settled() && !Files.exists(site.resolve(JobSite.DATA)));

    preview(JobSite.DONE);

    var refusal = reason(ProposalController.ACCEPT);
    assertTrue(refusal != null && refusal.contains("design changed"), () -> "" + refusal);
  }

  // Plant: a module is given a survey's files under other names, past its own limit, or after
  // another writer changed one.
  @Test
  void aModuleReadsTheFilesASurveyProposes() throws Exception {
    var files = Map.of("data/kits/stone.aekit", KIT, "data/notes/read.txt", NOTE);
    channel.offerSurvey(site, files, GUARD);
    SwingUtilities.invokeAndWait(
        () -> view.proposals().surveyStarted(JobSite.DONE, "org.example.solver", "copy_style"));
    var result = new JobClient(channel).result(JobSite.DONE).get(5, TimeUnit.SECONDS);
    var data = ui(() -> offerComparison(result));

    assertEquals(List.of("data/kits/stone.aekit", "data/notes/read.txt"), data.files());
    assertArrayEquals(NOTE, data.read("data/notes/read.txt", NOTE.length));
    assertThrows(IOException.class, () -> data.read("data/notes/read.txt", NOTE.length - 1));
    var unknown = assertThrows(IllegalArgumentException.class, () -> data.read("decks.ae", 1024));
    assertEquals("This result proposes no file at decks.ae.", unknown.getMessage());
    assertThrows(IOException.class, () -> data.read(1024), "a survey proposes no solved file");

    var staged = site.resolve(JobSite.SOLUTION).resolveSibling("1-read.txt");
    Files.writeString(staged, "changed");
    var changed = assertThrows(IOException.class, () -> data.read("data/notes/read.txt", 1024));
    assertEquals("The proposed file changed. Run the survey again.", changed.getMessage());
  }

  // Plant: an error while the edit is read leaves "Nothing to review" over an Accept that writes
  // it.
  @Test
  void anEditWithAVeryLongStringIsShownAndOutlined() throws Exception {
    var edit =
        "protection wall {\n  note = \""
            + "s".repeat(20_000)
            + "\"\n  box = { min = [0, 0, 0] max = [1, 1, 1] }\n}\n";
    channel.offerDesignEdit(site, edit);

    preview(JobSite.DONE);

    assertEquals(List.of(edit + JobSite.BEFORE), proposedTexts());
    assertEquals(List.of("protection wall"), proposedBoxLabels());
  }

  // Plant: a review that compares only the files whose edits add or move a block writes a name
  // into a protection that nobody was shown.
  @Test
  void aNameASolveAddsToAProtectionIsShownInItsReview() throws Exception {
    var guard =
        """
        protection wall {
          box = { min = [0, 0, 0] max = [1, 1, 1] }
          allows = [crossing]
        }
        """;
    var named = guard.replace("[crossing]", "[crossing, west_abut]");
    Files.writeString(site.resolve("keep.ae"), guard);
    channel.offerBlockEdit(site.resolve("keep.ae"), 3, named.stripTrailing());

    preview(JobSite.DONE);

    assertEquals("New\nEdits design", paneText("solveFileStatus"));
    assertEquals(List.of(named), proposedTexts());
    assertEquals(List.of(), proposedBoxLabels(), "the box stays where it was");
    acceptSolve();
    assertEquals(named, read("keep.ae"));
  }

  // Plant: an offer counts as open before it is on screen, so a failure between the two leaves
  // Accept writing what nobody was shown.
  @Test
  void aResultThatFailsToShowCannotBeAccepted() throws Exception {
    channel.offerDesignEdit(site);
    var pane = ui(() -> proposals(view.proposals()).pane().component());
    SwingUtilities.invokeAndWait(() -> FailingReview.in(pane));
    chosen.set(JobSite.DONE);

    runWhenAvailable("job.preview-result");

    awaitStatus("Studio couldn’t show this result, so it can’t be accepted. No files changed.");
    assertFalse(ui(() -> view.proposals().isOpen()));
    assertNotNull(reason(ProposalController.ACCEPT));
    assertEquals(JobSite.BEFORE, read("decks.ae"));
    assertFalse(Files.exists(site.resolve(JobSite.DATA)));
  }

  // Plants: asking every tab, or counting text that was unsaved before, takes Survey accepted and
  // its Undo away as soon as Studio sees its own write.
  @ParameterizedTest
  @ValueSource(strings = {"other.ae", "decks.ae"})
  void acceptedStaysBesideTextThatWasUnsavedBefore(String dirty) throws Exception {
    Files.writeString(site.resolve("other.ae"), "# other\n");
    openVersionedDesign();
    channel.offerSurvey(site, Map.of("data/notes/read.txt", NOTE), GUARD);
    SwingUtilities.invokeAndWait(
        () -> view.proposals().surveyStarted(JobSite.DONE, "org.example.solver", "copy_style"));
    typeInto(Path.of(dirty));
    preview(JobSite.DONE);

    acceptSolve();
    SwingUtilities.invokeAndWait(() -> view.proposals().designFileChanged(System.nanoTime()));
    assertNotNull(ui(this::solveConfirmation), "Survey accepted");
    // Undo waits while the tab of a file the accept wrote holds other text.
    if (!dirty.equals("decks.ae"))
      until(
          "offer its Undo",
          () ->
              ui(() -> component(view.statusBar(), JButton.class, "statusUndoSolve").isVisible()));

    // Typing over a file the accept wrote is a change since it.
    typeInto(Path.of("decks.ae"));
    until("take Survey accepted away", () -> ui(this::solveConfirmation) == null);
  }

  // Plant: reading the tabs through the engine throws from every keystroke once it has stopped,
  // which also keeps the typing out of Undo and stops the disk being followed.
  @Test
  void typingAndTheDiskAreStillFollowedWhenTheEngineStopsAfterAnAccept() throws Exception {
    var other = Path.of("other.ae");
    Files.writeString(site.resolve(other), "# other\n");
    openVersionedDesign();
    openTab(other);
    channel.offerSurvey(site, Map.of("data/notes/read.txt", NOTE), GUARD);
    SwingUtilities.invokeAndWait(
        () -> view.proposals().surveyStarted(JobSite.DONE, "org.example.solver", "copy_style"));
    preview(JobSite.DONE);
    acceptSolve();
    SwingUtilities.invokeAndWait(() -> ((LanguageServerSession) model.lsp()).disconnect());

    typeKey('x');
    assertEquals("x# other\n", tabText(other));
    pressKey("edit.undo");
    assertEquals("# other\n", tabText(other));
    assertNotNull(ui(this::solveConfirmation), "Survey accepted");

    Files.writeString(site.resolve(other), "# changed outside\n");
    until("follow the disk", () -> "# changed outside\n".equals(tabText(other)));
  }

  // Plant: the accept is published by asking the engine about the open tabs, so an engine that
  // stopped while the files were written leaves the accept unsaid and its new files unlisted.
  @Test
  void anEngineThatStopsWhileAnAcceptWritesStillEndsInAccepted() throws Exception {
    openVersionedDesign();
    channel.offerSurvey(site, Map.of("data/notes/read.txt", NOTE), GUARD);
    SwingUtilities.invokeAndWait(
        () -> view.proposals().surveyStarted(JobSite.DONE, "org.example.solver", "copy_style"));
    preview(JobSite.DONE);
    var listed = new AtomicInteger();
    SwingUtilities.invokeAndWait(() -> {
      view.stopWatchingSiteForTest();
      view.editorPanel().onSiteFilesChanged(listed::incrementAndGet);
    });
    var written = JobSite.BEFORE + GUARD;
    var lsp = (LanguageServerSession) model.lsp();
    var stop = new StopOnceWritten(site, written, lsp);
    Toolkit.getDefaultToolkit().getSystemEventQueue().push(stop);
    try {
      acceptSolve();
    } finally {
      stop.remove();
    }

    assertTrue(stop.stopped, "the engine stopped before the accept was published");
    assertTrue(statusText().contains("Survey accepted."), statusText());
    assertEquals(written, read("decks.ae"));
    assertEquals(1, listed.get(), "the new file is listed");
  }

  /// Stops the engine before the first event dispatched once the accept has written its files, so
  /// it is stopped by the time the accept is published.
  private static final class StopOnceWritten extends EventQueue {
    private final Path site;
    private final String written;
    private final LanguageServerSession lsp;
    private volatile boolean stopped;

    StopOnceWritten(Path site, String written, LanguageServerSession lsp) {
      this.site = site;
      this.written = written;
      this.lsp = lsp;
    }

    @Override
    protected void dispatchEvent(AWTEvent event) {
      if (!stopped && filesWritten()) {
        stopped = true;
        lsp.disconnect();
      }
      super.dispatchEvent(event);
    }

    private boolean filesWritten() {
      try {
        return Files.exists(site.resolve("data/notes/read.txt"))
            && written.equals(Files.readString(site.resolve("decks.ae")));
      } catch (IOException unreadable) {
        return false;
      }
    }

    void remove() {
      pop();
    }
  }

  // Plant: a file the accept wrote and no tab showed then is taken for changed once one does.
  @ParameterizedTest
  @ValueSource(strings = {"decks.ae", "data/kits/stone.aekit"})
  void openingAFileTheAcceptWroteIsNotAChangeToIt(String opened) throws Exception {
    Files.writeString(site.resolve("other.ae"), "# other\n");
    channel.offerSurvey(
        site, Map.of("data/kits/stone.aekit", KIT, "data/notes/read.txt", NOTE), GUARD);
    SwingUtilities.invokeAndWait(
        () -> view.proposals().surveyStarted(JobSite.DONE, "org.example.solver", "copy_style"));
    preview(JobSite.DONE);
    acceptSolve();

    openTab(Path.of(opened));
    // Typing elsewhere and the watcher each have the accept look at its files again.
    typeInto(Path.of("other.ae"));
    SwingUtilities.invokeAndWait(() -> view.proposals().designFileChanged(System.nanoTime()));
    assertNotNull(ui(this::solveConfirmation), "Survey accepted");

    typeInto(Path.of(opened));
    until("take Survey accepted away", () -> ui(this::solveConfirmation) == null);
  }

  // Plant: the accept put above the typing in a tab that kept its own text is all Cmd+Z reaches
  // there, and once the tab is reloaded it is under the reload, where Undo never gets to it.
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void anAcceptOverUnsavedTextIsUndoneOnceTheTabHoldsWhatItWrote(boolean takeBackTyping)
      throws Exception {
    var file = Path.of("decks.ae");
    openVersionedDesign();
    channel.offerSurvey(site, Map.of("data/notes/read.txt", NOTE), GUARD);
    SwingUtilities.invokeAndWait(
        () -> view.proposals().surveyStarted(JobSite.DONE, "org.example.solver", "copy_style"));
    typeKey('x');
    preview(JobSite.DONE);
    acceptSolve();
    var written = JobSite.BEFORE + GUARD;
    assertEquals("x" + JobSite.BEFORE, tabText(file));
    until(() -> ui(() -> view.unavailableReason(ReviewTestHooks.UNDO_ACCEPT)) != null);

    if (takeBackTyping) {
      pressKey("edit.undo");
      assertEquals(JobSite.BEFORE, tabText(file));
    }
    runWhenAvailable("file.reload-from-disk");
    until("reload the written text", () -> written.equals(tabText(file)));
    // Text typed over it since is not the accept's to replace.
    typeKey('y');
    until(
        "hold Undo back",
        () ->
            ui(() -> view.unavailableReason(ReviewTestHooks.UNDO_ACCEPT)) instanceof String why
                && why.contains("needs decks.ae as it was after the edit"));
    pressKey("edit.undo");
    assertEquals(written, tabText(file));
    runWhenAvailable(ReviewTestHooks.UNDO_ACCEPT);
    until(() -> !Files.exists(site.resolve("data/notes/read.txt")) && settled());
    assertEquals(JobSite.BEFORE, read("decks.ae"));
    assertEquals(JobSite.BEFORE, tabText(file));

    pressHistory(true, "Redo Accept survey");
    until(() -> Files.exists(site.resolve("data/notes/read.txt")) && settled());
    assertEquals(written, read("decks.ae"));
    assertEquals(written, tabText(file));
    if (takeBackTyping) return;

    // The accept is in the tab's history once, above the reload.
    pressHistory(false, "Undo Accept survey");
    until(() -> !Files.exists(site.resolve("data/notes/read.txt")) && settled());
    assertEquals(
        "Undo Reload from disk",
        ui(() -> view.historyActionName(false, view.editorPanel().selectedEditor().area())));
  }

  // Plant: an accept that waits for its tab is put under the reload, which then can't be undone.
  @Test
  void aReloadAfterAnAcceptOverUnsavedTextIsStillUndone() throws Exception {
    var file = Path.of("decks.ae");
    openVersionedDesign();
    channel.offerSurvey(site, Map.of("data/notes/read.txt", NOTE), GUARD);
    SwingUtilities.invokeAndWait(
        () -> view.proposals().surveyStarted(JobSite.DONE, "org.example.solver", "copy_style"));
    typeKey('x');
    preview(JobSite.DONE);
    acceptSolve();
    runWhenAvailable("file.reload-from-disk");
    until("reload the written text", () -> (JobSite.BEFORE + GUARD).equals(tabText(file)));

    pressKey("edit.undo");
    until("bring the typing back", () -> ("x" + JobSite.BEFORE).equals(tabText(file)));
  }

  // Plant: the text an accept wrote goes on standing for what a later step left in the file, and
  // that step's Undo is refused as if it would replace later text.
  @Test
  void anAgentsKeepAfterAnAcceptOfTheSameFileIsStillUndone() throws Exception {
    openVersionedDesign();
    channel.offerSurvey(site, Map.of("data/notes/read.txt", NOTE), GUARD);
    SwingUtilities.invokeAndWait(
        () -> view.proposals().surveyStarted(JobSite.DONE, "org.example.solver", "copy_style"));
    preview(JobSite.DONE);
    acceptSolve();
    var accepted = JobSite.BEFORE + GUARD;
    var review = agentTurn(() -> Files.writeString(site.resolve("decks.ae"), "# agent\n"));
    runWhenAvailable("proposal.accept");
    until("keep the agent's change", () -> ui(() -> !review.isOpen()) && settled());

    runWhenAvailable(ReviewTestHooks.UNDO_ACCEPT);

    until("undo the Keep", () -> accepted.equals(read("decks.ae")) && settled());
  }

  // Plant: a rejected offer leaves its own copy current, and editor history can't get past it.
  @Test
  void aKeptOfferAndASolveAreUndoneAndRedoneAfterARejectedOffer() throws Exception {
    openVersionedDesign();
    var extra = site.resolve("extra.ae");
    // The offer leaves the design alone, so the job still solves the text it was made from.
    var kept = agentTurn(() -> Files.writeString(extra, "# offered\n"));
    runWhenAvailable("proposal.accept");
    until("keep the offer", () -> ui(() -> !kept.isOpen()) && settled());
    startedJobForTheDesign();
    channel.offerDesignEdit(site);
    channel.madeFromOpenText();
    preview(JobSite.DONE);
    acceptSolve();
    var solved = "\n" + JobSite.BEFORE;
    assertEquals(solved, read("decks.ae"));
    var rejected = agentTurn(() -> Files.writeString(extra, "# rejected\n"));
    runWhenAvailable("proposal.reject");
    until(
        "reject the second offer",
        () -> ui(() -> !rejected.isOpen()) && "# offered\n".equals(read("extra.ae")) && settled());

    pressHistory(false, "Undo Accept solve");
    until(() -> JobSite.BEFORE.equals(tabText(Path.of("decks.ae"))) && settled());
    assertEquals(JobSite.BEFORE, read("decks.ae"));
    // The offer left the design alone, so the text's own Undo does not reach its step.
    pressWindowHistory(false, "Undo Keep agent changes");
    until(() -> !Files.exists(extra) && settled());
    pressWindowHistory(true, "Redo Keep agent changes");
    until(() -> Files.exists(extra) && settled());
    assertEquals("# offered\n", read("extra.ae"));
    pressHistory(true, "Redo Accept solve");
    until(() -> solved.equals(tabText(Path.of("decks.ae"))) && settled());
    assertEquals(solved, read("decks.ae"));
  }

  /// Runs the shared step's own Undo or Redo, as the Edit menu does for a step that leaves the open
  /// text alone.
  private void pressWindowHistory(boolean redo, String name) throws Exception {
    until(() -> ui(() -> view.editorPanel().designHistoryReason(redo)) == null);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(name, view.editorPanel().historyName(redo, true));
      view.run(redo ? "edit.redo-workspace-edit" : "edit.undo-workspace-edit");
    });
  }

  private void openTab(Path file) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(file));
    until(
        "open " + file,
        () ->
            ui(() ->
                file.equals(view.editorPanel().currentFile()) && !view.editorPanel().isBusy()));
  }

  private String tabText(Path file) throws Exception {
    return ui(() -> view.editorPanel().openDesignText(file).orElse(null));
  }

  /// Types at the start of the open tab as the keyboard does.
  private void typeKey(char key) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = view.editorPanel().selectedEditor().area();
      area.setCaretPosition(0);
      try (var focus = new DesignEditUndoTest.Focus()) {
        focus.type(area, key);
      }
    });
  }

  private void pressKey(String action) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = view.editorPanel().selectedEditor().area();
      try (var focus = new DesignEditUndoTest.Focus()) {
        focus.press(area, action);
      }
    });
  }

  private void typeInto(Path file) throws Exception {
    typeInto(file, "# typing\n");
  }

  private void typeInto(Path file, String text) throws Exception {
    openTab(file);
    SwingUtilities.invokeAndWait(() -> view.editorPanel().selectedEditor().area().append(text));
  }

  // Plant: telling someone to solve again when the text the result was made from was never saved.
  @Test
  void anEditMadeFromUnsavedTextAsksForASaveInReview() throws Exception {
    var typed = JobSite.BEFORE + "# typed\n";
    Files.writeString(site.resolve("decks.ae"), typed);
    channel.offerSurvey(site, Map.of("data/notes/read.txt", NOTE), GUARD);
    Files.writeString(site.resolve("decks.ae"), JobSite.BEFORE);
    SwingUtilities.invokeAndWait(
        () -> view.proposals().surveyStarted(JobSite.DONE, "org.example.solver", "copy_style"));
    typeInto(Path.of("decks.ae"), "# typed\n");

    preview(JobSite.DONE);

    assertEquals(
        "decks.ae has unsaved text that the result was made from. Save it, then run the survey"
            + " again.",
        paneText("reviewDesignMisfit"));
  }

  // Plant: a survey is a solve again once it is accepted.
  @Test
  void anAcceptedSurveyIsCalledASurveyThroughUndoAndRedo() throws Exception {
    channel.offerSurvey(site, Map.of("data/notes/read.txt", NOTE), GUARD);
    SwingUtilities.invokeAndWait(
        () -> view.proposals().surveyStarted(JobSite.DONE, "org.example.solver", "copy_style"));
    preview(JobSite.DONE);
    acceptSolve();
    assertEquals(
        "Undo Accept survey",
        ui(() -> component(view.statusBar(), JButton.class, "statusUndoSolve").getText()));
    assertEquals(
        "Undo Accept survey", ui(() -> view.actionName(Actions.get(ReviewTestHooks.UNDO_ACCEPT))));

    runWhenAvailable(ReviewTestHooks.UNDO_ACCEPT);
    awaitStatus("Survey undone. The earlier files are back in place.");
    until("settle", this::settled);
    runWhenAvailable("edit.redo-workspace-edit", () -> pressPreviewHistory(true));
    awaitStatus("Survey accepted again.");
  }

  // Plants: an edit or a new file the engine isn't told of, and new files nobody lists again.
  @Test
  void theEngineHearsOfTheFilesASurveyWritesAndNewOnesAreListedAgain() throws Exception {
    var lsp = connectSolveStateEngine(site.resolve(JobSite.DATA).toUri().toString());
    var listed = new AtomicInteger();
    SwingUtilities.invokeAndWait(() -> {
      // Only the accept itself is left to say what it wrote.
      view.stopWatchingSiteForTest();
      view.editorPanel().onSiteFilesChanged(listed::incrementAndGet);
    });
    channel.offerSurvey(site, Map.of("data/notes/read.txt", NOTE), GUARD);
    SwingUtilities.invokeAndWait(
        () -> view.proposals().surveyStarted(JobSite.DONE, "org.example.solver", "copy_style"));
    preview(JobSite.DONE);

    acceptSolve();

    var heard = lsp.request("test/watched", Map.of()).get(5, TimeUnit.SECONDS);
    assertEquals(Map.of("decks.ae", 2L, "read.txt", 1L), heard);
    assertEquals(1, listed.get());
  }

  // Plant: showing the diff of an edit against whatever the file holds now misleads the reviewer.
  @Test
  void anEditThatNoLongerFitsIsSaidSoInPlaceOfItsDiff() throws Exception {
    channel.offerDesignEdit(site);
    Files.writeString(site.resolve("decks.ae"), JobSite.BEFORE + "# mine\n");
    preview(JobSite.DONE);

    assertEquals(List.of(), proposedTexts());
    assertTrue(
        paneProse("reviewDesignMisfit")
            .startsWith("decks.ae is not the text this edit was made for"));
  }

  private List<String> proposedBoxLabels() throws Exception {
    return ui(() -> {
      var boxes = view.view3dPane().proposedBoxesForTest();
      return boxes == null
          ? List.<String>of()
          : boxes.primitives().stream()
              .filter(Viewport.Label.class::isInstance)
              .map(label -> ((Viewport.Label) label).text())
              .toList();
    });
  }

  /// The text after each design comparison of the review, unchanged and added rows.
  private List<String> proposedTexts() throws Exception {
    return ui(() -> {
      var texts = new ArrayList<String>();
      for (var diff : all(proposals(view.proposals()).pane().component(), DiffView.class))
        texts.add(
            diff.diff().rows().stream()
                .filter(row -> row.afterNumber() > 0)
                .map(row -> row.text() + "\n")
                .collect(Collectors.joining()));
      return texts;
    });
  }

  private String paneProse(String name) throws Exception {
    return ui(() ->
        component(proposals(view.proposals()).pane().component(), JTextComponent.class, name)
            .getText());
  }

  private static <T> List<T> all(Component root, Class<T> type) {
    var found = new ArrayList<T>();
    if (type.isInstance(root)) found.add(type.cast(root));
    if (root instanceof Container container)
      for (var child : container.getComponents()) found.addAll(all(child, type));
    return found;
  }

  // Plants: a kit read from where it would be written, a grid that takes paint, a way to a text
  // that isn't there, or a pane that outlives its review.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void aProposedKitOpensReadOnlyFromItsStagedText(Theme theme) throws Exception {
    var engine = new FakeKitEngine();
    SwingUtilities.invokeAndWait(view::dispose);
    models =
        () ->
            DemoSiteFixture.localWithFakeLanguage(site, engine.server(), DemoSite.scanFiles(site));
    openWindow(false, theme);
    channel.offerSurvey(site, Map.of("data/kits/stone.aekit", KIT), GUARD);
    SwingUtilities.invokeAndWait(
        () -> view.proposals().surveyStarted(JobSite.DONE, "org.example.solver", "copy_style"));
    preview(JobSite.DONE);
    assertEquals(List.of(), kitPanes());

    runWhenAvailable("proposal.open-kit");
    until("open the proposed kit", () -> ui(() -> !view.kitPanes().editors().isEmpty()));
    SwingUtilities.invokeAndWait(() -> {
      var editor = view.kitPanes().editors().getFirst();
      assertEquals("A proposed kit is read-only until you accept it.", editor.readOnlyReason());
      assertEquals("data/kits/stone.aekit", editor.shownPath());
      var pane =
          view.extensionPanes().panes().stream()
              .filter(spec -> spec.title().equals("Proposed kit stone.aekit"))
              .findFirst()
              .orElseThrow();
      assertNull(ExtensionUiFixture.named(pane.component(), "kitOpenAsText"));
      component(proposals(view.proposals()).pane().component(), JButton.class, "reviewOpenKit")
          .doClick();
    });
    until("keep the one pane", () -> settled() && kitPanes().size() == 1);
    var shown =
        ui(() ->
            view.extensionPanes().panes().stream()
                .filter(spec -> spec.title().startsWith("Proposed kit "))
                .findFirst()
                .orElseThrow()
                .component());
    ReviewScreenshotTest.shoot("review-proposed-kit", theme, shown, new Dimension(900, 520));
    assertFalse(Files.exists(site.resolve("data/kits/stone.aekit")), "opening writes nothing");

    runWhenAvailable("proposal.reject");
    until("close the proposed kit", () -> kitPanes().isEmpty());
    assertNotNull(ui(() -> view.unavailableReason("proposal.open-kit")));
  }

  private List<String> kitPanes() throws Exception {
    return ui(() ->
        view.extensionPanes().panes().stream()
            .map(PaneSpec::title)
            .filter(title -> title.startsWith("Proposed kit "))
            .toList());
  }

  private static final byte[] AGENT_KIT =
      "# the agent's\nstone=s wood=w\n[wall]\nleft |ww| right\n".getBytes(StandardCharsets.UTF_8);

  // Plant: what a survey wrote is left out of the checkpoint, so undoing what the agent did to it
  // after Keep can't bring the survey's version back. A checkpoint holds every kit, and another
  // data file only while a design names it.
  @Test
  void undoKeepBringsBackAKitASurveyWrote() throws Exception {
    var kit = acceptASurveyKit();
    var note = site.resolve("data/notes/read.txt");
    var review =
        agentTurn(() -> {
          Files.write(kit, AGENT_KIT);
          Files.writeString(note, "the agent's\n");
        });
    runWhenAvailable("proposal.accept");
    until("keep the agent's changes", () -> ui(() -> !review.isOpen()) && settled());

    runWhenAvailable(ReviewTestHooks.UNDO_ACCEPT);
    until("bring the review back", () -> ui(review::isOpen) && settled());
    runWhenAvailable("proposal.reject");
    until("undo the agent's changes", () -> ui(() -> !review.isOpen()) && settled());

    assertArrayEquals(KIT, Files.readAllBytes(kit));
    assertArrayEquals(NOTE, Files.readAllBytes(note));
  }

  // Plant: Save copies leaves out a kit a survey wrote, so closing a review it holds loses it.
  @Test
  void saveCopiesCopiesAKitASurveyWrote() throws Exception {
    var kit = acceptASurveyKit();
    var target = Files.write(temp.resolve("elsewhere.aekit"), AGENT_KIT);
    var review =
        agentTurn(() -> {
          Files.delete(kit);
          Files.createSymbolicLink(kit, target);
        });
    runWhenAvailable("proposal.reject");
    until("hold the review for the kit", () -> statusText().contains("Review stays open"));
    runWhenAvailable("review.save-copies");
    until("close the held review", () -> ui(() -> !review.isOpen()) && settled());

    var copies = site.resolve("saved-kits");
    try (var found = Files.walk(copies)) {
      var saved = found.filter(path -> path.endsWith("data/kits/stone.aekit")).toList();
      assertEquals(1, saved.size(), () -> "copies: " + saved);
      assertArrayEquals(KIT, Files.readAllBytes(saved.getFirst()));
    }
  }

  private Path acceptASurveyKit() throws Exception {
    var naming = GUARD.replace("}\n", "  notes = \"notes/read.txt\"\n}\n");
    channel.offerSurvey(
        site, Map.of("data/kits/stone.aekit", KIT, "data/notes/read.txt", NOTE), naming);
    SwingUtilities.invokeAndWait(
        () -> view.proposals().surveyStarted(JobSite.DONE, "org.example.solver", "copy_style"));
    preview(JobSite.DONE);
    acceptSolve();
    return site.resolve("data/kits/stone.aekit");
  }

  private interface Edits {
    void make() throws Exception;
  }

  /// An agent turn that makes `edits`, open in Review.
  private ReviewTestHooks.Proposals agentTurn(Edits edits) throws Exception {
    var review = ui(() -> proposals(view.proposals()));
    until(() -> ui(() -> review.agentTurnUnavailableReason() == null));
    var turn = ui(review.controller()::prepareAgentTurn).get(10, TimeUnit.SECONDS);
    edits.make();
    ui(() -> review.controller().finishAgentTurn(turn, () -> true)).get(10, TimeUnit.SECONDS);
    until(() -> ui(() -> view.unavailableReason("proposal.reject") == null));
    return review;
  }

  @Test
  void reviewDisclosesTheExactSummaryAndStopsOnRequest() throws Exception {
    preview(JobSite.DONE);

    var pane = proposals(view.proposals()).pane();
    SwingUtilities.invokeAndWait(() -> {
      var report = component(pane.component(), Container.class, "reviewJob");
      var details = component(report, JToggleButton.class, "reviewJobDetails");
      assertFalse(details.isSelected());
      clickAt(pane.component(), details, new Dimension(420, 680));
      assertTrue(details.isSelected());
      var raw = component(report, JTextComponent.class, "reviewJobDetailsOutput");
      assertEquals(
          "Solved 1 of 2 spans.\nNo room for a pier at the second span (cells 6, 5, 3 to 6, 5, 3)",
          raw.getText());
    });
    assertTrue(paneText("reviewJobReceived").startsWith("Received "));
    assertFalse(paneText("reviewJobReceived").contains(JobSite.DONE.substring(0, 12)));
    assertEquals(
        JobSite.DONE,
        ui(() ->
            component(
                    proposals(view.proposals()).pane().component(),
                    JLabel.class,
                    "reviewJobReceived")
                .getToolTipText()));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void storeReviewChangesNothingUntilTheWholeResultIsAccepted(boolean accept) throws Exception {
    var name = channel.enableStore(site);
    var directory = "data/stores/org.example.solver";
    SwingUtilities.invokeAndWait(
        () -> view.proposals().jobStarted(JobSite.DONE, "org.example.solver", JobSite.BINDING));
    step("job.preview-result");
    assertTrue(ui(() -> view.proposals().isOpen()), statusText());
    until("offer the acceptance", () -> reason("proposal.accept") == null);
    assertNotNull(reason("proposal.accept-file"));
    assertTrue(paneText("solveFilePath").contains("crossing/ground.bin"));
    assertEquals(JobSite.BEFORE, read("decks.ae"));
    assertFalse(Files.exists(site.resolve(name)));
    assertFalse(Files.exists(site.resolve(directory)));
    if (accept) acceptSolve();
    else step("proposal.reject");
    assertFalse(ui(() -> view.proposals().isOpen()), statusText());
    assertTrue(channel.methods().contains("ae/job/discard"));
    assertEquals(accept, Files.exists(site.resolve(name)));
    assertEquals(accept, Files.exists(site.resolve(directory + "/crossing/ground.bin")));
    if (accept) {
      assertEquals(JobSite.BEFORE, read("decks.ae"));
      assertEquals("ground", read(directory + "/crossing/ground.bin"));
      assertTrue(ui(() -> proposals(view.proposals()).proposal().manualCheckpoint()));
      Files.writeString(site.resolve("decks.ae"), "# unrelated later edit");
      // The workspace answers a command pressed during a file operation with "Wait for the current
      // file operation.", so the button is pressed when the workspace says the undo is available.
      until(() -> reason("proposal.undo-accept") == null);
      SwingUtilities.invokeAndWait(() -> {
        view.run("view.review");
        var undo =
            component(
                proposals(view.proposals()).pane().component(), JButton.class, "undoAcceptedSolve");
        assertEquals("Undo Accept solve", undo.getText());
        assertTrue(Buttons.acts(undo));
        undo.doClick();
      });
      // The undo first checks the files in the background, so "settled" alone can hold before it
      // has started. Its effect on the site says it has run.
      until(() -> !Files.exists(site.resolve(name)) && settled());
      assertNotNull(reason("proposal.undo-accept"));
      assertFalse(Files.exists(site.resolve(name)));
      assertFalse(Files.exists(site.resolve(directory + "/crossing/ground.bin")));
      assertEquals("# unrelated later edit", read("decks.ae"));
    } else assertEquals(JobSite.BEFORE, read("decks.ae"));
  }

  /// A module's solve that finishes opens its review straight away, through the same checkpoint and
  /// preview as Preview job result, and never asks for the job's id.
  @Test
  void aFinishedJobOpensItsReviewWithoutAskingForItsId() throws Exception {
    var asked = new ArrayList<String>();
    SwingUtilities.invokeAndWait(() -> {
      proposals(view.proposals())
          .jobChoiceForTest(suggested -> {
            asked.add(suggested);
            return Optional.empty();
          });
      view.proposals().offerJob(JobSite.DONE);
    });
    until(() -> ui(() -> view.proposals().isOpen()));
    assertEquals(List.of(), asked);
    assertTrue(ui(() -> view.proposals().isOpen()));
    assertEquals(JobSite.BEFORE, read("decks.ae"));
    assertTrue(paneText("solveFilePath").contains(JobSite.DATA));
  }

  /// While another proposal is open the finished job waits: Studio says why, and Preview job result
  /// suggests that job.
  @Test
  void aJobThatFinishesWhileAProposalIsOpenIsSuggestedForLater() throws Exception {
    preview(JobSite.DONE);
    var later = "ab".repeat(32);
    var suggested = new AtomicReference<String>();
    SwingUtilities.invokeAndWait(() -> {
      proposals(view.proposals())
          .jobChoiceForTest(suggestion -> {
            suggested.set(suggestion);
            return Optional.empty();
          });
      view.proposals()
          .jobStarted(
              later, "earthworks", new JobClient.Binding("grade.ae", "grade", Set.of("solved")));
      view.proposals().offerJob(later);
    });
    var notice = statusText();
    assertTrue(notice.contains("Solve grade is ready"), notice);
    assertFalse(notice.contains(later.substring(0, 12)), notice);
    assertTrue(paneText("solveFilePath").contains(JobSite.DATA));
    step("proposal.reject");
    step("job.preview-result");
    assertEquals(later, suggested.get());
  }

  private JobPreviews.Data observeProposedData(List<String> decisions) throws Exception {
    var result = new JobClient(channel).result(JobSite.DONE).get(5, TimeUnit.SECONDS);
    return ui(() -> {
      var data = view.proposals().previews().offer("org.example.solver", result, 0L);
      assertNotNull(data);
      data.onDecision(decisions::add);
      return data;
    });
  }

  @ParameterizedTest
  @ValueSource(strings = {"job.preview-result", "proposal.reject"})
  void aQueuedRequestNeverFollowsAJobIdOntoAnotherConnection(String command) throws Exception {
    if (command.equals("proposal.reject")) preview(JobSite.DONE);
    channel.sent.clear();
    var release = new CompletableFuture<Void>();
    try {
      SwingUtilities.invokeAndWait(() -> proposals(view.proposals()).holdWorkerForTest(release));
      runWhenAvailable(command);
      SwingUtilities.invokeAndWait(() -> {
        ((LanguageServerSession) model.lsp()).disconnect();
        view.proposals().jobStarted(JobSite.DONE, "org.example.solver", JobSite.BINDING);
      });
    } finally {
      release.complete(null);
    }

    until(this::settled);
    assertEquals(List.of(), channel.methods());
    assertFalse(ui(() -> view.proposals().isOpen()));
    assertNotNull(ui(this::currentOrigin));
    assertEquals(JobSite.BEFORE, read("decks.ae"));
  }

  @Test
  void aLateDiscardReplyCannotRejectAReplacementJob() throws Exception {
    var decisions = new ArrayList<String>();
    observeProposedData(decisions);
    preview(JobSite.DONE);
    var discard = channel.deferDiscard();
    runWhenAvailable("proposal.reject");
    channel.awaitDiscard();
    var replacement =
        ui(() -> {
          view.proposals().jobStarted(JobSite.DONE, "org.example.solver", JobSite.BINDING);
          return currentOrigin();
        });
    discard.complete(null);

    until(this::settled);
    assertEquals(List.of("discarded"), decisions);
    assertSame(replacement, ui(this::currentOrigin));
    assertFalse(ui(() -> view.proposals().isOpen()));
    assertTrue(statusText().contains("replaced"), statusText());
  }

  @Test
  void aReplacedSolveCannotPublishAnUnchangedResultAfterCleanup() throws Exception {
    var ground = site.resolve("data/stores/org.example.solver/crossing/ground.bin");
    Files.createDirectories(ground.getParent());
    Files.writeString(ground, "ground");
    var solved = site.resolve(JobSite.DATA);
    Files.createDirectories(solved.getParent());
    Files.write(solved, JobSite.BYTES);
    channel.enableStore(site);
    var discard = channel.deferDiscard();
    runWhenAvailable("job.preview-result");
    channel.awaitDiscard();
    var replacement =
        ui(() -> {
          ((LanguageServerSession) model.lsp()).disconnect();
          view.proposals().jobStarted(JobSite.DONE, "org.example.solver", JobSite.BINDING);
          return currentOrigin();
        });
    discard.complete(null);

    until(this::settled);
    assertSame(replacement, ui(this::currentOrigin));
    assertFalse(statusText().contains("Same result as before"), statusText());
    assertArrayEquals(JobSite.BYTES, Files.readAllBytes(solved));
    assertEquals("ground", Files.readString(ground));
  }

  @Test
  void theJobChooserJoinsAnOfferForTheSameResultDuringSelection() throws Exception {
    var comparison = new SolveComparison(Theme.DARK);
    channel.sent.clear();
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .jobChoiceForTest(suggested -> {
              prepareComparison(comparison.result, comparison.comparison, comparison.decisions);
              return Optional.of(JobSite.DONE);
            }));

    step("job.preview-result");
    awaitSolveReview();
    assertEquals(
        1,
        channel.methods().stream().filter("ae/job/result"::equals).count(),
        channel.methods().toString());
    assertNull(ui(() -> view.proposals().previewUnavailable()));
    assertEquals(List.of(Jobs.PreviewSide.PROPOSED), comparison.shown);
    assertTrue(comparison.decisions.isEmpty());
  }

  @Test
  void aReplacementOfferWithTheSameBindingGetsOnlyItsOwnComparison() throws Exception {
    var result = new JobClient(channel).result(JobSite.DONE).get(5, TimeUnit.SECONDS);
    var obsoleteSides = new ArrayList<Jobs.PreviewSide>();
    var replacementSides = new ArrayList<Jobs.PreviewSide>();
    var firstPrepared = new CompletableFuture<Void>();
    var release = new CompletableFuture<Void>();
    var replaced = new ArrayList<String>();
    var original = ui(this::currentOrigin);
    SwingUtilities.invokeAndWait(() -> {
      var old = offerComparison(result);
      old.onDecision(replaced::add);
      old.preparePreview(() -> {
        firstPrepared.complete(null);
        release.join();
        return comparisonAt(18, obsoleteSides::add);
      });
      view.proposals().offerJob(JobSite.DONE);
    });
    try {
      firstPrepared.get(5, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> {
        var next = offerComparison(result);
        next.preparePreview(() -> comparisonAt(42, replacementSides::add));
        view.view3dPane().setMode(ViewMode.PLAN);
        view.proposals().offerJob(JobSite.DONE);
        assertSame(original, currentOrigin());
      });
    } finally {
      release.complete(null);
    }
    until("publish the replacement comparison", () -> ui(() -> !replacementSides.isEmpty()));
    assertEquals(List.of("discarded"), replaced);
    assertEquals(List.of(), obsoleteSides);
    assertEquals(List.of(Jobs.PreviewSide.PROPOSED), replacementSides);
    SwingUtilities.invokeAndWait(() -> {
      var slice = view.view3dPane().sliceView();
      slice.setLayerY(17);
      assertNull(view.unavailableReason(SolveComparison.NEAREST_CHANGE));
      view.run(SolveComparison.NEAREST_CHANGE);
      assertEquals(42, slice.layerY());
      view.run(ProposalController.TOGGLE_PREVIEW);
      assertTrue(previewButton("solvePreviewBefore").isSelected());
    });
    assertEquals(List.of(Jobs.PreviewSide.PROPOSED, Jobs.PreviewSide.BEFORE), replacementSides);
  }

  @Test
  void releasingProposedDataDuringItsFirstDisplayClearsTheComparison() throws Exception {
    var result = new JobClient(channel).result(JobSite.DONE).get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      var data = offerComparison(result);
      data.preparePreview(() -> comparisonAt(42, ignored -> data.release()));
      view.proposals().offerJob(JobSite.DONE);
    });
    awaitSolveReview();
    until("offer the files for review", () -> reason(ProposalController.ACCEPT) == null);
    assertComparisonCleared();
  }

  @Test
  void decisionListenersSeeTheComparisonAlreadyCleared() throws Exception {
    var result = new JobClient(channel).result(JobSite.DONE).get(5, TimeUnit.SECONDS);
    var selectedOnDecision = new AtomicReference<Boolean>();
    SwingUtilities.invokeAndWait(() -> {
      var data = offerComparison(result);
      data.preparePreview(() -> comparisonAt(42, ignored -> {}));
      data.onDecision(
          ignored -> selectedOnDecision.set(previewButton("solvePreviewProposed").isSelected()));
      view.proposals().offerJob(JobSite.DONE);
    });
    awaitSolveReview();
    assertTrue(ui(() -> previewButton("solvePreviewProposed").isSelected()));
    step(ReviewTestHooks.REJECT);
    assertEquals(Boolean.FALSE, selectedOnDecision.get());
    assertComparisonCleared();
  }

  @Test
  void closingTheSiteDuringPreparationRetiresTheLateComparison() throws Exception {
    var result = new JobClient(channel).result(JobSite.DONE).get(5, TimeUnit.SECONDS);
    var preparing = new CompletableFuture<Void>();
    var release = new CompletableFuture<Void>();
    var delivered = new CompletableFuture<Void>();
    var shown = new ArrayList<Jobs.PreviewSide>();
    var decisions = new ArrayList<String>();
    var notices = new ArrayList<ExtensionCalls.Notice>();
    try (var _ = ExtensionCalls.listen("org.example.solver", notices::add)) {
      SwingUtilities.invokeAndWait(() -> {
        var data = offerComparison(result);
        data.onDecision(decisions::add);
        data.preparePreview(() -> {
          preparing.complete(null);
          release.join();
          data.read(64);
          return comparisonAt(42, shown::add);
        });
        view.proposals().offerJob(JobSite.DONE);
        proposals(view.proposals())
            .afterWorkerForTest(() -> SwingUtilities.invokeLater(() -> delivered.complete(null)));
      });
      try {
        preparing.get(5, TimeUnit.SECONDS);
        SwingUtilities.invokeAndWait(view::dispose);
      } finally {
        release.complete(null);
      }
      delivered.get(5, TimeUnit.SECONDS);
      assertEquals(List.of(), notices, "closing the site is an expected refusal");
    }
    assertEquals(List.of("discarded"), decisions);
    assertEquals(List.of(), shown);
    assertComparisonCleared();
    assertFalse(Files.exists(site.resolve(JobSite.DATA)));
  }

  @Test
  void openingTheSolvedDesignDuringPreparationRetiresItsComparison() throws Exception {
    connectSolveStateEngine(site.resolve(JobSite.DATA).toUri().toString());
    var result = new JobClient(channel).result(JobSite.DONE).get(5, TimeUnit.SECONDS);
    var preparing = new CompletableFuture<Void>();
    var release = new CompletableFuture<Void>();
    var shown = new ArrayList<Jobs.PreviewSide>();
    SwingUtilities.invokeAndWait(() -> {
      view.proposals().jobStarted(JobSite.DONE, "org.example.solver", JobSite.BINDING);
      offerComparison(result)
          .preparePreview(() -> {
            preparing.complete(null);
            release.join();
            return comparisonAt(42, shown::add);
          });
      view.proposals().offerJob(JobSite.DONE);
    });
    try {
      preparing.get(5, TimeUnit.SECONDS);
      var file = Path.of(JobSite.BINDING.path());
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(file));
      until(
          "publish the opened design file version",
          () -> ui(() -> view.editorPanel().openVersion(file) != null));
    } finally {
      release.complete(null);
    }
    awaitSolveReview();
    assertEquals(ReviewTestHooks.DESIGN_CHANGED, reason(ProposalController.ACCEPT));
    assertEquals(List.of(), shown);
    assertComparisonCleared();
  }

  // A change can be heard while the job runs, when there is no Review to mark.
  @ParameterizedTest
  @ValueSource(strings = {"data/kits/spare.aekit", "plots/spare.ae"})
  void anOutsideChangeHeardBeforeTheReviewOpensPutsTheSolveOutOfDate(String name) throws Exception {
    var file = site.resolve(name);
    Files.createDirectories(file.getParent());
    Files.writeString(file, "# somebody else's\n");
    hear(file);

    preview(JobSite.DONE);

    assertEquals(ReviewTestHooks.DESIGN_CHANGED, reason(ProposalController.ACCEPT));
    // Review says so itself, before anybody presses Accept.
    var pane = ui(() -> proposals(view.proposals()).pane().component());
    assertNotNull(ui(() -> component(pane, JComponent.class, "reviewSolveOutOfDate")));
  }

  @ParameterizedTest
  @ValueSource(strings = {"data/kits/spare.aekit", "plots/spare.ae"})
  void aNoticeOfStudiosOwnSaveHeardBeforeTheReviewOpensLeavesTheSolveToAccept(String name)
      throws Exception {
    var file = site.resolve(name);
    Files.createDirectories(file.getParent());
    try (var recording = model.lsp().savedDocumentWrites().beginWrite(file)) {
      Files.writeString(file, "# saved\n");
      recording.saved("# saved\n");
    }
    SwingUtilities.invokeAndWait(
        () -> view.proposals().jobStarted(JobSite.DONE, "org.example.solver", JobSite.BINDING));
    hear(file);

    preview(JobSite.DONE);

    until(
        "finish the design check",
        () -> !EditorPanel.SOLVE_ADMISSION_WAIT.equals(reason(ProposalController.ACCEPT)));
    assertNull(reason(ProposalController.ACCEPT));
  }

  @Test
  void aLateNoticeOfTheLockFolderAndAutomaticSaveLeavesTheSolveToAccept() throws Exception {
    var file = Files.createDirectories(site.resolve("bay")).resolve("piece.ae");
    try (var recording = model.lsp().savedDocumentWrites().beginWrite(file)) {
      Files.writeString(file, "# saved for Solve\n");
      recording.saved("# saved for Solve\n");
    }
    SwingUtilities.invokeAndWait(
        () -> view.proposals().jobStarted(JobSite.DONE, "org.example.solver", JobSite.BINDING));

    // On a new world the first save can create .ae for the lock. The watcher can deliver that
    // folder before the saved file, with both notices arriving after the solve began.
    hear(site.resolve(".ae"));
    hear(file);
    preview(JobSite.DONE);

    until(
        "finish the design check",
        () -> !EditorPanel.SOLVE_ADMISSION_WAIT.equals(reason(ProposalController.ACCEPT)));
    assertNull(reason(ProposalController.ACCEPT));

    Files.writeString(file, "# changed since Solve\n");
    hear(file);
    assertEquals(ReviewTestHooks.DESIGN_CHANGED, reason(ProposalController.ACCEPT));
  }

  // A save in another program and then Solve is ordinary use, however late the notice comes.
  @ParameterizedTest
  @ValueSource(strings = {"data/kits/spare.aekit", "plots/spare.ae"})
  void aSaveInAnotherProgramBeforeSolveHeardLateLeavesTheSolveToAccept(String name)
      throws Exception {
    var file = site.resolve(name);
    Files.createDirectories(file.getParent());
    Files.writeString(file, "# saved elsewhere\n");
    startSolve();
    hear(file);

    preview(JobSite.DONE);

    until(
        "finish the design check",
        () -> !EditorPanel.SOLVE_ADMISSION_WAIT.equals(reason(ProposalController.ACCEPT)));
    assertNull(reason(ProposalController.ACCEPT));

    Files.writeString(file, "# saved elsewhere again\n");
    hear(file);
    assertEquals(ReviewTestHooks.DESIGN_CHANGED, reason(ProposalController.ACCEPT));
  }

  // Each file keeps its stamp when its folder moves, so its date has to stay with its path.
  @ParameterizedTest
  @CsvSource({"data/kits/spare.aekit, data/aside/spare.aekit", "plots/east.ae, aside/east.ae"})
  void aFolderSwappedAfterTheSolveStartedPutsItOutOfDate(String name, String aside)
      throws Exception {
    var file = site.resolve(name);
    var other = site.resolve(aside);
    for (var made : List.of(file, other)) {
      Files.createDirectories(made.getParent());
      Files.writeString(made, "# " + made.getParent().getFileName() + "\n");
    }
    startSolve();
    var held = site.resolve("held");
    Files.move(file.getParent(), held);
    Files.move(other.getParent(), file.getParent());
    Files.move(held, other.getParent());
    hear(file);

    preview(JobSite.DONE);

    assertEquals(ReviewTestHooks.DESIGN_CHANGED, reason(ProposalController.ACCEPT));
  }

  /// Asks a connected engine for a single solve, as a Solve button does, and gives the window the
  /// start of the job.
  private void startSolve() throws Exception {
    ScriptedSolveEngine.connect(model.lsp(), site, temp);
    var start =
        new JobClient(ServeChannel.over(model.lsp()))
            .startForReview(
                "fixture.test", "link", Target.of("decks.ae", new WorkspaceEdit.Position(0, 0)))
            .get(20, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() ->
        view.proposals()
            .jobStarted(JobSite.DONE, "org.example.solver", JobSite.BINDING, start.requestedAt()));
  }

  // The engine reads the design before it answers that the job started.
  @Test
  void aChangeHeardWhileTheJobIsBeingStartedPutsTheSolveOutOfDate() throws Exception {
    long requestedAt = System.nanoTime();
    SwingUtilities.invokeAndWait(() -> {
      view.proposals().designFileChanged(System.nanoTime());
      view.proposals().jobStarted(JobSite.DONE, "org.example.solver", JobSite.BINDING, requestedAt);
    });

    preview(JobSite.DONE);

    assertEquals(ReviewTestHooks.DESIGN_CHANGED, reason(ProposalController.ACCEPT));
  }

  // Review is not marked while an Accept waits, so the Accept itself has to refuse.
  @Test
  void aDesignChangeHeardWhileAnAcceptWaitsRefusesIt() throws Exception {
    preview(JobSite.DONE);

    whileDesignCheckRuns(() -> {
      queueSolveAccept();
      view.proposals().designFileChanged(System.nanoTime());
    });

    awaitStatus("This proposal is out of date: the design changed. Solve again.");
    assertUnacceptedSolve();
  }

  /// Sends the watcher a notice of `file` now.
  private void hear(Path file) throws Exception {
    until("watch the site", () -> ui(() -> view.siteNoticeForTest(List.of(file))));
    SwingUtilities.invokeAndWait(() -> {});
  }

  private JobPreviews.Data offerComparison(JobClient.Result result) {
    var data =
        view.proposals()
            .previews()
            .offer("org.example.solver", result, model.lsp().connectionGeneration());
    assertNotNull(data);
    return data;
  }

  private static Jobs.Preview comparisonAt(int y, Consumer<Jobs.PreviewSide> shown) {
    var before = new Viewport.Overlay(List.of(), List.of(), "Before");
    var column = new Viewport.ShadedColumn(new Point(6, y, 5), new Point(7, y + 1, 6), "earth-cut");
    var proposed = new Viewport.Overlay(List.of(column), List.of(), "Proposed");
    return new Jobs.Preview(before, proposed, "Proposed cells", shown);
  }

  private JToggleButton previewButton(String name) {
    return component(proposals(view.proposals()).pane().component(), JToggleButton.class, name);
  }

  private void assertComparisonCleared() throws Exception {
    assertNotNull(reason(ProposalController.TOGGLE_PREVIEW));
    assertNotNull(reason(SolveComparison.NEAREST_CHANGE));
    SwingUtilities.invokeAndWait(() -> {
      for (var name : List.of("solvePreviewBefore", "solvePreviewProposed")) {
        var button = previewButton(name);
        if (button != null) {
          assertFalse(button.getParent().isVisible(), name);
          assertFalse(button.isSelected(), name);
        }
      }
    });
  }

  @Test
  void theJobChooserCannotSendAnIdToAReplacementConnection() throws Exception {
    SwingUtilities.invokeAndWait(() ->
        proposals(view.proposals())
            .jobChoiceForTest(suggested -> {
              ((LanguageServerSession) model.lsp()).disconnect();
              return Optional.of(JobSite.DONE);
            }));
    step("job.preview-result");
    assertEquals(List.of(), channel.methods());
    assertTrue(statusText().contains("connection changed"), statusText());
  }

  private Object currentOrigin() {
    return ReviewTestHooks.origin(
        view.proposals().previews(), JobSite.DONE, model.lsp().connectionGeneration());
  }

  @Test
  void rejectDiscardsTheJobWithoutWritingAnyFiles() throws Exception {
    var decisions = new ArrayList<String>();
    var data = observeProposedData(decisions);
    preview(JobSite.DONE);
    step("proposal.reject");
    assertEquals(List.of("rejected"), decisions);
    assertFalse(ui(data::pending));
    assertEquals(JobSite.BEFORE, read("decks.ae"));
    assertFalse(Files.exists(site.resolve(JobSite.DATA)));
    assertTrue(channel.methods().contains("ae/job/discard"));
  }

  private enum NavigationDuringDiscard {
    TAB,
    ELEMENT,
    ADDRESS,
    CARET,
    TASK_PANE
  }

  @Test
  void leavingTheSolvedElementFromBeforePersistsWhenRejectIsPressed() throws Exception {
    var source = Path.of("site.ae");
    var solved = Path.of("decks.ae");
    var editor = view.editorPanel();
    var area = new ShapeId("areas", 0, "box");
    SwingUtilities.invokeAndWait(() -> editor.open(source));
    until(() -> ui(() -> source.equals(editor.currentFile())));
    SwingUtilities.invokeAndWait(() -> editor.open(solved, 3, 4));
    until(() -> ui(() -> solved.equals(editor.currentFile())));
    var result = new JobClient(channel).result(JobSite.DONE).get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      view.selectElementForTest("crossing");
      view.shapesForTest().rebuild(reply("crossing", areas(span(4, 11))));
      view.shapesForTest().select(area, this);
      assertEquals(area, view.elementInspector().currentAddress());
      offerComparison(result).preparePreview(() -> comparisonAt(42, side -> {}));
    });
    preview(JobSite.DONE);
    SwingUtilities.invokeAndWait(() -> {
      previewButton("solvePreviewBefore").doClick(0);
      assertTrue(previewButton("solvePreviewBefore").isSelected());
      assertTrue(editor.selectPath(source));
      var text = editor.selectedEditor().area();
      text.setCaretPosition(text.getText().indexOf("language"));
    });

    step("proposal.reject");

    assertFalse(ui(() -> view.proposals().isOpen()));
    assertEquals(source, ui(editor::currentFile));
    assertEquals(2, ui(editor::caretLine));
    assertEquals(3, ui(editor::caretColumn));
    assertNull(ui(view::selectedElementForTest));
    assertNull(ui(view::shownAddressForTest));
  }

  @ParameterizedTest
  @EnumSource(NavigationDuringDiscard.class)
  void rejectingASolvePreservesNavigationWhileDiscardIsPending(NavigationDuringDiscard move)
      throws Exception {
    var original = Path.of("decks.ae");
    var other = Path.of("approach.ae");
    Files.writeString(site.resolve(other), "deck ramp {\n  grade = 3\n}\n");
    var editor = view.editorPanel();
    SwingUtilities.invokeAndWait(() -> editor.open(other, 2, 3));
    until(() -> ui(() -> other.equals(editor.currentFile())));
    SwingUtilities.invokeAndWait(() -> editor.open(original, 3, 4));
    until(() -> ui(() -> original.equals(editor.currentFile())));
    var first = new ShapeId("areas", 0, "box");
    var second = new ShapeId("areas", 1, "box");
    SwingUtilities.invokeAndWait(() -> {
      view.selectElementForTest("crossing");
      view.shapesForTest().rebuild(reply("crossing", areas(span(4, 11), span(12, 19))));
      view.shapesForTest().select(first, this);
    });
    preview(JobSite.DONE);

    var discard = channel.deferDiscard();
    try {
      runWhenAvailable("proposal.reject");
      channel.awaitDiscard();
      SwingUtilities.invokeAndWait(() -> {
        switch (move) {
          case TAB -> assertTrue(editor.selectPath(other));
          case ELEMENT -> view.selectElementForTest("ramp");
          case ADDRESS -> view.shapesForTest().selectInCanvas(second);
          case CARET -> editor.selectedEditor().area().setCaretPosition(5);
          case TASK_PANE -> view.run("view.annotations");
        }
      });
    } finally {
      discard.complete(null);
    }

    until(this::settled);
    assertFalse(ui(() -> view.proposals().isOpen()));
    assertTrue(statusText().contains("Job result rejected."), statusText());
    switch (move) {
      case TAB -> {
        assertEquals(other, ui(editor::currentFile));
        assertEquals(2, ui(editor::caretLine));
        assertEquals(3, ui(editor::caretColumn));
      }
      case ELEMENT -> assertEquals("ramp", ui(view::selectedElementForTest));
      case ADDRESS -> assertEquals(second, ui(() -> view.elementInspector().currentAddress()));
      case CARET -> assertEquals(5, ui(() -> editor.selectedEditor().area().getCaretPosition()));
      case TASK_PANE -> assertEquals("annotations", ui(() -> view.dockHost().selectedTaskPane()));
    }
  }

  private enum FocusDuringDiscard {
    UNINTERRUPTED,
    WHILE_REPLY_PENDING,
    WHILE_RETURN_QUEUED,
    AWAY_AND_BACK_WHILE_RETURN_QUEUED,
    CARET_WHILE_RETURN_QUEUED,
    DISPOSE_WHILE_RETURN_QUEUED
  }

  @ParameterizedTest
  @EnumSource(FocusDuringDiscard.class)
  void rejectingASolveReturnsFocusOnlyWhileItsReturnIsCurrent(FocusDuringDiscard move)
      throws Exception {
    var focus = ui(ReviewFocus::new);
    try {
      verifyDiscardFocus(move, focus);
    } finally {
      SwingUtilities.invokeAndWait(focus::close);
    }
  }

  private void verifyDiscardFocus(FocusDuringDiscard move, ReviewFocus focus) throws Exception {
    var file = Path.of("decks.ae");
    var editor = view.editorPanel();
    SwingUtilities.invokeAndWait(() -> editor.open(file, 3, 4));
    until(() -> ui(() -> file.equals(editor.currentFile())));
    var source = ui(() -> editor.selectedEditor().area());
    SwingUtilities.invokeAndWait(() -> focus.grant(source));
    preview(JobSite.DONE);
    var elsewhere = view.view3dPane();
    var status = ui(() -> component(view.statusBar(), JLabel.class, "statusMessage"));
    var reviewControl = ui(this::solveAcceptButton);
    int priorListeners = ui(() -> focus.getPropertyChangeListeners("focusOwner").length);
    SwingUtilities.invokeAndWait(() -> {
      focus.grant(reviewControl);
      // The rejection publishes its outcome after queuing focus, in the same EDT turn.
      status.addPropertyChangeListener(
          "text",
          event -> {
            if (!"Job result rejected. No files changed.".equals(event.getNewValue())) return;
            if (move == FocusDuringDiscard.WHILE_RETURN_QUEUED) focus.grant(elsewhere);
            if (move == FocusDuringDiscard.AWAY_AND_BACK_WHILE_RETURN_QUEUED) {
              focus.grant(elsewhere);
              focus.grant(reviewControl);
            }
            if (move == FocusDuringDiscard.CARET_WHILE_RETURN_QUEUED) source.setCaretPosition(5);
            if (move == FocusDuringDiscard.DISPOSE_WHILE_RETURN_QUEUED) view.dispose();
          });
    });

    var discard = channel.deferDiscard();
    try {
      runWhenAvailable("proposal.reject");
      channel.awaitDiscard();
      if (move == FocusDuringDiscard.WHILE_REPLY_PENDING)
        SwingUtilities.invokeAndWait(() -> focus.grant(elsewhere));
    } finally {
      discard.complete(null);
    }

    until(() -> !ui(() -> view.proposals().isOpen()));
    switch (move) {
      case UNINTERRUPTED -> assertSame(source, ui(focus::getFocusOwner));
      case WHILE_REPLY_PENDING, WHILE_RETURN_QUEUED ->
          assertSame(elsewhere, ui(focus::getFocusOwner));
      case AWAY_AND_BACK_WHILE_RETURN_QUEUED -> assertSame(reviewControl, ui(focus::getFocusOwner));
      case CARET_WHILE_RETURN_QUEUED -> {
        assertEquals(5, ui(source::getCaretPosition));
        assertSame(reviewControl, ui(focus::getFocusOwner));
      }
      case DISPOSE_WHILE_RETURN_QUEUED -> {
        assertEquals(EditorPanel.SolveAdmission.CLOSED, ui(editor::solveAdmission));
        assertNotSame(source, ui(focus::getFocusOwner));
      }
    }
    assertEquals(priorListeners, ui(() -> focus.getPropertyChangeListeners("focusOwner").length));
  }

  private static final class ReviewFocus extends DefaultKeyboardFocusManager
      implements FocusReturn.Grants, AutoCloseable {
    private final KeyboardFocusManager previous = getCurrentKeyboardFocusManager();

    ReviewFocus() {
      setCurrentKeyboardFocusManager(this);
    }

    @Override
    public void grant(Component target) {
      setGlobalFocusOwner(target);
      setGlobalPermanentFocusOwner(target);
    }

    @Override
    public void close() {
      grant(null);
      setCurrentKeyboardFocusManager(previous);
    }
  }

  // Plant: releasing the editor before the accepted solve is published lets another solve or a
  // close start while the committed decision is still being recorded.
  @Test
  void theEditorStaysReservedWhileAnAcceptedSolveIsPublished() throws Exception {
    preview(JobSite.DONE);
    var duringPublication = new AtomicReference<EditorPanel.SolveAdmission>();
    var busyDuringPublication = new AtomicReference<Boolean>();
    var unsubscribe =
        ui(() ->
            view.onAvailabilityChanged(() -> {
              // The review closes inside the acceptance's answer, before the editor releases.
              if (duringPublication.get() == null && !view.proposals().isOpen()) {
                duringPublication.set(view.editorPanel().solveAdmission());
                busyDuringPublication.set(view.editorPanel().isBusy());
              }
            }));
    try {
      acceptSolve();
    } finally {
      SwingUtilities.invokeAndWait(unsubscribe);
    }
    assertEquals(EditorPanel.SolveAdmission.BUSY, duringPublication.get());
    assertEquals(true, busyDuringPublication.get(), "the editor holds its reservation");
    assertEquals(EditorPanel.SolveAdmission.READY, ui(() -> view.editorPanel().solveAdmission()));
    assertFalse(ui(() -> view.editorPanel().isBusy()));
  }

  // Plant: closing the review after the editor releases (a later event, say) lets a close or
  // another solve start while Review still shows the decided solve as open and offers it again.
  // `isOpen` turns false as soon as the solve is cleared, so this watches what the review itself
  // shows: the pane's accepted solve and the status bar's Solve accepted.
  @Test
  void theReviewClosesOnScreenBeforeTheEditorIsReleased() throws Exception {
    preview(JobSite.DONE);
    // Whether the editor still held its reservation when each first showed.
    var paneClosed = new AtomicReference<Boolean>();
    var confirmed = new AtomicReference<Boolean>();
    var unsubscribe =
        ui(() ->
            view.onAvailabilityChanged(() -> {
              var accepted =
                  component(
                      proposals(view.proposals()).pane().component(),
                      JLabel.class,
                      "solveAcceptedAt");
              if (paneClosed.get() == null && accepted != null && !accepted.getText().isEmpty())
                paneClosed.set(view.editorPanel().isBusy());
              if (confirmed.get() == null && solveConfirmation() != null)
                confirmed.set(view.editorPanel().isBusy());
            }));
    try {
      acceptSolve();
    } finally {
      SwingUtilities.invokeAndWait(unsubscribe);
    }
    assertEquals(true, paneClosed.get(), "the pane shows the decision while the editor is held");
    assertEquals(true, confirmed.get(), "Solve accepted is said while the editor is held");
    assertFalse(ui(() -> view.editorPanel().isBusy()));
  }

  // Plant: an acceptance still queued on the editor's file thread when Review closes writes the
  // solve anyway, or answers into the closed window.
  @Test
  void closingWhileAnAcceptanceWaitsForTheFileThreadWritesNothing() throws Exception {
    preview(JobSite.DONE);
    // The design check reads files, so it cannot finish once the queue is held.
    until("offer the acceptance", () -> settled() && reason(ProposalController.ACCEPT) == null);
    var release = ui(() -> EditorTestHooks.holdFileQueue(view.editorPanel()));
    String said;
    try {
      runWhenAvailable("proposal.accept");
      until("reserve the editor for the acceptance", () -> ui(view.editorPanel()::isBusy));
      SwingUtilities.invokeAndWait(() -> view.proposals().close());
      said = closedStatusText();
    } finally {
      release.run();
    }
    until("answer the acceptance", () -> !ui(view.editorPanel()::isBusy));
    assertEquals(JobSite.BEFORE, read("decks.ae"));
    assertFalse(Files.exists(site.resolve(JobSite.DATA)), "the solve is not written");
    assertLateAnswerChangedNothing(said);
  }

  // Plant: the acceptance's answer, arriving after Review closed, records the decision in the
  // history, closes the review again or says what happened on the status bar of a window that
  // has gone.
  @Test
  void anAcceptanceAnsweringAfterCloseChangesNothing() throws Exception {
    preview(JobSite.DONE);
    var answer = new CompletableFuture<Runnable>();
    SwingUtilities.invokeAndWait(
        () -> EditorTestHooks.solveAcceptanceDelivery(view.editorPanel(), answer::complete));
    runWhenAvailable("proposal.accept");
    var late = answer.get(20, TimeUnit.SECONDS);
    assertTrue(Files.exists(site.resolve(JobSite.DATA)), "the acceptance committed");
    SwingUtilities.invokeAndWait(() -> view.proposals().close());
    var said = closedStatusText();
    SwingUtilities.invokeAndWait(late);
    assertFalse(ui(view.editorPanel()::isBusy), "the answer still releases the editor");
    assertLateAnswerChangedNothing(said);
  }

  private void assertLateAnswerChangedNothing(String said) throws Exception {
    assertNull(ui(() -> proposals(view.proposals()).lastAcceptanceForTest()), "no history entry");
    var accepted =
        ui(() ->
            component(
                proposals(view.proposals()).pane().component(), JLabel.class, "solveAcceptedAt"));
    assertEquals("", accepted.getText(), "the review is not closed a second time");
    assertNull(ui(this::solveConfirmation));
    assertEquals(said, closedStatusText(), "the late answer leaves no status");
  }

  @Test
  void acceptKeepsTheChangesAndSendsDiscardForTheJob() throws Exception {
    var decisions = new ArrayList<String>();
    var data = observeProposedData(decisions);
    preview(JobSite.DONE);
    assertFalse(channel.methods().contains("ae/job/discard"), "nothing is discarded by a preview");

    acceptSolve();
    assertEquals(List.of("accepted"), decisions);
    assertFalse(ui(data::pending));

    assertFalse(ui(() -> view.proposals().isOpen()));
    assertTrue(ui(() -> proposals(view.proposals()).proposal().canUndoAccept()));
    assertEquals(JobSite.BEFORE, read("decks.ae"));
    assertTrue(Files.exists(site.resolve(JobSite.DATA)));
    var discards = channel.sent.stream().filter(s -> s.method().equals("ae/job/discard")).toList();
    assertEquals(1, discards.size());
    assertEquals(JobSite.DONE, discards.getFirst().params().get("job"));
    assertTrue(statusText().contains("Solve accepted."), statusText());
    SwingUtilities.invokeAndWait(() -> view.status("Another operation finished."));
    assertNotNull(ui(this::solveConfirmation));
  }

  @Test
  void delayedWatcherAndDiscardNotificationsFollowTheAcceptedSolveLifetime() throws Exception {
    var discard = channel.deferDiscard();
    preview(JobSite.DONE);
    long beforeAccept = System.nanoTime();
    try {
      acceptSolve();
      SwingUtilities.invokeAndWait(() -> {
        view.proposals().designFileChanged(beforeAccept);
        assertNotNull(solveConfirmation(), "an older watcher delivery must not clear this outcome");
        view.proposals().solveStarted();
        view.status("Solving another element.");
        discard.completeExceptionally(new IOException("Connection ended."));
      });
      assertNull(ui(this::solveConfirmation));
      assertTrue(statusText().contains("Solving another element."), statusText());
      assertFalse(statusText().contains("The engine did not discard"), statusText());
      assertNull(reason(ReviewTestHooks.UNDO_ACCEPT), "the durable history step still exists");
    } finally {
      discard.complete(null);
    }
  }

  @Test
  void aNewDesignFileAndAStoppedSolveOfAnotherElementClearTheAcceptedOutcome() throws Exception {
    preview(JobSite.DONE);
    acceptSolve();
    assertNotNull(ui(this::solveConfirmation));

    Files.writeString(site.resolve("overlap.ae"), "deck overlap {}\n");
    until(
        "clear the accepted outcome after a new design file",
        () -> ui(this::solveConfirmation) == null);
    stoppedExtensionSolve();
    assertTrue(statusText().contains("Solve stopped for overlap."), statusText());
    assertNull(ui(this::solveConfirmation));
  }

  @Test
  void anExternalEditToAnotherDesignFileClearsTheAcceptedOutcome() throws Exception {
    Files.writeString(site.resolve("other.ae"), "deck other {}\n");
    preview(JobSite.DONE);
    acceptSolve();
    assertNotNull(ui(this::solveConfirmation));
    Files.writeString(site.resolve("other.ae"), "deck other { grade = 2 }\n");
    until(
        "clear the accepted outcome after a design edit",
        () -> ui(this::solveConfirmation) == null);
  }

  // Plant: the confirmation and its Undo link thrown away when a solve is asked for, although the
  // builder may still cancel it.
  @Test
  void anExtensionSolveOfAnotherElementClearsTheAcceptedOutcomeAtStart() throws Exception {
    preview(JobSite.DONE);
    acceptSolve();
    assertNotNull(ui(this::solveConfirmation));
    askAndCancelAnExtensionSolve();
    assertNotNull(ui(this::solveConfirmation), "a cancelled solve leaves the accepted one");
    stoppedExtensionSolve();
    assertNull(ui(this::solveConfirmation));
    assertTrue(statusText().contains("Solve stopped for overlap."), statusText());
  }

  private void askAndCancelAnExtensionSolve() throws Exception {
    var jobs = ui(() -> extensionSolve(new StoppedSolveEngine(channel)));
    try {
      var request = Jobs.Request.forElement(StoppedSolveEngine.SOLVER, StoppedSolveEngine.ELEMENT);
      ui(() -> view.extensionHost().startJob(jobs, request));
      until("ask before the solve", () -> ui(() -> SolvePreviewSteps.showing(view).isPresent()));
      assertNotNull(ui(this::solveConfirmation), "a solve that waits has not started");
      SolvePreviewSteps.close(view);
      assertFalse(ui(jobs::busy));
    } finally {
      SwingUtilities.invokeAndWait(jobs::close);
    }
  }

  private ExtensionJobs extensionSolve(StoppedSolveEngine engine) {
    var jobs =
        new ExtensionJobs(
            StoppedSolveEngine.COMPONENT,
            engine.language(),
            view.editorPanel(),
            view.runLog(),
            view.proposals().previews(),
            view::status,
            problem -> {},
            id -> {},
            () -> {});
    jobs.window(view.extensionHost().solveWindow());
    return jobs;
  }

  private void stoppedExtensionSolve() throws Exception {
    var stopped = new CompletableFuture<Void>();
    var engine = new StoppedSolveEngine(channel);
    var jobs = ui(() -> extensionSolve(engine));
    try {
      SwingUtilities.invokeAndWait(() -> {
        var request =
            Jobs.Request.forElement(StoppedSolveEngine.SOLVER, StoppedSolveEngine.ELEMENT);
        var job = view.extensionHost().startJob(jobs, request);
        job.follow(update -> {
          if (update.state().equals("stopped")) stopped.complete(null);
          else if (update.state().equals("failed"))
            stopped.completeExceptionally(new AssertionError(update.message()));
        });
      });
      SolvePreviewSteps.start(view);
      stopped.get(10, TimeUnit.SECONDS);
      assertFalse(ui(jobs::busy), "A stopped solve must release the site's worker");
      assertFalse(engine.progressSubscribed.get(), "A terminal solve must stop observing progress");
    } finally {
      SwingUtilities.invokeAndWait(jobs::close);
    }
  }

  private static final class StoppedSolveEngine {
    private static final String COMPONENT = "fixture.gate";
    private static final String SOLVER = "profile";
    private static final String ELEMENT = "overlap";
    private static final String PATH = ELEMENT + ".ae";
    private static final String SNAPSHOT = "ab".repeat(32);
    private static final Map<String, Object> TARGET =
        Map.of("path", PATH, "start", Map.of("line", 0L, "character", 0L), "snapshot", SNAPSHOT);
    private final JobSite.Channel channel;
    private final AtomicBoolean progressSubscribed = new AtomicBoolean();

    private StoppedSolveEngine(JobSite.Channel channel) {
      this.channel = channel;
    }

    private LanguageServer language() {
      return (LanguageServer)
          Proxy.newProxyInstance(
              LanguageServer.class.getClassLoader(),
              new Class<?>[] {LanguageServer.class},
              (owner, method, args) ->
                  switch (method.getName()) {
                    case "state" -> LanguageServer.State.READY;
                    case "connectionGeneration", "designSourceRevision" -> 0L;
                    case "checkingDesign" -> false;
                    case "retainedTarget" -> {
                      assertEquals(ELEMENT, args[0]);
                      yield Optional.of(new LanguageServer.ElementKey(PATH, 0, 0, SNAPSHOT));
                    }
                    case "request" ->
                        method.isDefault() && args.length == 3
                            ? InvocationHandler.invokeDefault(owner, method, args)
                            : request((String) args[0], args[1]);
                    case "subscribe" -> subscribeProgress((String) args[0]);
                    case "dateDesigns" -> CompletableFuture.completedFuture(List.of());
                    default -> throw new AssertionError(method);
                  });
    }

    private Runnable subscribeProgress(String method) {
      assertEquals("ae/job/progress", method);
      assertTrue(progressSubscribed.compareAndSet(false, true), "Only one solve should subscribe");
      return () -> {
        assertTrue(progressSubscribed.compareAndSet(true, false), "Release progress once");
      };
    }

    private CompletableFuture<Object> request(String method, Object params) {
      return switch (method) {
        case "ae/workspace/members" -> {
          assertEquals(TARGET, params);
          yield CompletableFuture.completedFuture(membersReply());
        }
        case "ae/job/list" ->
            CompletableFuture.completedFuture(
                Map.of(
                    "jobs",
                    List.of(
                        Map.of("component", COMPONENT, "name", SOLVER, "kinds", List.of("deck")))));
        case "ae/job/start" -> {
          assertEquals(Map.of("component", COMPONENT, "solver", SOLVER, "target", TARGET), params);
          yield CompletableFuture.completedFuture(
              Map.of("job", JobSite.STOPPED, "directory", ".ae/jobs/" + JobSite.STOPPED + "/"));
        }
        case "ae/job/result" -> {
          var result = Map.<String, Object>of("job", JobSite.STOPPED);
          assertEquals(result, params);
          yield channel.request(method, result);
        }
        default -> CompletableFuture.failedFuture(new IllegalArgumentException(method));
      };
    }

    private static Map<String, Object> membersReply() {
      return Map.of(
          "compile", 1L,
          "snapshot", SNAPSHOT,
          "versions", Map.of(),
          "stale", false,
          "element", Map.of("kind", "deck", "component", COMPONENT, "name", ELEMENT),
          "members", List.of(),
          "solved", Map.of("solution", "absent"));
    }
  }

  @Test
  void laterEditAndStoppedSolveReplaceAcceptedOutcome() throws Exception {
    acceptSolveAndType();
    assertNull(ui(this::solveConfirmation));

    SwingUtilities.invokeAndWait(
        () -> view.proposals().jobStarted(JobSite.STOPPED, "org.example.solver", JobSite.BINDING));
    chosen.set(JobSite.STOPPED);
    step("job.preview-result");
    assertTrue(statusText().contains("The solve stopped before producing a result."), statusText());
    assertNull(ui(this::solveConfirmation));
    assertFalse(ui(() -> view.statusBar().hasAction(ReviewTestHooks.UNDO_ACCEPT)));

    SwingUtilities.invokeAndWait(() -> {
      var area = view.editorPanel().selectedEditor().area();
      area.setCaretPosition(area.getDocument().getLength());
      try (var focus = new DesignEditUndoTest.Focus()) {
        focus.type(area, ' ');
      }
    });
    assertEquals(JobSite.BEFORE + "# ", ui(() -> view.editorPanel().currentText()));
    assertNull(ui(this::solveConfirmation));
    assertFalse(ui(() -> view.statusBar().hasAction(ReviewTestHooks.UNDO_ACCEPT)));
  }

  @Test
  void acceptShowsProgressAndPublishesTheSavedSolveWithoutWaitingForDiscard() throws Exception {
    var solved = channel.enableStore(site);
    var discard = channel.deferDiscard();
    preview(JobSite.DONE);
    try {
      runWhenAvailable(
          "proposal.accept",
          () -> {
            var accept = solveAcceptButton();
            assertTrue(Buttons.acts(accept), this::solveAdmission);
            assertFalse(Files.exists(site.resolve(solved)));
            accept.doClick(0);
            assertSaving(accept);
            assertTrue(view.proposals().isOpen());
            assertNotNull(view.unavailableReason("proposal.undo-accept"));
            var cancelled = new AtomicReference<Boolean>();
            view.prepareQuit(prepared -> cancelled.set(prepared == null), view::dispose);
            assertEquals(Boolean.TRUE, cancelled.get());
          });

      awaitSolveAcceptance();
      assertFalse(discard.isDone(), "engine cleanup is still pending");
      assertTrue(channel.methods().contains("ae/job/discard"));
      assertNull(ui(this::solveProgress));
      assertFalse(ui(() -> view.proposals().isOpen()));
      assertNull(reason("proposal.undo-accept"));
      assertArrayEquals(JobSite.BYTES, Files.readAllBytes(site.resolve(solved)));
      assertEquals("ground", read("data/stores/org.example.solver/crossing/ground.bin"));

      var quit = new CompletableFuture<Boolean>();
      SwingUtilities.invokeAndWait(() ->
          view.prepareQuit(
              prepared -> {
                if (prepared == null || !prepared.valid().getAsBoolean()) {
                  quit.complete(false);
                  return;
                }
                prepared.commit().run();
                quit.complete(true);
              },
              view::dispose));
      assertTrue(quit.get(5, TimeUnit.SECONDS));
      openWindow(false);
      assertTrue(ui(() -> proposals(view.proposals()).proposal().canUndoSolve()));
      assertArrayEquals(JobSite.BYTES, Files.readAllBytes(site.resolve(solved)));
    } finally {
      discard.complete(null);
    }
  }

  @Test
  void aPressRacingTheDesignCheckAcceptsAsSoonAsItFinishes() throws Exception {
    var solved = channel.enableStore(site);
    preview(JobSite.DONE);
    var saving = new CompletableFuture<String>();
    var accept = ui(this::solveAcceptButton);
    PropertyChangeListener observed =
        event -> {
          if (!"Saving".equals(event.getNewValue())) return;
          // The controller sets Saving before submitting the editor operation. This observation
          // runs after the button and status have both changed but before editor completion.
          SwingUtilities.invokeLater(() -> {
            var progress = solveProgress();
            saving.complete(progress == null ? solveAdmission() : progress.getText());
          });
        };
    try {
      whileDesignCheckRuns(() -> {
        accept.addPropertyChangeListener("text", observed);
        BlockedButtons.assertInert(accept);
        assertFalse(agentMenuAction(ProposalController.ACCEPT).isEnabled(), this::solveAdmission);
        accept.doClick(0);
        assertNull(solveProgress(), "the disabled Review button does not start saving");
        queueSolveAccept();
        assertNull(solveConfirmation());
        assertFalse(Files.exists(site.resolve(solved)));
      });
      assertEquals("Saving solve files.", saving.get(20, TimeUnit.SECONDS));
    } finally {
      SwingUtilities.invokeAndWait(() -> accept.removePropertyChangeListener("text", observed));
    }

    awaitSolveAcceptance();
    assertArrayEquals(JobSite.BYTES, Files.readAllBytes(site.resolve(solved)));
  }

  @Test
  void aCheckStartedDuringSavingProgressStillKeepsTheSinglePress() throws Exception {
    var solved = channel.enableStore(site);
    preview(JobSite.DONE);

    runWhenAvailable(
        ProposalController.ACCEPT,
        () -> {
          var accept = solveAcceptButton();
          var check = new AtomicReference<SessionOperations.Token>();
          // Publishing progress can notify a listener before the editor reserves the files.
          PropertyChangeListener startCheck =
              event -> {
                if ("Saving".equals(event.getNewValue())) check.set(operations.begin());
              };
          accept.addPropertyChangeListener("text", startCheck);
          try {
            view.run(ProposalController.ACCEPT);
            assertNotNull(check.get());
            assertTrue(view.proposals().solveAcceptanceDeferred());
            assertEquals("Cancel accept", accept.getText());
            assertFalse(Files.exists(site.resolve(solved)));
          } finally {
            accept.removePropertyChangeListener("text", startCheck);
            var pending = check.get();
            if (pending != null) {
              pending.workerExited();
              pending.published();
            }
          }
        });

    awaitSolveAcceptance();
    assertArrayEquals(JobSite.BYTES, Files.readAllBytes(site.resolve(solved)));
  }

  @Test
  void disposalClearsWaitingAndAcceptedStatus() throws Exception {
    preview(JobSite.DONE);
    whileDesignCheckRuns(() -> {
      queueSolveAccept();
      view.dispose();
      assertNull(solveProgress());
    });
    assertFalse(Files.exists(site.resolve(JobSite.DATA)));

    openWindow(false);
    preview(JobSite.DONE);
    acceptSolve();
    SwingUtilities.invokeAndWait(() -> {
      assertNotNull(solveConfirmation());
      view.dispose();
      assertNull(solveConfirmation());
    });
    assertArrayEquals(JobSite.BYTES, Files.readAllBytes(site.resolve(JobSite.DATA)));
  }

  @Test
  void editingDuringTheWaitMakesTheQueuedAcceptOutOfDate() throws Exception {
    preview(JobSite.DONE);
    var file = Path.of("site.ae");
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(file));
    until(
        "open the site design",
        () ->
            ui(() ->
                file.equals(view.editorPanel().currentFile()) && !view.editorPanel().isBusy()));
    whileDesignCheckRuns(() -> {
      queueSolveAccept();
      var text = view.editorPanel().selectedEditor().area();
      text.setCaretPosition(text.getDocument().getLength());
      try (var focus = new DesignEditUndoTest.Focus()) {
        focus.type(text, '#');
      }
    });

    awaitStatus("This proposal is out of date: the design changed. Solve again.");
    assertUnacceptedSolve();
    assertNotNull(reason("proposal.accept"));
  }

  @Test
  void openingTheSolvedDesignDuringTheWaitMakesTheQueuedAcceptOutOfDate() throws Exception {
    connectSolveStateEngine(site.resolve(JobSite.DATA).toUri().toString());
    SwingUtilities.invokeAndWait(
        () -> view.proposals().jobStarted(JobSite.DONE, "org.example.solver", JobSite.BINDING));
    preview(JobSite.DONE);
    var editor = view.editorPanel();
    var file = Path.of(JobSite.BINDING.path());
    var generation = ui(editor::designEditGeneration);
    assertNull(ui(() -> editor.openVersion(file)));
    var saving = new AtomicBoolean();
    var check = ui(operations::begin);
    try {
      SwingUtilities.invokeAndWait(() -> {
        var accept = queueSolveAccept();
        accept.addPropertyChangeListener(
            "text",
            event -> {
              if ("Saving".equals(event.getNewValue())) saving.set(true);
            });
        editor.open(file);
      });
      until(
          "publish the opened design file version",
          () -> ui(() -> editor.openVersion(file) != null));
      assertEquals(generation, ui(editor::designEditGeneration));
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        check.workerExited();
        check.published();
      });
    }

    until("finish the queued press", this::settled);
    assertFalse(saving.get(), "the stale press must finish before Studio shows saving progress");
    awaitStatus("This proposal is out of date: the design changed. Solve again.");
    assertUnacceptedSolve();
    assertEquals(ReviewTestHooks.DESIGN_CHANGED, reason(ProposalController.ACCEPT));
  }

  @Test
  void aQueuedAcceptDoesNotFollowTheJobOntoAnotherConnection() throws Exception {
    preview(JobSite.DONE);
    var replacement = new AtomicReference<Object>();
    whileDesignCheckRuns(() -> {
      queueSolveAccept();
      ((LanguageServerSession) model.lsp()).disconnect();
      view.proposals().jobStarted(JobSite.DONE, "org.example.solver", JobSite.BINDING);
      replacement.set(currentOrigin());
    });

    awaitStatus("This solve was replaced or disconnected. Solve again.");
    assertUnacceptedSolve();
    assertNotNull(replacement.get());
    assertSame(replacement.get(), ui(this::currentOrigin));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void theCancelButtonAndReviewEscapeCancelOnlyTheQueuedAccept(boolean escape) throws Exception {
    preview(JobSite.DONE);
    whileDesignCheckRuns(() -> {
      var accept = queueSolveAccept();
      if (!escape) {
        accept.doClick(0);
      } else {
        var pane = proposals(view.proposals()).pane();
        var key = KeyStroke.getKeyStroke("ESCAPE");
        var binding =
            pane.component().getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(key);
        assertEquals("proposal.cancel-accept", binding);
        var pressed =
            new KeyEvent(
                accept, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ESCAPE, KeyEvent.CHAR_UNDEFINED);
        assertTrue(
            SwingUtilities.notifyAction(
                pane.component().getActionMap().get(binding), key, pressed, accept, 0));
      }
      assertNull(solveProgress());
      assertEquals("Accept", accept.getText());
      BlockedButtons.assertInert(accept);
    });
    // One short line, as a cancelled solve says it.
    var cancelled = statusText();
    assertTrue(cancelled.contains("Accept cancelled."), cancelled);
    until("finish the design check without accepting", this::settled);
    assertUnacceptedSolve();
    until("make Accept available after the design check", () -> reason("proposal.accept") == null);
  }

  private void whileDesignCheckRuns(Runnable action) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var token = operations.begin();
      try {
        action.run();
      } finally {
        token.workerExited();
        token.published();
      }
    });
  }

  private JButton queueSolveAccept() {
    var accept =
        component(
            proposals(view.proposals()).pane().component(), JButton.class, "reviewSolveAccept");
    // The editor and Review use the same admission rule.
    BlockedButtons.assertInert(accept);
    assertEquals(
        "Waiting for the design check to finish.", view.unavailableReason("proposal.accept"));
    view.run("proposal.accept");
    assertTrue(Buttons.acts(accept));
    assertEquals("Cancel accept", accept.getText());
    assertEquals("Waiting for the design check to finish.", solveProgress().getText());
    assertTrue(view.proposals().isOpen());
    return accept;
  }

  private void assertUnacceptedSolve() throws Exception {
    assertNull(ui(this::solveConfirmation));
    assertNull(ui(this::solveProgress));
    assertTrue(ui(() -> view.proposals().isOpen()));
    assertFalse(Files.exists(site.resolve(JobSite.DATA)));
    assertFalse(channel.methods().contains("ae/job/discard"));
  }

  @Test
  void acceptingAJobReturnsToThePreviouslySelectedTaskPane() throws Exception {
    SwingUtilities.invokeAndWait(() -> view.run("view.annotations"));
    assertEquals("annotations", ui(() -> view.dockHost().selectedTaskPane()));

    preview(JobSite.DONE);
    assertEquals("review", ui(() -> view.dockHost().selectedTaskPane()));

    acceptSolve();

    assertEquals("annotations", ui(() -> view.dockHost().selectedTaskPane()));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void decidingReviewReturnsToTheElementAndCaretWhenWorkHasNotMoved(boolean accept)
      throws Exception {
    channel.enableStore(site);
    SwingUtilities.invokeAndWait(() -> {
      view.proposals().jobStarted(JobSite.DONE, "org.example.solver", JobSite.BINDING);
      view.proposals().registerCheckpointStore("data/stores/org.example.solver");
    });
    // The recorded edit has no open-buffer version, so Accept uses a closed target file.
    var file = Path.of(accept ? "approach.ae" : "decks.ae");
    var selection = accept ? "ramp" : "crossing";
    if (accept) Files.writeString(site.resolve(file), "deck ramp {\n  grade = 3\n}\n");
    var editor = ui(() -> component(view, EditorPanel.class, null));
    SwingUtilities.invokeAndWait(() -> editor.open(file, 1, 1));
    until(() -> ui(() -> (file + ":1").equals(view.caretPlace())));
    SwingUtilities.invokeAndWait(() -> view.previewSlice().choose(selection));

    step("job.preview-result");
    assertTrue(ui(() -> view.proposals().isOpen()), statusText());
    if (accept) acceptSolve();
    else step("proposal.reject");
    assertFalse(ui(() -> view.proposals().isOpen()), statusText());

    assertEquals(selection, ui(() -> view.previewSlice().selected()));
    assertEquals(file + ":1", ui(view::caretPlace));
  }

  @Test
  void fileOnlyAcceptanceRecompilesAndReadsSolvedMembersWithoutADesignEdit() throws Exception {
    var uri = site.resolve(JobSite.DATA).toUri().toString();
    var lsp = connectSolveStateEngine(uri);
    var absent = new CompletableFuture<Void>();
    var current = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> {
      component(view, ElementInspector.class, null)
          .onMembers(selected -> {
            if (selected == null) return;
            var state = selected.members().solved().get("solution");
            if (state == SolveState.ABSENT) absent.complete(null);
            if (state == SolveState.CURRENT) current.complete(null);
          });
      view.editorPanel().open(Path.of("decks.ae"));
      view.previewSlice().choose("crossing");
      view.proposals().jobStarted(JobSite.OPEN_FILE, "org.example.solver", JobSite.BINDING);
    });
    absent.get(20, TimeUnit.SECONDS);
    until("finish opening the design file", () -> !ui(() -> view.editorPanel().isBusy()));
    var staged = site.resolve(".ae/jobs").resolve(JobSite.OPEN_FILE).resolve("solution");
    Files.createDirectories(staged.getParent());
    Files.write(staged, JobSite.BYTES);
    preview(JobSite.OPEN_FILE);
    acceptSolve();
    assertArrayEquals(JobSite.BYTES, Files.readAllBytes(site.resolve(JobSite.DATA)));
    current.get(20, TimeUnit.SECONDS);
    assertEquals(
        Map.of("event", Map.of("uri", uri, "type", 1L), "changes", 0L),
        lsp.request("test/observation", Map.of()).get(5, TimeUnit.SECONDS));
    assertEquals(JobSite.BEFORE, read("decks.ae"));
  }

  private LanguageServerSession connectSolveStateEngine(String uri) throws Exception {
    var script = temp.resolve("solve-state.py");
    Files.writeString(
        script,
        """
        import json, sys
        docs={}; event=None; changes=0; watched={}
        element=dict(name='crossing',kind='deck',component='kernel')
        span=dict(start=dict(line=0,character=0),end=dict(line=19,character=1))
        while True:
          size=None
          while (line:=sys.stdin.buffer.readline()).strip():
            if line.lower().startswith(b'content-length:'): size=int(line.split(b':')[1])
          if size is None: break
          m=json.loads(sys.stdin.buffer.read(size)); method=m['method']; p=m.get('params') or {}
          r=None; retained=dict(snapshot=('2' if event else '1')*64,versions=docs,stale=False)
          if method=='initialize': r={'capabilities':{'positionEncoding':'utf-16'}}
          elif method in ('textDocument/didOpen','textDocument/didChange'):
            d=p['textDocument']; docs[d['uri'].rsplit('/',1)[1]]=d['version']
            if method=='textDocument/didChange': changes+=1
          elif method=='workspace/didChangeWatchedFiles':
            for entry in p['changes']:
              watched.setdefault(entry['uri'].rsplit('/',1)[1],entry['type'])
              if entry['uri']==sys.argv[1] and entry['type']==1: event=entry
          elif method=='ae/elements': r=dict(retained,elements=[dict(element,path='decks.ae',range=span,lowered=True)])
          elif method=='ae/workspace/members': r=dict(retained,compile=1,element=element,members=[],solved={'solution':'current' if event else 'absent'})
          elif method=='ae/workspace/settings': r=dict(retained,compile=1,groups=[])
          elif method=='ae/elementCells': r=dict(retained,runs=[])
          elif method=='test/observation': r=dict(event=event,changes=changes)
          elif method=='test/watched': r=watched
          elif method=='exit': break
          if 'id' in m:
            b=json.dumps(dict(jsonrpc='2.0',id=m['id'],result=r)).encode()
            sys.stdout.buffer.write(('Content-Length: %d\\r\\n\\r\\n'%len(b)).encode()+b); sys.stdout.buffer.flush()
        """);
    var lsp = (LanguageServerSession) model.lsp();
    // The Inspector gates member reads on trust, including a test-started engine.
    preferences.setSiteTrust(site, true);
    lsp.connect(List.of("python3", script.toString(), uri), site);
    EngineWaits.await(
        lsp,
        () -> !lsp.elements().isEmpty(),
        Duration.ofSeconds(20),
        () -> "The engine did not retain elements");
    return lsp;
  }

  @Test
  void sourceUndoAndRedoReplayAnAcceptedSolveWithItsStoreBeforeClosingReview() throws Exception {
    var solved = channel.enableStore(site);
    var companion = "data/stores/org.example.solver/crossing/ground.bin";
    SwingUtilities.invokeAndWait(
        () -> view.proposals().jobStarted(JobSite.DONE, "org.example.solver", JobSite.BINDING));
    step("job.preview-result");
    acceptSolve();
    assertTrue(Files.exists(site.resolve(solved)));
    assertEquals("ground", read(companion));
    var file = Path.of("decks.ae");
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(file));
    until(() ->
        ui(() -> file.equals(view.editorPanel().currentFile()) && !view.editorPanel().isBusy()));
    for (boolean redo : List.of(false, true)) {
      // A file operation counts as pending until its worker has exited, which can trail the
      // result it published. The history command refuses with "Wait for the current file
      // operation." until then, so the key is pressed when the editor says it will run.
      until(() -> ui(() -> view.editorPanel().designHistoryReason(redo)) == null);
      SwingUtilities.invokeAndWait(() -> {
        var area = view.editorPanel().selectedEditor().area();
        assertEquals(
            redo ? "Redo Accept solve" : "Undo Accept solve", view.historyActionName(redo, area));
        try (var focus = new DesignEditUndoTest.Focus()) {
          focus.press(area, redo ? "edit.redo" : "edit.undo");
        }
      });
      until(() -> Files.exists(site.resolve(solved)) == redo && settled());
      assertEquals(redo, Files.exists(site.resolve(companion)));
      assertEquals(JobSite.BEFORE, ui(() -> view.editorPanel().currentText()));
    }
    assertEquals("ground", read(companion));
    assertTrue(ui(() -> proposals(view.proposals()).proposal().canUndoSolve()));
  }

  @Test
  void keyboardRedoKeepsAnotherSolveInReviewAndItsUndoTargetsTheSavedDecision() throws Exception {
    var review = new SolveComparison(Theme.DARK);
    review.openInPlan();
    runWhenAvailable(
        ProposalController.ACCEPT,
        () -> {
          var accept = agentMenuAction(ProposalController.ACCEPT);
          assertTrue(Buttons.acts(accept), this::solveAdmission);
          accept.doClick(0);
          assertSaving(solveAcceptButton());
        });
    awaitSolveAcceptance();
    var savedDecision = ui(() -> proposals(view.proposals()).lastAcceptanceForTest());
    runWhenAvailable("edit.undo-workspace-edit", this::pressPreviewUndo);
    until("undo the saved solve", this::settled);
    assertArrayEquals(review.saved, Files.readAllBytes(review.data));
    assertComparisonCleared();

    review.openInPlan();
    runWhenAvailable("edit.redo-workspace-edit", () -> pressPreviewHistory(true));
    until("redo the saved solve while the second result is in review", this::settled);
    assertArrayEquals(JobSite.BYTES, Files.readAllBytes(review.data));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(view.proposals().isOpen());
      var proposed = previewButton("solvePreviewProposed");
      assertTrue(proposed.isSelected());
      var card = SwingUtilities.getAncestorOfClass(JPanel.class, solveAcceptButton());
      for (var parent = card;
          parent != proposals(view.proposals()).pane().component();
          parent = parent.getParent())
        assertTrue(parent.isVisible(), "the active review card is visible after redo");
      assertNull(view.unavailableReason(ProposalController.TOGGLE_PREVIEW));
      assertNotNull(view.unavailableReason(ReviewTestHooks.UNDO_ACCEPT));
      assertNull(solveConfirmation());
    });

    step(ReviewTestHooks.REJECT);
    assertComparisonCleared();
    assertSame(savedDecision, ui(() -> proposals(view.proposals()).lastAcceptanceForTest()));
    runWhenAvailable(
        ReviewTestHooks.UNDO_ACCEPT,
        () -> {
          var undo =
              component(
                  proposals(view.proposals()).pane().component(),
                  JButton.class,
                  "undoAcceptedSolve");
          assertTrue(Buttons.acts(undo));
          undo.doClick(0);
        });
    until("undo the same saved decision from the Review pane", this::settled);
    assertArrayEquals(review.saved, Files.readAllBytes(review.data));
  }

  private JMenuItem agentMenuAction(String id) {
    var bar = MenuBars.build(view);
    for (int index = 0; index < bar.getMenuCount(); index++) {
      JMenu menu = bar.getMenu(index);
      if (!"Agent".equals(menu.getText())) continue;
      for (var listener : menu.getMenuListeners()) listener.menuSelected(new MenuEvent(menu));
      for (var entry : menu.getMenuComponents()) {
        if (entry instanceof JMenuItem item && id.equals(item.getClientProperty("studio.actionId")))
          return item;
      }
    }
    throw new AssertionError("Missing Agent menu action " + id);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void undoBothRestoresAnAcceptedSolveAndLaterTypingAsOneStep(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.switchTo(theme));
    var solved = acceptSolveAndType();
    String typed = JobSite.BEFORE + "#";
    var sheets = observeHistoryConfirmations();
    runWhenAvailable("edit.undo-workspace-edit", this::pressPreviewUndo);
    var confirmation = nextConfirmation(sheets);
    assertEquals(
        "Undoing Accept solve also undoes your later typing in decks.ae.",
        ui(confirmation::headingText));
    assertEquals("Undo both", ui(() -> confirmation.primaryButton().getText()));
    assertEquals(confirmation.closeButton(), ui(confirmation::defaultButton));
    ReviewScreenshotTest.shoot("undo-both", theme, confirmation, confirmation.getPreferredSize());
    SwingUtilities.invokeAndWait(() -> confirmation.closeButton().doClick(0));
    assertEquals(typed, ui(() -> view.editorPanel().currentText()));
    assertTrue(Files.exists(site.resolve(solved)));

    runWhenAvailable("edit.undo-workspace-edit", this::pressPreviewUndo);
    var repeated = nextConfirmation(sheets);
    assertNotSame(confirmation, repeated);
    SwingUtilities.invokeAndWait(() -> repeated.primaryButton().doClick(0));
    until(() -> !Files.exists(site.resolve(solved)) && settled());
    assertEquals(JobSite.BEFORE, ui(() -> view.editorPanel().currentText()));
    SwingUtilities.invokeAndWait(() -> {
      var area = view.editorPanel().selectedEditor().area();
      assertEquals("Redo Accept solve", view.historyActionName(true, area));
      try (var focus = new DesignEditUndoTest.Focus()) {
        focus.press(area, "edit.redo");
      }
    });
    until(() ->
        Files.exists(site.resolve(solved))
            && typed.equals(ui(() -> view.editorPanel().currentText())));
    assertEquals(
        "Undo Accept solve",
        ui(() -> view.historyActionName(false, view.editorPanel().selectedEditor().area())));
    runWhenAvailable("edit.undo-workspace-edit", this::pressPreviewUndo);
    until(() -> !Files.exists(site.resolve(solved)) && settled());
    assertEquals(JobSite.BEFORE, ui(() -> view.editorPanel().currentText()));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void undoWithClosedHistoryDiscardsOnlyAfterConfirmation(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.switchTo(theme));
    var solved = acceptSolveAndClose();
    var sheets = observeHistoryConfirmations();
    previewUndo();
    var confirmation = nextConfirmation(sheets);
    assertEquals(
        "Undo Accept solve and put decks.ae back to how it was before it?",
        ui(confirmation::headingText));
    assertTrue(ui(confirmation::blocksReturn));
    assertSame(ui(confirmation::closeButton), ui(confirmation::defaultButton));
    assertEquals(
        "Undo and discard later changes", ui(() -> confirmation.primaryButton().getText()));
    ReviewScreenshotTest.shoot(
        "undo-discard-later", theme, confirmation, confirmation.getPreferredSize());
    SwingUtilities.invokeAndWait(() -> confirmation.closeButton().doClick(0));
    assertTrue(Files.exists(site.resolve(solved)));
    assertEquals(JobSite.BEFORE + "#", read("decks.ae"));

    previewUndo();
    var repeated = nextConfirmation(sheets);
    assertNotSame(confirmation, repeated);
    SwingUtilities.invokeAndWait(() -> repeated.primaryButton().doClick(0));
    until(() -> !Files.exists(site.resolve(solved)) && settled());
    assertEquals(JobSite.BEFORE, read("decks.ae"));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aSecondChangedFileRefusesUndoBeforeShowingTheSheetOrWriting(boolean closed)
      throws Exception {
    var solved = closed ? acceptSolveAndClose() : acceptSolveAndType();
    var companion = "data/stores/org.example.solver/crossing/ground.bin";
    Files.writeString(site.resolve(companion), "changed separately");
    var sheet = new AtomicReference<DialogScaffold>();
    SwingUtilities.invokeAndWait(() -> view.editorPanel().onHistoryConfirmation(sheet::set));
    byte[] accepted = Files.readAllBytes(site.resolve(solved));
    previewUndo();
    awaitStatus(companion + " changed since this decision");
    assertNull(sheet.get());
    assertArrayEquals(accepted, Files.readAllBytes(site.resolve(solved)));
    assertEquals("changed separately", read(companion));
    if (closed) assertEquals(JobSite.BEFORE + "#", read("decks.ae"));
    else assertEquals(JobSite.BEFORE + "#", ui(() -> view.editorPanel().currentText()));
  }

  /// The dialog standard for a choice that destroys work: the destructive choice is never the
  /// default or filled. Where a safe choice sits beside it (Save beside Discard changes), Save is
  /// filled and the default and Return saves; where every choice but Cancel destroys something,
  /// Cancel is the default and Return, wherever focus is, only cancels.
  @Test
  void returnNeverTakesADestructiveChoice() throws Exception {
    acceptSolveAndClose();
    var confirmations = observeHistoryConfirmations();
    previewUndo();
    var undo = nextConfirmation(confirmations);
    var ran = new AtomicInteger();
    var answers = new ArrayList<Integer>();
    SwingUtilities.invokeAndWait(() -> {
      var file = Path.of("decks.ae");
      var withSave =
          Map.of(
              "close tab",
                  WorkspaceView.unsavedChoice("Save changes to decks.ae?", "Save", answers::add),
              "close site or quit",
                  WorkspaceView.unsavedChoice(
                      "Save changes before closing this site?", "Save all", answers::add),
              "reload dirty file",
                  WorkspaceView.unsavedChoice(
                      "Save changes before reloading decks.ae?", "Save", answers::add));
      for (var entry : withSave.entrySet()) {
        var dialog = entry.getValue();
        var save = dialog.primaryButton();
        var discard = button(dialog, "Discard changes");
        assertTrue(save.getText().startsWith("Save"), entry.getKey());
        assertSame(save, dialog.defaultButton(), entry.getKey() + ": Save is the default");
        assertEquals(Buttons.Role.PRIMARY, role(save));
        assertEquals(
            Buttons.Role.SECONDARY,
            role(discard),
            entry.getKey() + ": Discard changes is outlined");
        assertFalse(((JButton) discard).isDefaultCapable(), entry.getKey());
        answers.clear();
        assertTrue(dialog.answerReturn(enter(discard)), entry.getKey());
        assertTrue(dialog.dismissed(), entry.getKey());
        assertEquals(List.of(1), answers, entry.getKey() + ": Return saves");
      }
      var destructive =
          Map.of(
              "external save conflict",
                  WorkspaceView.saveConflictChoice(file, _ -> ran.incrementAndGet()),
              "forget extension decision",
                  ExtensionTestHooks.forgetDialog(
                      "Earthworks", "a".repeat(64), ran::incrementAndGet),
              "undo and discard later", undo);
      for (var entry : destructive.entrySet()) {
        var dialog = entry.getValue();
        assertTrue(dialog.blocksReturn(), entry.getKey());
        assertSame(dialog.closeButton(), dialog.defaultButton(), entry.getKey());
        assertEquals("Cancel", dialog.closeButton().getText(), entry.getKey());
        assertFalse(dialog.primaryButton().isDefaultCapable(), entry.getKey());
        for (var button : buttonsIn(dialog))
          assertNotEquals(
              Buttons.Role.PRIMARY,
              role(button),
              entry.getKey() + ": " + button.getText() + " is drawn as the main action");
        assertTrue(dialog.answerReturn(enter(dialog.primaryButton())), entry.getKey());
        assertTrue(dialog.dismissed(), entry.getKey() + ": Return cancels");
        assertEquals(0, ran.get(), entry.getKey());
      }
      undo.dismiss();
    });
    assertEquals(0, ran.get());
  }

  private static Buttons.Role role(AbstractButton button) {
    return Buttons.role(button);
  }

  private static AbstractButton button(Container root, String label) {
    return buttonsIn(root).stream()
        .filter(b -> label.equals(b.getText()))
        .findFirst()
        .orElseThrow(() -> new AssertionError("No " + label));
  }

  /// Return as a sheet's window delivers it, with focus on the given control.
  private static KeyEvent enter(Component focused) {
    return new KeyEvent(focused, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ENTER, '\n');
  }

  private static List<AbstractButton> buttonsIn(Container root) {
    var found = new ArrayList<AbstractButton>();
    for (var child : root.getComponents()) {
      if (child instanceof AbstractButton button) found.add(button);
      if (child instanceof Container container) found.addAll(buttonsIn(container));
    }
    return found;
  }

  private String acceptSolveAndClose() throws Exception {
    var solved = acceptSolveAndType();
    var saved = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().saveCurrent(outcome -> saved.countDown()));
    assertTrue(saved.await(5, TimeUnit.SECONDS));
    assertEquals(JobSite.BEFORE + "#", read("decks.ae"));
    assertTrue(ui(() -> view.editorPanel().closeCurrent()));
    return solved;
  }

  private String acceptSolveAndType() throws Exception {
    var solved = channel.enableStore(site);
    preview(JobSite.DONE);
    acceptSolve();
    assertArrayEquals(JobSite.BYTES, Files.readAllBytes(site.resolve(solved)));
    var file = Path.of("decks.ae");
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(file));
    until(() ->
        ui(() -> file.equals(view.editorPanel().currentFile()) && !view.editorPanel().isBusy()));
    SwingUtilities.invokeAndWait(() -> {
      var area = view.editorPanel().selectedEditor().area();
      area.setCaretPosition(area.getDocument().getLength());
      try (var focus = new DesignEditUndoTest.Focus()) {
        focus.type(area, '#');
      }
    });
    assertEquals(JobSite.BEFORE + "#", ui(() -> view.editorPanel().currentText()));
    return solved;
  }

  private void previewUndo() throws Exception {
    // The key does nothing while the editor or the review still works on the last step.
    until("settle before the undo", () -> settled() && !ui(view.editorPanel()::isBusy));
    SwingUtilities.invokeAndWait(this::pressPreviewUndo);
  }

  private LinkedBlockingQueue<DialogScaffold> observeHistoryConfirmations() throws Exception {
    var confirmations = new LinkedBlockingQueue<DialogScaffold>();
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().onHistoryConfirmation(confirmations::add));
    return confirmations;
  }

  private DialogScaffold nextConfirmation(LinkedBlockingQueue<DialogScaffold> confirmations)
      throws Exception {
    var sheet = confirmations.poll(20, TimeUnit.SECONDS);
    if (sheet == null)
      throw new AssertionError("Undo did not show a confirmation. Status: " + statusText());
    return sheet;
  }

  private void pressPreviewUndo() {
    pressPreviewHistory(false);
  }

  private void pressPreviewHistory(boolean redo) {
    var pane = view.view3dPane();
    pane.setMode(ViewMode.PLAN);
    try (var focus = new DesignEditUndoTest.Focus()) {
      focus.press(pane.sliceView(), redo ? "edit.redo" : "edit.undo");
    }
  }

  @Test
  void thePaletteRunsUndoForAnAcceptedSolveAfterReopeningTheSite() throws Exception {
    preview(JobSite.DONE);
    acceptSolve();
    SwingUtilities.invokeAndWait(view::dispose);
    openWindow(false);
    SwingUtilities.invokeAndWait(() -> {
      var pane = proposals(view.proposals()).pane();
      assertEquals(
          "Undo Accept solve",
          component(pane.component(), JButton.class, "undoAcceptedSolve").getText());
      assertFalse(component(pane.component(), JLabel.class, "solveAcceptedAt").getText().isBlank());
      CommandPaletteTest.chooseUndoLastAccept(view);
    });
    until(this::settled);
    assertFalse(Files.exists(site.resolve(JobSite.DATA)));
    assertNotNull(reason("proposal.undo-accept"));
  }

  @Test
  void aDiscardThatFailsIsSaidAndTheAcceptStands() throws Exception {
    SwingUtilities.invokeAndWait(view::dispose);
    openWindow(true);
    var data = observeProposedData(new ArrayList<>());
    SwingUtilities.invokeAndWait(() ->
        data.onDecision(ignored -> {
          // A module can enter a nested event loop before Studio finishes publishing acceptance.
          var loop = Toolkit.getDefaultToolkit().getSystemEventQueue().createSecondaryLoop();
          SwingUtilities.invokeLater(loop::exit);
          loop.enter();
        }));
    preview(JobSite.DONE);

    acceptSolve();

    assertFalse(ui(() -> view.proposals().isOpen()));
    assertTrue(
        ui(() -> proposals(view.proposals()).proposal().canUndoAccept()), "the accept stands");
    assertEquals(JobSite.BEFORE, read("decks.ae"));
    awaitStatus("The engine did not discard");
    var status = statusText();
    assertTrue(status.contains("The engine did not discard job 532fe18c511a"), status);
    assertTrue(status.contains("The connection to the engine ended"), status);
    assertFalse(status.contains("ae serve"), status);
    assertTrue(status.contains("The accept stands"), status);
    assertNotNull(ui(this::solveConfirmation));
  }

  @Test
  void aResultWithNoEditOpensNoProposalAndSaysWhyFromTheReport() throws Exception {
    chosen.set(JobSite.STOPPED);
    step("job.preview-result");

    assertFalse(ui(() -> view.proposals().isOpen()));
    assertNull(ui(() -> proposals(view.proposals()).review()));
    assertEquals(JobSite.BEFORE, read("decks.ae"));
    assertTrue(statusText().contains("The solve stopped before producing a result."), statusText());
    // Nothing was asked of the checkpoints, and nothing is left to end.
    assertNotNull(reason("proposal.accept"));
  }

  @Test
  void aRefusedEditIsExplainedFromTheRefusal() throws Exception {
    chosen.set(JobSite.REFUSED);
    step("job.preview-result");

    assertFalse(ui(() -> view.proposals().isOpen()));
    assertTrue(
        statusText().contains("The element’s file has changed since the job started"),
        statusText());
  }

  @Test
  void anEditThatCannotBeAppliedLeavesTheSiteAsItWasAndClosesTheProposal() throws Exception {
    // The edit is for the open text of the file (version 1), and the file is not open; the job's
    // directory has no file either.
    chosen.set(JobSite.OPEN_FILE);
    step("job.preview-result");
    assertTrue(statusText().contains("couldn’t open"), statusText());

    assertFalse(ui(() -> view.proposals().isOpen()));
    assertEquals(JobSite.BEFORE, read("decks.ae"));
    assertFalse(Files.exists(site.resolve(JobSite.DATA)));
  }

  @Test
  void anUnknownJobIsSaidAndNothingIsStarted() throws Exception {
    chosen.set("0".repeat(64));
    step("job.preview-result");

    assertFalse(ui(() -> view.proposals().isOpen()));
    assertTrue(
        statusText().contains("The engine doesn’t have a result for job 000000000000."),
        statusText());
    assertEquals(
        "Details",
        ui(() -> component(view.statusBar(), JButton.class, "statusRecovery").getText()));
  }

  // Plants: a headline that leaves a stop's position to Details, and one that makes a single
  // cell of an area or says a position twice.
  @Test
  void aStopHeadlineSaysWhereTheSolveStopped() {
    var cell = new org.assemblyengine.studio.serve.Point(83, -42, 75);
    var area = new Span(cell, new org.assemblyengine.studio.serve.Point(90, -40, 80));
    assertEquals(
        "The deck is blocked. At 83, -42, 75.",
        JobReport.stopSummary(
            "Span 1",
            new JobClient.Stop("The deck is blocked. Clear it.", new Span(cell, cell)),
            true));
    assertEquals(
        "The deck is blocked.",
        JobReport.stopSummary(
            "Span 1", new JobClient.Stop("The deck is blocked. Clear it.", area), true));
    var named = new JobClient.Stop("The check failed. It found [1, 2, 3]. Clear it.", area);
    assertEquals(
        "The check failed. It found [1, 2, 3].", JobReport.stopSummary("Span 1", named, true));
    assertEquals(
        "The check at [1, 2, 3] failed.",
        JobReport.stopSummary(
            "Span 1", new JobClient.Stop("The check at [1, 2, 3] failed.", area), true));
  }

  @Test
  void stopHeadlineUsesOnlyDeclaredBuilderCopy() {
    var point = new org.assemblyengine.studio.serve.Point(1, 2, 3);
    var stop =
        new JobClient.Stop("The pad is too high. The ground ends at Y 2.", new Span(point, point));
    assertTrue(stop.subject().isEmpty());
    assertEquals(
        "The pad is too high. At 1, 2, 3.", JobReport.stopSummary("Pad grade", stop, true));
    assertEquals(
        "Pad grade could not be solved here. At 1, 2, 3.",
        JobReport.stopSummary("Pad grade", stop, false));
    assertTrue(JobReport.stopDetail(stop).startsWith(stop.reason()));
  }

  @Test
  void aJobIdThatIsNotOneIsRefusedBeforeAnyRequest() throws Exception {
    chosen.set("not a job");
    step("job.preview-result");

    assertTrue(statusText().contains("64 lowercase hexadecimal digits"), statusText());
    assertTrue(channel.sent.isEmpty());
  }

  @Test
  void previewReturnsToTheOpenJobAndSendBackHasNoAgentToReach() throws Exception {
    assertNull(reason("job.preview-result"));
    assertEquals("alt meta J", Actions.get("job.preview-result").mac());
    assertNotNull(Actions.get("job.preview-result").keyStroke());

    preview(JobSite.DONE);

    assertNull(reason("job.preview-result"));
    int requests = channel.sent.size();
    step("job.preview-result");
    assertTrue(ui(() -> view.proposals().isOpen()));
    assertEquals(requests, channel.sent.size(), "returning to Review does not fetch again");
    assertNotNull(reason("proposal.send-back"));
    var designCheckFinished = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(
        () -> operations.whenIdle(() -> designCheckFinished.complete(null)));
    designCheckFinished.get(20, TimeUnit.SECONDS);
    until("offer the acceptance", () -> reason("proposal.accept") == null);
    assertNull(reason("proposal.reject"));
  }

  @Test
  void aDemoWindowSaysItAppliesNoJobResult() throws Exception {
    var demo = DemoSite.open(ROOT.resolve("demo/sites/neotrains-east"));
    var window = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> window[0] = new WorkspaceView(demo));
    try {
      assertEquals(
          "A job’s result is applied to the site’s files, which requires a local site. The demo"
              + " changes no files.",
          ui(() -> window[0].unavailableReason("job.preview-result")));
    } finally {
      SwingUtilities.invokeAndWait(window[0]::dispose);
    }
  }

  @Test
  void closingTheWindowRetiresTheUnacceptedSolve() throws Exception {
    preview(JobSite.DONE);
    SwingUtilities.invokeAndWait(view::dispose);
    openWindow(false);
    assertFalse(ui(() -> view.proposals().isOpen()));
    assertFalse(Files.exists(site.resolve(JobSite.DATA)));
  }
}
