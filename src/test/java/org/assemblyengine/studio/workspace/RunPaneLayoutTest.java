package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.await;
import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.onEdt;
import static org.assemblyengine.studio.workspace.StudioDeskTest.find;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JList;
import javax.swing.JRootPane;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.checkpoint.FileChange;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.cli.RenderGeneration;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.dock.DockActions;
import org.assemblyengine.studio.workspace.dock.PaneRegion;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.assemblyengine.studio.workspace.run.RunPane;
import org.assemblyengine.studio.workspace.run.RunTestHooks;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class RunPaneLayoutTest {
  private static final Path DEMO = Path.of("demo");
  private static final String COMMAND =
      """
      Executable: "ae"
      Working directory: "demo/sites/neotrains-east"
      Arguments:
        "--json"
        "fetch"
        "snapshot"
        "--server"
        "main"
      """;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void theSplitDrawerShowsACompleteEventInEditWithReviewAndInPlan(Theme theme) throws Exception {
    var recording =
        Files.readAllLines(DEMO.resolve("commands/neotrains-east/fetch-snapshot.jsonl"));
    var review = reviewFixture();
    var workspace = onEdt(() -> open(theme));
    try {
      await("loaded demo site", () -> !workspace.view().loading());
      SwingUtilities.invokeAndWait(() -> workspace.resize(640));
      SwingUtilities.invokeAndWait(() -> workspace.openReviewAndRun(review, recording));
      verifyCompactHeights(workspace);
      onEdt(() -> {
        assertTrue(workspace.view().dockHost().isOpen("editor"));
        verifyCommandDetails(workspace, theme, "edit-review");
        return null;
      });
      await(
          "saved plan catalog", () -> workspace.view().unavailableReason("go.newest-plan") == null);
      SwingUtilities.invokeAndWait(() -> workspace.view().run("go.newest-plan"));
      await("loaded saved plan", () -> workspace.view().previewData().displayedPlan() != null);
      SwingUtilities.invokeAndWait(() -> {
        workspace.view().run("studio.review-plan");
        workspace.view().run("view.runs");
      });
      verifyCompactHeights(workspace);
      onEdt(() -> {
        assertTrue(workspace.view().dockHost().isOpen("view3d"));
        assertFalse(workspace.view().dockHost().isOpen("editor"));
        verifyCommandDetails(workspace, theme, "plan");
        verifyExpandedLayout(workspace);
        return null;
      });
    } finally {
      workspace.close();
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void theRunActionsFitAndWorkWithReviewOpen(Theme theme) throws Exception {
    var review = reviewFixture();
    var workspace = onEdt(() -> open(theme));
    try {
      await("loaded demo site", () -> !workspace.view().loading());
      SwingUtilities.invokeAndWait(() -> {
        workspace.resize(640);
        workspace.openReviewAndRun(review, List.of());
      });
      var render = failedRender(workspace.view());
      await("finished render report", () -> !render.running());
      onEdt(() -> {
        verifyResultAction(workspace, render, theme);
        verifyRunActions(workspace);
        return null;
      });
    } finally {
      workspace.close();
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void theDrawerToggleKeepsFocusAndFollowsTheAvailableHeight(Theme theme) throws Exception {
    var review = reviewFixture();
    var workspace = onEdt(() -> open(theme));
    try {
      await("loaded demo site", () -> !workspace.view().loading());
      onEdt(() -> {
        workspace.resize(640);
        workspace.openReviewAndRun(review, List.of());
        workspace.settleLayout();
        try (var focus = new DrawerFocus()) {
          verifyDrawerToggle(workspace, focus, "Run", theme);
          workspace.view().run("view.findings");
          workspace.settleLayout();
          verifyDrawerToggle(workspace, focus, "Findings", theme);
        }
        return null;
      });
    } finally {
      workspace.close();
    }
  }

  private static void verifyDrawerToggle(
      Mounted workspace, DrawerFocus focus, String title, Theme theme) throws IOException {
    var root = workspace.root();
    var view = workspace.view();
    var dock = view.dockHost();
    var pane = dock.selectedDrawerPane();
    var work = workspace.workBounds();
    var sizes = dock.sizes();
    var toggle = assertControlFits(root, "studio.expand-drawer");
    assertActionLabel(toggle, "Expand", "Expand " + title);
    focus.grant(toggle);

    pressSpace(toggle);
    workspace.settleLayout();
    assertSame(toggle, focus.getFocusOwner());
    assertSame(toggle, assertControlFits(root, "studio.expand-drawer"));
    assertActionLabel(toggle, "Restore", "Restore " + title + " to split view");
    assertTrue(dock.bottomExpanded());
    assertFalse(dock.isOpen("editor") || dock.isOpen("view3d"));

    workspace.resize(390);
    workspace.settleLayout();
    view.run("studio.expand-drawer");
    assertAutoFullDrawer(workspace, pane);
    var close = assertControlFits(root, "studio.close-drawer");
    assertSame(close, focus.getFocusOwner());
    workspace.screenshot(pane + "-height-limited", theme);

    workspace.resize(640);
    workspace.settleLayout();
    assertTrue(dock.bottomExpanded());
    assertSame(close, focus.getFocusOwner());
    assertSame(toggle, assertControlFits(root, "studio.expand-drawer"));
    assertActionLabel(toggle, "Restore", "Restore " + title + " to split view");
    focus.grant(toggle);
    pressSpace(toggle);
    workspace.settleLayout();
    assertSame(toggle, focus.getFocusOwner());
    assertActionLabel(toggle, "Expand", "Expand " + title);
    assertEquals(work, workspace.workBounds());

    workspace.resize(390);
    workspace.settleLayout();
    view.run("studio.expand-drawer");
    assertAutoFullDrawer(workspace, pane);
    workspace.resize(640);
    workspace.settleLayout();
    assertActionLabel(toggle, "Expand", "Expand " + title);
    assertFalse(dock.bottomExpanded());
    assertEquals(work, workspace.workBounds());
    assertEquals(sizes, dock.sizes());
  }

  private static void assertAutoFullDrawer(Mounted workspace, String pane) {
    // The toolbar shows Restore work once the desk below it has decided the fit.
    workspace.settleLayout();
    var view = workspace.view();
    var dock = view.dockHost();
    assertNull(find(workspace.root(), JButton.class, "studio.expand-drawer"));
    assertControlFits(workspace.root(), "studio.restore-work");
    assertTrue(dock.bottomExpanded());
    assertEquals(
        "Make the window taller to split the drawer.",
        view.unavailableReason("studio.expand-drawer"));
    assertEquals(pane, dock.selectedDrawerPane());
    assertFalse(dock.closedPanes().contains(pane));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void movingRunKeepsTheResizeControlInSyncWithDrawerFit(Theme theme) throws Exception {
    var workspace = onEdt(() -> open(theme));
    try {
      await("loaded demo site", () -> !workspace.view().loading());
      onEdt(() -> {
        verifyRunPlacement(workspace, theme);
        return null;
      });
    } finally {
      workspace.close();
    }
  }

  private static void verifyRunPlacement(Mounted workspace, Theme theme) throws IOException {
    var view = workspace.view();
    var root = workspace.root();
    workspace.resize(640);
    view.run("view.runs");
    workspace.settleLayout();
    var toggle = assertControlFits(root, "studio.expand-drawer");
    var close = assertControlFits(root, "studio.close-drawer");
    assertActionLabel(toggle, "Expand", "Expand Run");

    try (var focus = new DrawerFocus()) {
      focus.grant(close);
      workspace.resize(390);
      assertAutoFullDrawer(workspace, "run");
      moveFocusedRun(view, PaneRegion.BOTTOM);
      assertAutoFullDrawer(workspace, "run");
      workspace.settleLayout();
      workspace.screenshot("run-moved-bottom-height-limited", theme);

      workspace.resize(640);
      assertSame(toggle, assertControlFits(root, "studio.expand-drawer"));
      moveFocusedRun(view, PaneRegion.LEFT);
      assertEquals("run", view.dockHost().selectedTaskPane());
      assertNull(view.dockHost().selectedDrawerPane());
      assertFalse(toggle.isVisible());

      workspace.resize(390);
      moveFocusedRun(view, PaneRegion.BOTTOM);
      assertAutoFullDrawer(workspace, "run");
      workspace.resize(640);
      assertNull(view.unavailableReason("studio.expand-drawer"));
      assertSame(toggle, assertControlFits(root, "studio.expand-drawer"));
      assertActionLabel(toggle, "Expand", "Expand Run");
      workspace.screenshot("run-moved-bottom-split", theme);
    }
  }

  private static void moveFocusedRun(WorkspaceView view, PaneRegion region) {
    String action = DockActions.moveId(region);
    assertEquals("run", view.dockHost().focusedPane());
    assertNull(view.unavailableReason(action));
    view.run(action);
  }

  private static Review reviewFixture() throws IOException {
    var texts = Path.of("app/src/test/resources/org/assemblyengine/studio/diff");
    var file =
        new Review.FileDiff(
            "plots/east.ae",
            FileChange.Kind.CHANGED,
            false,
            true,
            Files.readString(texts.resolve("east-before.ae")),
            Files.readString(texts.resolve("east-after.ae")));
    return new Review(
        1,
        Instant.EPOCH,
        List.of(file),
        Optional.empty(),
        "",
        Optional.empty(),
        Optional.empty(),
        List.of());
  }

  private static void verifyCompactHeights(Mounted workspace) throws Exception {
    for (int height : List.of(640, 580)) {
      SwingUtilities.invokeAndWait(() -> workspace.resize(height));
      SwingUtilities.invokeAndWait(() -> {
        workspace.settleLayout();
        var events = workspace.events();
        var viewport = (JViewport) events.getParent();
        var first = events.getCellBounds(0, 0);
        var visible = events.getVisibleRect();
        assertTrue(first.height > StudioTheme.px("row-height-compact"), "Fixture event wraps");
        assertTrue(
            visible.contains(first),
            () ->
                "First event "
                    + first
                    + " is clipped by "
                    + visible
                    + " at client height "
                    + height);
        assertEquals(viewport.getViewRect(), visible);
        assertNull(find(workspace.root(), JTextArea.class, "runCommand"));
        assertControlsFit(workspace.root());
      });
    }
  }

  private static void verifyCommandDetails(Mounted workspace, Theme theme, String mode)
      throws IOException {
    var root = workspace.root();
    var events = workspace.events();
    var toggle = find(root, JToggleButton.class, "runCommandDetails");
    assertNotNull(toggle);
    assertEquals("Command details", toggle.getAccessibleContext().getAccessibleName());
    assertTrue(toggle.isFocusable());
    assertFalse(toggle.isSelected());
    var workBounds = workspace.workBounds();
    var sizes = workspace.view().dockHost().sizes();
    workspace.screenshot("run-" + mode, theme);

    events.ensureIndexIsVisible(3);
    var scrolled = events.getVisibleRect();
    assertTrue(scrolled.y > 0);
    pressSpace(toggle);
    workspace.settleLayout();
    assertTrue(toggle.isSelected());
    assertNull(find(root, JList.class, "runEvents"));
    var command = find(root, JTextArea.class, "runCommand");
    assertNotNull(command);
    assertEquals(COMMAND, command.getText());
    assertFalse(command.isEditable());
    assertTrue(command.isFocusable());
    assertEquals(scrolled.height, command.getParent().getParent().getHeight());
    var history = find(root, JList.class, "runList");
    assertNotNull(history);
    assertTrue(history.getVisibleRect().contains(history.getCellBounds(0, 0)));
    assertControlsFit(root);
    assertEquals(workBounds, workspace.workBounds());
    workspace.screenshot("run-" + mode + "-command", theme);

    toggle.doClick(0);
    workspace.settleLayout();
    assertEquals(scrolled, events.getVisibleRect());
    assertEquals(workBounds, workspace.workBounds());
    assertEquals(sizes, workspace.view().dockHost().sizes());
    events.ensureIndexIsVisible(0);
  }

  private static void pressSpace(AbstractButton button) {
    for (var key : List.of("pressed SPACE", "released SPACE")) {
      var binding = button.getInputMap().get(KeyStroke.getKeyStroke(key));
      assertNotNull(binding);
      button.getActionMap().get(binding).actionPerformed(new ActionEvent(button, 0, key));
    }
  }

  private static void assertControlsFit(JRootPane root) {
    for (var name :
        List.of("runCancel", "runClear", "studio.expand-drawer", "studio.close-drawer")) {
      assertControlFits(root, name);
    }
  }

  private static JButton assertControlFits(JRootPane root, String name) {
    var control = find(root, JButton.class, name);
    assertNotNull(control, name);
    assertEquals(control.getPreferredSize(), control.getVisibleRect().getSize(), name);
    assertTrue(control.isFocusable(), name);
    return control;
  }

  private static LocalCommandRuns.Entry failedRender(WorkspaceView view) {
    var site = DEMO.resolve("sites/neotrains-east").toAbsolutePath();
    var invocation =
        RenderGeneration.invocation(
            site.resolve("ae"), site, "p-6078b9ce6df0ac89", "assets.zip", "iso", "change");
    var finding =
        new EngineFinding(
            "AE4005", "missing_assets", "The assets archive is missing.", null, null, null, null);
    var exited =
        new ProcessRunner.Lifecycle(
            ProcessRunner.Launch.LAUNCHED,
            ProcessRunner.DirectTermination.EXIT_OBSERVED,
            ProcessRunner.Descendants.NONE_OBSERVED,
            true);
    var report =
        new CommandReport(
            finding.message(), "", "", exited, new CommandReport.Render(List.of(finding)));
    return view.commandRuns()
        .submit(
            "renderAll",
            invocation,
            new LocalCommandPanel.Run() {
              @Override
              public CommandReport run(Invocation ignored) {
                return report;
              }

              @Override
              public void cancel() {}
            },
            5000);
  }

  private static void verifyResultAction(
      Mounted workspace, LocalCommandRuns.Entry entry, Theme theme) throws IOException {
    var view = workspace.view();
    RunTestHooks.selectLocal(view.runLog(), entry);
    RunTestHooks.flush(find(workspace.root(), RunPane.class, null));
    for (int height : List.of(640, 580)) {
      workspace.resize(height);
      workspace.settleLayout();
      assertControlsFit(workspace.root());
      var result = assertControlFits(workspace.root(), "runLocalResultAction");
      assertEquals("Show findings", result.getText());
      assertTrue(Buttons.acts(result));
    }
    workspace.screenshot("run-edit-review-result", theme);
    var resize = assertControlFits(workspace.root(), "studio.expand-drawer");
    pressSpace(resize);
    for (int height : List.of(580, 640)) {
      workspace.resize(height);
      workspace.settleLayout();
      assertControlsFit(workspace.root());
      assertControlFits(workspace.root(), "runLocalResultAction");
      assertActionLabel(resize, "Restore", "Restore Run to split view");
    }
    workspace.screenshot("run-edit-review-result-expanded", theme);
    pressSpace(resize);
    workspace.settleLayout();
    pressSpace(find(workspace.root(), JButton.class, "runLocalResultAction"));
    assertEquals("findings", view.dockHost().selectedDrawerPane());
    view.run("view.runs");
  }

  private static void verifyRunActions(Mounted workspace) {
    workspace.resize(580);
    var root = workspace.root();
    var log = workspace.view().runLog();
    var running = log.start("Fetch world snapshot", COMMAND, () -> {});
    RunTestHooks.flush(find(root, RunPane.class, null));
    workspace.settleLayout();
    var cancel = assertControlFits(root, "runCancel");
    var clear = assertControlFits(root, "runClear");
    assertActionLabel(cancel, "Stop", "Stop selected run");
    assertActionLabel(clear, "Clear", "Clear finished runs");
    pressSpace(cancel);
    assertTrue(running.cancelRequested());
    pressSpace(clear);
    assertEquals(List.of(running), log.runs());
  }

  private static void assertActionLabel(JButton button, String text, String name) {
    assertTrue(Buttons.acts(button));
    assertEquals(text, button.getText());
    assertEquals(name, button.getAccessibleContext().getAccessibleName());
    assertEquals(name, button.getToolTipText());
  }

  private static void verifyExpandedLayout(Mounted workspace) {
    var root = workspace.root();
    var drawerToggle = assertControlFits(root, "studio.expand-drawer");
    var toggle = find(root, JToggleButton.class, "runCommandDetails");
    toggle.doClick(0);
    pressSpace(drawerToggle);
    workspace.settleLayout();
    assertEquals("Restore", drawerToggle.getText());
    var command = find(root, JTextArea.class, "runCommand");
    assertNotNull(command);
    assertEquals(COMMAND, command.getText());
    assertNull(find(root, JToggleButton.class, "runCommandDetails"));
    var events = workspace.events();
    assertTrue(
        events.getVisibleRect().contains(events.getCellBounds(0, events.getModel().getSize() - 1)));

    pressSpace(drawerToggle);
    workspace.settleLayout();
    assertEquals("Expand", drawerToggle.getText());
    assertFalse(toggle.isSelected());
    assertNotNull(find(root, JList.class, "runEvents"));
    assertNull(find(root, JTextArea.class, "runCommand"));

    workspace.resize(900);
    workspace.settleLayout();
    assertNotNull(find(root, JTextArea.class, "runCommand"));
    assertNull(find(root, JToggleButton.class, "runCommandDetails"));
    assertTrue(events.getVisibleRect().contains(events.getCellBounds(0, 0)));
  }

  private static Mounted open(Theme theme) {
    StudioTheme.install(theme);
    var previous = WorkspaceView.hostFactory;
    StudioDesk.install();
    try {
      var view =
          new WorkspaceView(DemoSite.open(DEMO.resolve("sites/neotrains-east").toAbsolutePath()));
      var root = new JRootPane();
      root.setContentPane(view);
      return new Mounted(root, view);
    } finally {
      WorkspaceView.hostFactory = previous;
    }
  }

  private static final class DrawerFocus extends DefaultKeyboardFocusManager
      implements FocusReturn.Grants, AutoCloseable {
    private final KeyboardFocusManager previous = getCurrentKeyboardFocusManager();
    private Component focused;

    DrawerFocus() {
      setCurrentKeyboardFocusManager(this);
    }

    @Override
    public Component getFocusOwner() {
      return focused;
    }

    @Override
    public Component getPermanentFocusOwner() {
      return focused;
    }

    @Override
    public void grant(Component target) {
      assertTrue(target.isVisible() && target.isFocusable() && target.isEnabled());
      focused = target;
    }

    @Override
    public void close() {
      setCurrentKeyboardFocusManager(previous);
    }
  }

  private record Mounted(JRootPane root, WorkspaceView view) {
    void openReviewAndRun(Review review, List<String> recording) {
      view.reveal("platform_deck");
      view.run("scene.mode-plan");
      view.previewSlice().setLayerY(64);
      view.run("view.editor");
      view.run("view.review");
      assertEquals("review", view.dockHost().selectedTaskPane());
      // The demo replays a site without proposing edits. Put a recorded pair in Review's Files tab.
      var reviewer = ReviewTestHooks.pane(view.extensionPanes().find("review").component());
      reviewer.showAgentReview(review);
      reviewer.tabs().setSelectedIndex(1);
      reviewer.selectFile("plots/east.ae");
      assertNotNull(reviewer.diffView());
      view.runLog().clearFinished();
      view.runLog().record("Fetch world snapshot", COMMAND, recording);
      view.run("view.runs");
      RunTestHooks.flush(find(root, RunPane.class, null));
    }

    JList<?> events() {
      var events = find(root, JList.class, "runEvents");
      assertNotNull(events);
      return events;
    }

    Rectangle workBounds() {
      var work = view.dockHost().isOpen("editor") ? view.editorPanel() : view.previewSlice();
      assertTrue(work.getVisibleRect().width > 0 && work.getVisibleRect().height > 0);
      return SwingUtilities.convertRectangle(work, work.getVisibleRect(), root);
    }

    void screenshot(String name, Theme theme) throws IOException {
      var image = new BufferedImage(root.getWidth(), root.getHeight(), BufferedImage.TYPE_INT_RGB);
      var graphics = image.createGraphics();
      try {
        root.printAll(graphics);
      } finally {
        graphics.dispose();
      }
      var directory = Files.createDirectories(Path.of("app/build/screenshots/workspace"));
      assertTrue(
          ImageIO.write(
              image, "png", directory.resolve(name + "-" + theme.id() + ".png").toFile()));
    }

    void resize(int height) {
      root.setSize(960, height);
      layout(root);
    }

    void settleLayout() {
      // The desk fits again on its queued resize, then Swing remeasures the wrapped event rows.
      for (int pass = 0; pass < 3; pass++) layout(root);
    }

    void close() throws Exception {
      SwingUtilities.invokeAndWait(view::dispose);
      WorkspaceFrame.closeWrites(StudioPreferences.flushPendingWrites())
          .completion()
          .get(5, TimeUnit.SECONDS);
    }
  }

  private static void layout(Container container) {
    container.doLayout();
    for (var component : container.getComponents())
      if (component.isVisible() && component instanceof Container nested) layout(nested);
  }
}
