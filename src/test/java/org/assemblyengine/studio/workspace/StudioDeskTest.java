package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.theme.StudioTheme.px;
import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.onEdt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.Dimension;
import java.awt.GraphicsEnvironment;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.beans.PropertyChangeListener;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.JRootPane;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.RepaintManager;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.Availability;
import org.assemblyengine.studio.actions.SettingsDialog;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.artifacts.BlockCatalog;
import org.assemblyengine.studio.cli.CheckEvents;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.ServerInfo;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext.Change;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.MarkdownPane;
import org.assemblyengine.studio.ui.QuickPicker;
import org.assemblyengine.studio.ui.kit.SegmentedChoice;
import org.assemblyengine.studio.view3d.CutRegion;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.annotations.AnnotationsPanel;
import org.assemblyengine.studio.workspace.annotations.AnnotationsTestHooks;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.dock.DockActions;
import org.assemblyengine.studio.workspace.dock.LayoutStore;
import org.assemblyengine.studio.workspace.dock.PaneLayout;
import org.assemblyengine.studio.workspace.dock.PaneRegion;
import org.assemblyengine.studio.workspace.dock.PaneRegistry;
import org.assemblyengine.studio.workspace.dock.PaneSpec;
import org.assemblyengine.studio.workspace.dock.ToolWindow;
import org.assemblyengine.studio.workspace.drawing.DrawingTestHooks;
import org.assemblyengine.studio.workspace.engine.EngineTestHooks;
import org.assemblyengine.studio.workspace.extension.ExtensionTestHooks;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.assemblyengine.studio.workspace.run.RunPane;
import org.assemblyengine.studio.workspace.setup.SetupTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough;
import org.assemblyengine.studio.workspace.worldchange.WorldChangeTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class StudioDeskTest {
  private static final Path DEMO_SITE = Path.of("demo/sites/neotrains-east").toAbsolutePath();
  private static final Path EAST_PLOT = Path.of("plots/east.ae");
  private static final String PLATFORM = "platform_deck";
  private static final int PLATFORM_LAYER = 64;

  private record WorkWidths(int source, int preview) {
    // Source and preview share the work region, so a hairline parts them.
    int centerWidth() {
      return source + px("pane-line") + preview;
    }
  }

  private record ReferenceFit(
      int width,
      int height,
      int site,
      int inspector,
      int drawer,
      WorkWidths labeled,
      WorkWidths icons) {
    WorkWidths referenceWork(boolean withLabels) {
      return withLabels ? labeled : icons;
    }
  }

  // These allocations hold for reference rails 71 px wide with labels and 41 px with icons. The
  // window is resized by however much the real rail differs, so the work region keeps these widths.
  // The regions keep one pane-gap between each other and one from the window's right edge; source
  // and preview are parted by a pane-line.
  private static final List<ReferenceFit> REFERENCE_FITS =
      List.of(
          new ReferenceFit(960, 640, 0, 0, 157, new WorkWidths(496, 386), new WorkWidths(496, 416)),
          new ReferenceFit(
              1024, 680, 0, 0, 167, new WorkWidths(496, 450), new WorkWidths(496, 480)),
          new ReferenceFit(
              1280, 800, 264, 0, 196, new WorkWidths(496, 436), new WorkWidths(496, 466)),
          new ReferenceFit(
              1440, 900, 264, 0, 221, new WorkWidths(496, 596), new WorkWidths(496, 626)),
          new ReferenceFit(
              1920, 983, 264, 340, 241, new WorkWidths(512, 714), new WorkWidths(512, 744)));

  @AfterEach
  void finishWorkspaceWrites() throws Exception {
    // Disposal queues site state and layout saves on separate writers. Both still own the
    // temporary site until the same close barrier used by the application completes.
    WorkspaceFrame.closeWrites(StudioPreferences.flushPendingWrites())
        .completion()
        .get(5, TimeUnit.SECONDS);
  }

  private static WorkspaceView open(Theme theme) {
    StudioTheme.install(theme);
    var previous = WorkspaceView.hostFactory;
    StudioDesk.install();
    try {
      return new WorkspaceView(DemoSite.open(DEMO_SITE));
    } finally {
      WorkspaceView.hostFactory = previous;
    }
  }

  private static void layout(Container parent) {
    parent.doLayout();
    for (var child : parent.getComponents())
      if (child.isVisible() && child instanceof Container nested) layout(nested);
  }

  static <T extends Component> T find(Container root, Class<T> type, String name) {
    if (type.isInstance(root) && (name == null || name.equals(root.getName())))
      return type.cast(root);
    for (var child : root.getComponents())
      if (child.isVisible() && child instanceof Container nested) {
        var found = find(nested, type, name);
        if (found != null) return found;
      }
    return null;
  }

  private static void paint(JComponent view, String name, int width, int height) {
    layoutAt(view, width, height);
    writeScreenshot(view, name);
  }

  private static void layoutAt(JComponent view, int width, int height) {
    if (SwingUtilities.getWindowAncestor(view) instanceof JFrame frame
        && frame.getContentPane() == view) {
      // Evidence sizes describe the workspace content. Keep the native window in step with it.
      var insets = frame.getInsets();
      frame.setSize(width + insets.left + insets.right, height + insets.top + insets.bottom);
      frame.validate();
      assertEquals(new Dimension(width, height), view.getSize());
    } else {
      view.setSize(width, height);
    }
    for (int pass = 0; pass < 3; pass++) layout(view);
  }

  private static void writeScreenshot(JComponent view, String name) {
    int width = view.getWidth(), height = view.getHeight();
    var shot = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    var graphics = shot.createGraphics();
    try {
      graphics.setColor(StudioTheme.color("surface-panel"));
      graphics.fillRect(0, 0, width, height);
      view.printAll(graphics);
    } finally {
      graphics.dispose();
    }
    try {
      var out = Files.createDirectories(Path.of("app/build/screenshots/workspace"));
      assertTrue(ImageIO.write(shot, "png", out.resolve("next-" + name + ".png").toFile()));
    } catch (IOException failure) {
      throw new AssertionError(failure);
    }
  }

  @Test
  void theToolStripAppearsWithAnExtensionsToolsAndNamesThem() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = open(Theme.DARK);
      try {
        layoutAt(view, 1440, 900);
        var strip = view.workspaceToolbar().previewTools();
        assertFalse(strip.isVisible(), "Select alone is no choice");
        WorkspaceParts.extensionTools(
            view, "Sample", List.of(new WorkspaceParts.Tool("Terrace", "terrace", null)));
        layoutAt(view, 1440, 900);
        assertTrue(strip.isVisible());
        var terrace =
            find(strip, AbstractButton.class, "extension-action-extension.sample.action.terrace");
        assertEquals("Terrace", terrace.getText());
        assertInFrame(view, terrace);
        view.workspaceToolbar().extensionGroups(List.of());
        assertFalse(strip.isVisible());
      } finally {
        view.dispose();
      }
    });
  }

  @Test
  void thePreviewHeaderExpandsAndRestoresTheView() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = open(Theme.DARK);
      try {
        layoutAt(view, 1440, 900);
        int beside = view.view3dPane().getWidth();
        var expand = find(view, JButton.class, "studio.preview");
        assertEquals("Expand preview", expand.getAccessibleContext().getAccessibleName());
        view.run("studio.preview");
        layoutAt(view, 1440, 900);
        assertTrue(view.view3dPane().getWidth() > beside);
        assertNotNull(find(view, JButton.class, "studio.restore-work"));
        view.run("studio.preview");
        layoutAt(view, 1440, 900);
        assertEquals(beside, view.view3dPane().getWidth());
        assertNull(find(view, JButton.class, "studio.restore-work"));
      } finally {
        view.dispose();
      }
    });
  }

  @Test
  void operationStatusSeparatesTheWriteFromTheOutstandingRead() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var owner = open(Theme.DARK);
      try {
        var desk = (StudioDesk) owner.dockHost();
        var site = Path.of("/sites/rail-yard");
        var engine = Path.of("/bin/ae");
        var reads =
            List.of(
                new Invocation(engine, site, List.of("--json", "fetch", "snapshot")),
                new Invocation(engine, site, List.of("--json", "fetch", "registry")));
        var op =
            WorldChangeTestHooks.operation(
                true, "sandbox", reads, List.of("r-000000000001"), engine, site);
        var log = new ArrayList<String>();
        var runner =
            new WorldChangeTestHooks.ScriptedRunner() {
              public void read(
                  List<Invocation> commands, String staged, BiConsumer<String, Boolean> done) {
                if (staged == null) log.add("snapshot");
                log.add("registry");
                done.accept("ab".repeat(32), staged != null);
              }

              public void check(Invocation command, Consumer<CheckEvents.Result> done) {
                log.add("check");
                done.accept(new CheckEvents.Landed("p-1", null, null));
              }
            };
        var follow = WorldChangeTestHooks.followThrough(runner, desk::operationChanged);
        follow.completed(op, true);
        var strip = find(owner, OperationStrip.class, "operationProgress");
        assertNotNull(strip);
        var summary = find(strip, JTextArea.class, "operationSummary");
        assertTrue(summary.getText().contains("Verification is pending"));
        assertNotNull(find(strip, JButton.class, "operation.verify"));
        paint(strip, "operation-pending", 960, strip.getPreferredSize().height);
        // Without a saved server identity a new session must ask for a fresh review.
        var reopened = WorldChangeTestHooks.followThrough(runner, ignored -> {});
        reopened.restore(follow.state());
        reopened.resume();
        assertEquals(OperationFollowThrough.Phase.INCOMPLETE, reopened.state().phase());
        assertEquals(List.of("snapshot", "registry"), log);
        follow.resume();
        assertEquals(List.of("snapshot", "registry", "registry", "check"), log);
        assertEquals(OperationFollowThrough.Phase.MATCH, follow.state().phase());
        assertNull(find(strip, JButton.class, "operation.verify"));
        paint(strip, "operation-checked", 960, strip.getPreferredSize().height);
      } finally {
        owner.dispose();
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void fitAndRestore(Theme theme) throws Exception {
    var create = new FutureTask<>(() -> open(theme));
    SwingUtilities.invokeAndWait(create);
    var owner = create.get();
    try {
      awaitDemoSelection(owner);
      captureReferenceSizes(owner, theme);
      SwingUtilities.invokeAndWait(() -> verifyLayoutRestore(owner));
    } finally {
      SwingUtilities.invokeAndWait(owner::dispose);
    }
  }

  private static void captureReferenceSizes(WorkspaceView owner, Theme theme) throws Exception {
    var root =
        onEdt(() -> {
          var pane = new JRootPane();
          pane.setContentPane(owner);
          return pane;
        });
    captureRailFits(root, owner, theme, false);
    SwingUtilities.invokeAndWait(() -> owner.run("view.workspace-labels"));
    captureRailFits(root, owner, theme, true);
  }

  private static void captureRailFits(
      JRootPane root, WorkspaceView owner, Theme theme, boolean labeled) throws Exception {
    for (var fit : REFERENCE_FITS) {
      SwingUtilities.invokeAndWait(() -> layoutAt(root, fit.width(), fit.height()));
      // Let the queued resize place the Inspector before measuring pane bounds.
      int railDelta =
          onEdt(() -> {
            layout(root);
            return captureActualFit(root, owner, theme, fit, labeled);
          });
      // Give the desk the reference center width even when its labels have different advances.
      SwingUtilities.invokeAndWait(() -> layoutAt(root, fit.width() + railDelta, fit.height()));
      SwingUtilities.invokeAndWait(() -> {
        layout(root);
        assertReferenceDocks(owner, fit);
        assertWorkWidths(owner, fit, fit.referenceWork(labeled));
      });
    }
  }

  private static int captureActualFit(
      JRootPane root, WorkspaceView owner, Theme theme, ReferenceFit fit, boolean labeled) {
    assertEquals(new Dimension(fit.width(), fit.height()), owner.getSize());
    int railDelta = assertRailWidth(owner, labeled) - (labeled ? 71 : 41);
    assertReferenceDocks(owner, fit);
    int workWidth = fit.referenceWork(labeled).centerWidth() - railDelta;
    // The reference split checks the allocation itself. Here the policy must receive the actual
    // remaining width at the original window size and place both panes at the resulting split.
    int source = PaneLayout.deskEditorWidth(workWidth, fit.width(), Double.NaN, false);
    var expected = new WorkWidths(source, workWidth - px("pane-line") - source);
    assertWorkWidths(owner, fit, expected);
    assertDemoSourceVisible(owner);
    assertDemoPreviewVisible(owner);
    String suffix = theme == Theme.DARK ? "" : "-" + theme.id();
    writeScreenshot(owner, (labeled ? "fit-labeled-" : "fit-") + fit.width() + suffix);
    assertDrawerFit(root, owner, fit, expected);
    return railDelta;
  }

  static int assertRailWidth(WorkspaceView owner, boolean labeled) {
    assertEquals(labeled, owner.dockHost().sidebarSelected("view.workspace-labels"));
    var siteButton = find(owner, JButton.class, "view.site");
    assertNotNull(siteButton);
    assertEquals(labeled, !siteButton.getText().isEmpty(), "Site rail label");
    var rail = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, siteButton);
    assertNotNull(rail);
    var viewport = rail.getViewport();
    int contentWidth = viewport.getView().getPreferredSize().width;
    assertEquals(contentWidth, viewport.getWidth(), "Rail viewport fits its controls");
    if (!labeled) assertEquals(px("stripe-width"), contentWidth, "Icon rail content");
    var scrollbar = rail.getVerticalScrollBar();
    int width = contentWidth + (scrollbar.isVisible() ? scrollbar.getWidth() : 0);
    width += rail.getInsets().left + rail.getInsets().right;
    assertEquals(width, rail.getWidth(), "Rail width");
    return width;
  }

  private static void assertReferenceDocks(WorkspaceView owner, ReferenceFit fit) {
    assertEquals(fit.site() > 0 ? "site" : null, owner.dockHost().selectedTaskPane());
    assertPaneWidth(owner, "site", fit.site());
    assertPaneWidth(owner, "inspector", fit.inspector());
  }

  static void assertPaneWidth(WorkspaceView owner, String id, int width) {
    assertEquals(width > 0, owner.dockHost().isOpen(id), id);
    if (width > 0) assertEquals(width, owner.extensionPanes().find(id).component().getWidth(), id);
  }

  private static void assertWorkWidths(WorkspaceView owner, ReferenceFit fit, WorkWidths expected) {
    assertTrue(owner.dockHost().isOpen("editor"));
    assertTrue(owner.dockHost().isOpen("view3d"));
    var actual = new WorkWidths(owner.editorPanel().getWidth(), owner.view3dPane().getWidth());
    String atWidth = " at " + owner.getWidth();
    assertEquals(expected.centerWidth(), workWidth(owner.editorPanel()), "Work area" + atWidth);
    assertEquals(expected, actual, "Source and preview" + atWidth);
    assertTrue(actual.source() >= px("dock-editor-min-width"), "Source minimum" + atWidth);
    int previewMinimum =
        px(fit.site() > 0 ? "dock-preview-min-width" : "layout-preview-compact-min-width");
    assertTrue(actual.preview() >= previewMinimum, "Preview minimum" + atWidth);
  }

  static int workWidth(Component surface) {
    var split = (JSplitPane) SwingUtilities.getAncestorOfClass(JSplitPane.class, surface);
    assertNotNull(split);
    assertEquals(JSplitPane.HORIZONTAL_SPLIT, split.getOrientation());
    return split.getWidth();
  }

  private static void assertDrawerFit(
      JRootPane root, WorkspaceView owner, ReferenceFit fit, WorkWidths expected) {
    owner.run("view.runs");
    layout(root);
    var run = find(root, RunPane.class, null);
    assertNotNull(run);
    assertEquals(fit.drawer(), run.getParent().getHeight(), "Drawer at " + fit.height());
    assertFalse(owner.dockHost().bottomExpanded());
    assertWorkWidths(owner, fit, expected);
    assertTrue(run.getParent().getHeight() >= px("drawer-min-height"), "Drawer minimum");
    assertTrue(
        owner.editorPanel().getHeight() >= px("layout-preview-min-height"),
        "Split drawer leaves the work area its floor");
    owner.run("studio.close-drawer");
    layout(root);
    assertNull(owner.dockHost().selectedDrawerPane());
  }

  private static void verifyLayoutRestore(WorkspaceView owner) {
    var desk = (StudioDesk) owner.dockHost();
    // The reference checks leave Run in the list of recently closed panes.
    desk.resetLayout();
    var preview = owner.view3dPane();
    desk.showPane("explore");
    desk.showPane("findings");
    desk.sizes(new PaneLayout.Sizes(338, 357, .43, .35));
    layout(owner);
    var original = desk.sizes();
    var data = desk.captureLayout();
    desk.maximizePane("findings");
    layout(owner);
    assertFalse(desk.isOpen("editor"));
    assertNull(desk.selectedTaskPane());
    desk.restorePane("findings");
    desk.closePane("findings");
    assertEquals(List.of("findings"), desk.closedPanes());
    desk.movePane("explore", PaneRegion.RIGHT);
    assertTrue(desk.isOpen("explore"));
    desk.resetLayout();
    try {
      desk.applyLayout(data);
    } catch (IOException problem) {
      throw new AssertionError(problem);
    }
    assertEquals("explore", desk.selectedTaskPane());
    assertEquals("findings", desk.selectedDrawerPane());
    assertEquals(original, desk.sizes());
    owner.run("studio.inspect");
    layout(owner);
    assertFalse(desk.isOpen("editor"));
    assertTrue(desk.isOpen("view3d"));
    owner.run("studio.restore-work");
    assertEquals("explore", desk.selectedTaskPane());
    assertEquals("findings", desk.selectedDrawerPane());
    preview.cutAbove(70);
    var withView = DeskLayouts.encode(desk.snapshot(true));
    preview.cutAbove(null);
    try {
      desk.applyLayout(withView);
    } catch (IOException e) {
      throw new AssertionError(e);
    }
    assertEquals(CutRegion.above(70), preview.cutRegion());
    assertSame(preview, owner.view3dPane());
    assertThrows(
        IOException.class,
        () ->
            desk.applyLayout(
                new LayoutStore.Layout("<app-layout/>".getBytes(StandardCharsets.UTF_8))));
    assertEquals(original, desk.sizes());
  }

  @Test
  void compactWorkspaceKeepsItsChosenSurfaceThroughResizeAndDrawerRestore() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var owner = open(Theme.DARK);
      try {
        var desk = owner.dockHost();
        owner.setSize(640, 680);
        layout(owner);
        owner.run("view.editor");
        assertTrue(desk.isOpen("editor"));
        assertFalse(desk.isOpen("view3d"));
        owner.run(DockActions.focusId("view3d"));
        assertTrue(desk.isOpen("view3d"));
        assertFalse(desk.isOpen("editor"));

        owner.setSize(1440, 900);
        layout(owner);
        assertTrue(desk.isOpen("editor"));
        assertTrue(desk.isOpen("view3d"));
        owner.setSize(640, 680);
        layout(owner);
        assertFalse(desk.isOpen("editor"));
        assertTrue(desk.isOpen("view3d"));

        owner.run("view.runs");
        owner.run("studio.expand-drawer");
        assertTrue(desk.isOpen("run"));
        assertFalse(desk.isOpen("view3d"));
        owner.run("studio.restore-work");
        assertTrue(desk.isOpen("run"));
        assertTrue(desk.isOpen("view3d"));
        assertFalse(desk.isOpen("editor"));
      } finally {
        owner.dispose();
      }
    });
  }

  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void workspaceDialogsOpenFromRegisteredCommands(@TempDir Path settings) throws Exception {
    var preferences = new StudioPreferences(settings.resolve("preferences.properties"));
    var window =
        showWorkspaceWindow(
            "Workspace dialogs",
            Theme.LIGHT,
            new Dimension(1280, 800),
            () ->
                WorkspaceView.of(
                        DemoSite.open(Path.of("demo/sites/neotrains-east").toAbsolutePath()))
                    .onQuit(() -> {})
                    .preferences(preferences)
                    .build());
    try {
      await("workspace loaded", () -> !window.view().loading());
      verifyNamedLayoutDialogs(window, settings);
      verifyOperationResultsDialog(window, settings);
    } finally {
      SwingUtilities.invokeAndWait(window::dispose);
    }
  }

  private record WorkspaceWindow(JFrame frame, WorkspaceView view) {
    void dispose() {
      closeWorkspace(view, frame);
    }
  }

  private static WorkspaceWindow showWorkspaceWindow(
      String title, Theme theme, Dimension size, Supplier<WorkspaceView> createView)
      throws Exception {
    return CellEditorWorkspaceTest.onEdt(() -> {
      StudioTheme.install(theme);
      var previous = WorkspaceView.hostFactory;
      StudioDesk.install();
      WorkspaceView view;
      try {
        view = createView.get();
      } finally {
        WorkspaceView.hostFactory = previous;
      }
      JFrame frame = null;
      try {
        frame = new JFrame(title);
        frame.setContentPane(view);
        frame.setSize(size);
        frame.setVisible(true);
        return new WorkspaceWindow(frame, view);
      } catch (RuntimeException | Error opening) {
        // Showing a window can fail after its peer has been created, before the caller owns it.
        try {
          closeWorkspace(view, frame);
        } catch (RuntimeException | Error closing) {
          if (closing != opening) opening.addSuppressed(closing);
        }
        throw opening;
      }
    });
  }

  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void failedWorkspaceShowDisposesItsNativeWindow() throws Exception {
    var shown = new AtomicReference<Window>();
    var failure = new IllegalStateException("Workspace show failed");
    try {
      var reported =
          assertThrows(
              ExecutionException.class,
              () -> {
                var opened =
                    showWorkspaceWindow(
                        "Workspace show test",
                        Theme.DARK,
                        new Dimension(960, 640),
                        () -> workspaceThatFailsOnShow(shown, failure));
                SwingUtilities.invokeAndWait(opened::dispose);
              });
      assertSame(failure, reported.getCause());
      SwingUtilities.invokeAndWait(() -> {
        var frame = assertInstanceOf(JFrame.class, shown.get());
        assertFalse(frame.isDisplayable(), "Failed setup left its window peer allocated");
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        // Release the workspace and peer even when this regression fails.
        if (shown.get() instanceof JFrame frame && frame.isDisplayable())
          closeWorkspace((WorkspaceView) frame.getContentPane(), frame);
      });
    }
  }

  @Test
  void theProfilePanelComesBackToItsPlaceWithItsSource() throws Exception {
    var failure = new AtomicReference<Throwable>();
    SwingUtilities.invokeAndWait(() -> {
      var owner = open(Theme.DARK);
      try {
        verifyProfilePlaces(owner);
      } catch (IOException e) {
        failure.set(e);
      } finally {
        owner.dispose();
      }
    });
    assertNull(failure.get());
  }

  @Test
  void anAbsentProfilePanelGivesUpItsPlaceWhenTheDeskMovesOn() throws Exception {
    var failure = new AtomicReference<Throwable>();
    SwingUtilities.invokeAndWait(() -> {
      var owner = open(Theme.DARK);
      try {
        verifyProfileForgetting(owner);
      } catch (IOException e) {
        failure.set(e);
      } finally {
        owner.dispose();
      }
    });
    assertNull(failure.get());
  }

  private static void verifyProfilePlaces(WorkspaceView owner) throws IOException {
    var view = owner.view3dPane();
    var desk = owner.dockHost();
    // The recorded site has a profile of its own, which would keep the panel here throughout.
    view.useProfile(null);
    assertNull(desk.selectedDrawerPane());
    var source = new org.assemblyengine.studio.view3d.TestProfile();
    var registration = view.extensionProfile("section", source);
    desk.showPane("profile");
    assertEquals("profile", desk.selectedDrawerPane());
    var saved = desk.captureLayout();

    // A module that reloads takes its source away and brings it back.
    registration.close();
    assertNull(desk.selectedDrawerPane());
    registration = view.extensionProfile("section", source);
    assertEquals("profile", desk.selectedDrawerPane());

    // A module that loads after the arrangement is restored, as every module does on reopening.
    registration.close();
    desk.resetLayout();
    desk.applyLayout(saved);
    var kept = desk.captureLayout();
    desk.resetLayout();
    desk.applyLayout(kept);
    registration = view.extensionProfile("section", source);
    assertEquals(
        "profile", desk.selectedDrawerPane(), "an arrangement saved while it was away keeps it");

    // What the builder opened in the meantime stays in front.
    registration.close();
    desk.resetLayout();
    desk.applyLayout(saved);
    desk.showPane("run");
    registration = view.extensionProfile("section", source);
    assertEquals("run", desk.selectedDrawerPane());

    // And a panel that was closed stays closed.
    desk.closePane("run");
    var closed = desk.captureLayout();
    registration.close();
    desk.applyLayout(closed);
    registration = view.extensionProfile("section", source);
    assertNull(desk.selectedDrawerPane());

    // Moved beside the work, it comes back there.
    desk.movePane("profile", PaneRegion.RIGHT);
    var moved = desk.captureLayout();
    registration.close();
    desk.resetLayout();
    desk.applyLayout(moved);
    view.extensionProfile("section", source);
    var places = DeskLayouts.decode(desk.captureLayout());
    assertEquals("profile", places.get("pinned"));
    assertEquals(PaneRegion.RIGHT.name(), ((Map<?, ?>) places.get("locations")).get("profile"));
  }

  private static void verifyProfileForgetting(WorkspaceView owner) throws IOException {
    var view = owner.view3dPane();
    var desk = owner.dockHost();
    view.useProfile(null);
    var source = new org.assemblyengine.studio.view3d.TestProfile();
    var registration = view.extensionProfile("section", source);

    // In place of the task panes, it comes back there.
    desk.movePane("profile", PaneRegion.LEFT);
    registration.close();
    assertNotEquals("profile", desk.selectedTaskPane());
    registration = view.extensionProfile("section", source);
    assertEquals("profile", desk.selectedTaskPane());

    // Closing another pane of its region gives up its claim to the front.
    desk.movePane("profile", PaneRegion.BOTTOM);
    registration.close();
    desk.closePane("findings");
    registration = view.extensionProfile("section", source);
    assertNull(desk.selectedDrawerPane());

    // Reset layout forgets where an absent panel was.
    desk.movePane("profile", PaneRegion.RIGHT);
    registration.close();
    desk.resetLayout();
    view.extensionProfile("section", source);
    var places = DeskLayouts.decode(desk.captureLayout());
    assertNotEquals("profile", places.get("pinned"));
    assertNull(((Map<?, ?>) places.get("locations")).get("profile"));
  }

  private static WorkspaceView workspaceThatFailsOnShow(
      AtomicReference<Window> shown, RuntimeException failure) {
    var view = new WorkspaceView(DemoSite.open(DEMO_SITE));
    view.addHierarchyListener(event -> {
      if (!view.isShowing()) return;
      var window = SwingUtilities.getWindowAncestor(view);
      if (shown.compareAndSet(null, window)) {
        assertTrue(window.isDisplayable());
        throw failure;
      }
    });
    return view;
  }

  private static void verifyNamedLayoutDialogs(WorkspaceWindow window, Path settings)
      throws Exception {
    var frame = window.frame();
    var owner = window.view();
    SwingUtilities.invokeLater(() -> owner.run("studio.save-arrangement"));
    var save = sheet(frame, "Save named layout");
    SwingUtilities.invokeAndWait(() -> {
      find(save, JComboBox.class, null).getEditor().setItem("Detail");
      paint(save, "save-layout-light", save.getWidth(), save.getHeight());
      save.primaryButton().doClick(0);
    });
    await(
        "layout written",
        () -> {
          try (var files = Files.walk(settings)) {
            return files.anyMatch(file ->
                file.getFileName().toString().contains(".desk-named-")
                    && file.toString().endsWith(".xml"));
          } catch (IOException e) {
            throw new UncheckedIOException(e);
          }
        });
    SwingUtilities.invokeLater(() -> owner.run("studio.save-arrangement"));
    var again = sheet(frame, "Save named layout");
    SwingUtilities.invokeAndWait(() -> {
      find(again, JComboBox.class, null).getEditor().setItem("Detail");
      again.primaryButton().doClick(0);
    });
    var replace = sheet(frame, "Replace saved layout");
    SwingUtilities.invokeAndWait(() -> {
      assertSame(replace.closeButton(), replace.defaultButton());
      replace.closeButton().doClick(0);
    });
    SwingUtilities.invokeLater(() -> owner.run("studio.open-arrangement"));
    var open = sheet(frame, "Open named layout");
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("Detail", find(open, JComboBox.class, null).getSelectedItem());
      open.closeButton().doClick(0);
    });
  }

  private static void verifyOperationResultsDialog(WorkspaceWindow window, Path site)
      throws Exception {
    var owner = window.view();
    SwingUtilities.invokeAndWait(() -> {
      var op =
          WorldChangeTestHooks.operation(
              true, "example", List.of(), List.of("r-000000000001"), Path.of("/bin/ae"), site);
      ((DeskHooks) owner.dockHost())
          .operationChanged(
              WorldChangeTestHooks.state(
                  op,
                  OperationFollowThrough.Phase.MATCH,
                  "ab".repeat(32),
                  List.of(),
                  "Checked the receipt."));
    });
    SwingUtilities.invokeLater(() -> owner.run("studio.results"));
    var results = sheet(window.frame(), "World operation results");
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(
          "r-000000000001", find(results, JComboBox.class, null).getSelectedItem().toString());
      paint(results, "results-light", results.getWidth(), results.getHeight());
      results.closeButton().doClick(0);
    });
  }

  private static DialogScaffold sheet(JFrame frame, String title) throws Exception {
    var result = new AtomicReference<DialogScaffold>();
    await(
        title,
        () -> {
          for (var child : frame.getOwnedWindows()) {
            if (child instanceof JDialog dialog
                && dialog.isShowing()
                && title.equals(dialog.getTitle())) {
              result.set(DialogScaffold.contentOf(dialog));
              return true;
            }
          }
          return false;
        });
    return result.get();
  }

  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void floatingPaneReturnsToItsOwner() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var owner = open(Theme.LIGHT);
      var frame = new JFrame("Layout test");
      try {
        frame.setContentPane(owner);
        frame.setSize(1440, 900);
        frame.setVisible(true);
        var desk = (StudioDesk) owner.dockHost();
        frame.setSize(960, 640);
        frame.validate();
        frame.setSize(1440, 900);
        frame.validate();
        assertEquals(PaneLayout.Sizes.defaults(), desk.sizes());
        desk.floatPane("site");
        assertTrue(desk.isFloating("site"));
        assertNull(desk.selectedTaskPane());
        desk.dockPane("site");
        assertFalse(desk.isFloating("site"));
        assertEquals("site", desk.selectedTaskPane());
        desk.floatPane("view3d");
        assertTrue(desk.isFloating("view3d"));
        desk.resetLayout();
        assertFalse(desk.isFloating("view3d"));
        assertTrue(SwingUtilities.isDescendingFrom(owner.view3dPane(), desk));
      } finally {
        closeWorkspace(owner, frame);
      }
    });
  }

  @Test
  void aPaneThatRenamesItselfRenamesItsHeader() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var registry = new AtomicReference<PaneRegistry>();
      var previous = WorkspaceView.hostFactory;
      StudioDesk.install();
      var desks = WorkspaceView.hostFactory;
      WorkspaceView.hostFactory =
          (panes, view) -> {
            registry.set(panes);
            return desks.apply(panes, view);
          };
      WorkspaceView owner = null;
      try {
        StudioTheme.install(Theme.DARK);
        owner = new WorkspaceView(DemoSite.open(DEMO_SITE));
        // A kit's pane, which adds how many elements use the kit once the engine has said.
        var kit = new ToolWindow("kit:yard", "Kit", "inspect");
        kit.putClientProperty(PaneSpec.TITLE_PROPERTY, "Kit yard.aekit");
        registry
            .get()
            .register(
                new PaneSpec(
                    "kit:yard", "Kit", "inspect", PaneRegion.BOTTOM, 2_000, true, true, null, kit));
        owner.dockHost().showPane("kit:yard");
        layoutAt(owner, 1440, 900);
        assertNotNull(label(owner, "Kit yard.aekit"));

        kit.putClientProperty(PaneSpec.TITLE_PROPERTY, "Kit yard.aekit · 1 element");
        owner.dockHost().paneTitleChanged("kit:yard");

        assertNotNull(label(owner, "Kit yard.aekit · 1 element"), "the header gives the count");
        assertNull(label(owner, "Kit yard.aekit"));
      } finally {
        WorkspaceView.hostFactory = previous;
        if (owner != null) owner.dispose();
      }
    });
  }

  private static JLabel label(Container root, String text) {
    for (var child : root.getComponents()) {
      if (!child.isVisible()) continue;
      if (child instanceof JLabel label && text.equals(label.getText())) return label;
      if (child instanceof Container nested && label(nested, text) != null)
        return label(nested, text);
    }
    return null;
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void workspaceStartup(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var view = open(theme);
      try {
        // The startup state ends when the first load result runs on the event thread.
        layoutAt(view, 1440, 900);
        assertNotNull(find(view, StudioDesk.class, null));
        assertNull(view.editorPanel().currentFile());
        assertInFrame(view, find(view.editorPanel(), JButton.class, "editorOpenDesign"));
        assertNull(view.view3dPane().previewProgressUnavailable("scene.cancel-loading"));
        assertInFrame(view, find(view.view3dPane(), JComponent.class, "previewLoadingText"));
        writeScreenshot(view, "startup-" + theme.id());
      } finally {
        view.dispose();
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void workspace(Theme theme) throws Exception {
    var view = CellEditorWorkspaceTest.onEdt(() -> open(theme));
    try {
      if (!GraphicsEnvironment.isHeadless())
        SwingUtilities.invokeAndWait(() -> showDemoWorkspace(view));
      awaitDemoSelection(view);
      SwingUtilities.invokeAndWait(() -> {
        var desk = find(view, StudioDesk.class, null);
        assertNotNull(desk);
        assertNull(desk.selectedDrawerPane());
        verifySidebarLabels(view, theme);
      });
      SwingUtilities.invokeAndWait(() -> exerciseExplore(view));
      showDemoTop(view);
      SwingUtilities.invokeAndWait(() -> captureDemoExplore(view, theme));
      SwingUtilities.invokeAndWait(() -> openCompactRunDrawer(view));
      SwingUtilities.invokeAndWait(() -> verifyCompactWorkspace(view, theme));
    } finally {
      SwingUtilities.invokeAndWait(
          () -> closeWorkspace(view, SwingUtilities.getWindowAncestor(view)));
    }
  }

  private static void showDemoWorkspace(WorkspaceView view) {
    // Command availability in a desktop workspace depends on a showing preview.
    var frame = new JFrame("Workspace evidence");
    frame.setContentPane(view);
    frame.setAutoRequestFocus(false);
    frame.setFocusableWindowState(false);
    frame.setSize(1440, 900);
    frame.setVisible(true);
    layoutAt(view, 1440, 900);
    assertTrue(view.isShowing());
  }

  static void closeWorkspace(WorkspaceView view, Window window) {
    try {
      // Detach the workspace from its producers before releasing the frame and its owned windows.
      if (view != null) view.dispose();
    } finally {
      if (window != null) window.dispose();
    }
  }

  private static void awaitDemoSelection(WorkspaceView view) throws Exception {
    awaitDemoSource(view);
    SwingUtilities.invokeAndWait(() -> view.reveal(PLATFORM));
    showDemoTop(view);
    SwingUtilities.invokeAndWait(() -> view.run("view.editor"));
  }

  private static void showDemoTop(WorkspaceView view) throws Exception {
    var slice = view.view3dPane().sliceView();
    var terrain = new CountDownLatch(1);
    // Cells and terrain arrive independently. Changing the cut clears the previous terrain.
    PropertyChangeListener projection =
        event -> {
          if (slice.layerY() == PLATFORM_LAYER
              && event.getNewValue() instanceof List<?> patches
              && !patches.isEmpty()) terrain.countDown();
        };
    try {
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(ViewMode.SCENE, view.view3dPane().mode(), "Start a fresh Top projection");
        slice.addPropertyChangeListener("worldPatches", projection);
        view.run("scene.mode-plan");
        slice.setLayerY(PLATFORM_LAYER);
      });
      await("recorded platform cells in Top", () -> showsPlatformCells(slice));
      assertTrue(terrain.await(10, TimeUnit.SECONDS), "Top did not receive the recorded terrain");
    } finally {
      SwingUtilities.invokeAndWait(
          () -> slice.removePropertyChangeListener("worldPatches", projection));
    }
  }

  private static void awaitDemoSource(WorkspaceView view) throws Exception {
    var source = Files.readString(DEMO_SITE.resolve(EAST_PLOT));
    var loaded = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      var editor = view.editorPanel();
      Runnable check =
          () -> {
            if (!view.loading()
                && EAST_PLOT.equals(editor.currentFile())
                && source.equals(editor.currentText())) loaded.countDown();
          };
      view.onStateChanged(check);
      check.run();
    });
    try {
      assertTrue(loaded.await(10, TimeUnit.SECONDS), "The workspace did not open the east plot");
    } finally {
      SwingUtilities.invokeAndWait(() -> view.onStateChanged(() -> {}));
    }
  }

  private static boolean showsPlatformCells(SchematicView slice) {
    return slice.layerY() == PLATFORM_LAYER
        && slice.visible().stream().anyMatch(StudioDeskTest::platformWrite);
  }

  private static boolean platformWrite(SchematicView.Mark mark) {
    return PLATFORM.equals(mark.element()) && mark.role() == SchematicView.Role.WRITE;
  }

  private static void assertDemoSourceVisible(WorkspaceView view) {
    var editor = view.editorPanel();
    assertEquals(EAST_PLOT, editor.currentFile());
    assertEquals(PLATFORM, view.selectedElementForTest());
    var source = find(editor, JTextArea.class, null);
    assertInFrame(view, source);
    assertEquals(editor.currentText(), source.getText());
  }

  private static void assertDemoPreviewVisible(WorkspaceView view) {
    var preview = view.view3dPane();
    assertEquals(ViewMode.PLAN, preview.mode());
    assertNull(find(preview, JComponent.class, "previewLoadingText"));
    var slice = preview.sliceView();
    assertTrue(showsPlatformCells(slice), "Top must contain the recorded platform cells");
    assertInFrame(view, slice);
    assertEquals(PLATFORM, slice.selected());
    var drawing = slice.drawingBounds().intersection(slice.getVisibleRect());
    assertTrue(
        slice.visible().stream()
            .filter(StudioDeskTest::platformWrite)
            .anyMatch(mark -> {
              var run = mark.run();
              var center = slice.placementPixel(run.x() + run.length() / 2, run.y(), run.z());
              return drawing.contains(center[0], center[1]);
            }),
        "The selected platform must be inside the drawing");
  }

  private static void assertInFrame(WorkspaceView view, JComponent component) {
    assertNotNull(component);
    for (Component ancestor = component; ancestor != view; ancestor = ancestor.getParent()) {
      assertNotNull(ancestor, "Evidence must belong to the hosted workspace");
      assertTrue(ancestor.isVisible(), () -> "Hidden workspace component: " + component);
    }
    if (view.isDisplayable())
      assertTrue(component.isShowing(), () -> "Hidden component: " + component);
    assertFalse(component.getVisibleRect().isEmpty(), () -> "Empty frame for " + component);
  }

  private static void verifySidebarLabels(WorkspaceView view, Theme theme) {
    var settings = SettingsDialog.createPanel(view);
    var names = find(settings, JCheckBox.class, "view.workspace-labels");
    var toolsOption = find(settings, JCheckBox.class, "view.preview-labels");
    assertFalse(names.isSelected());
    assertTrue(toolsOption.isSelected());
    var site = find(view, JButton.class, "view.site");
    var select =
        find(
            view.workspaceToolbar().previewTools(),
            AbstractButton.class,
            "extension-action-tools.select");
    assertEquals("Select", select.getText());
    assertEquals(SwingConstants.BOTTOM, select.getVerticalTextPosition());
    assertEquals("", site.getText());
    assertEquals("Site", site.getAccessibleContext().getAccessibleName());
    assertEquals("Select", select.getText());
    toolsOption.doClick(0);
    assertEquals("", select.getText());
    paint(settings, "preferences-" + theme.id(), 800, 590);
    layoutAt(view, 960, 640);
    assertInFrame(view, site);
    assertDemoSourceVisible(view);
    assertDemoPreviewVisible(view);
    writeScreenshot(view, "icons-" + theme.id());
    names.doClick(0);
    toolsOption.doClick(0);
    assertEquals("Site", site.getText());
    names.doClick(0);
    assertEquals("", site.getText());
  }

  private static void exerciseExplore(WorkspaceView view) {
    var desk = assertInstanceOf(StudioDesk.class, view.dockHost());
    layoutAt(view, 1440, 900);
    view.run("studio.explore");
    assertEquals("explore", desk.selectedTaskPane());
    var tools = find(view, Explore.class, null);
    assertNotNull(tools);
    String id = "extension.fixture.action.inspect";
    view.siteActions().register(SiteActions.SiteAction.of(id, "Inspect terrain", () -> {}));
    tools.refresh();
    assertNotNull(find(tools, JButton.class, id));
    view.siteActions().remove(id);
    tools.refresh();
    assertNull(find(tools, JButton.class, id));
    var preview = view.view3dPane();
    view.run("scene.mode-3d");
    preview.cutAbove(60);
    layoutAt(view, 1440, 900);
    assertTrue(find(view, JButton.class, "camera.cut-clear").getWidth() > 0);
    preview.cutAbove(null);
  }

  private static void captureDemoExplore(WorkspaceView view, Theme theme) {
    layoutAt(view, 1440, 900);
    var tools = find(view, Explore.class, null);
    assertInFrame(view, tools);
    // Frame selection waits for a selection, so it sits in the fold of tools that cannot run now.
    ExploreGuidanceTest.showUnavailable(tools);
    layoutAt(view, 1440, 900);
    var frame = find(tools, JButton.class, "view.show-selection");
    assertInFrame(view, frame);
    assertFalse(Buttons.acts(frame));
    var reason = find(tools, JTextArea.class, "view.show-selection.reason");
    assertInFrame(view, reason);
    String alreadyVisible = "The selection is already in view.";
    assertEquals(alreadyVisible, reason.getText());
    assertEquals(alreadyVisible, frame.getAccessibleContext().getAccessibleDescription());
    assertDemoSourceVisible(view);
    assertDemoPreviewVisible(view);
    writeScreenshot(view, "explore-" + theme.id());
  }

  private static void openCompactRunDrawer(WorkspaceView view) {
    view.run("view.annotations");
    assertNotNull(find(view, JButton.class, "studio.discuss-note"));
    assertNotNull(view.unavailableReason("studio.discuss-note"));
    view.run("view.plan");
    assertNotNull(find(view, JButton.class, "plan.show-history"));
    view.run("plan.show-history");
    assertNotNull(find(view, JButton.class, "planHistoryBack"));
    view.run("view.site");
    view.run("view.editor");
    layoutAt(view, 960, 640);
    view.run("view.runs");
    // Keep the empty drawer example while the editor and preview show the demo selection.
    view.run("run.clear-finished");
  }

  private static void verifyCompactWorkspace(WorkspaceView view, Theme theme) {
    var desk = assertInstanceOf(StudioDesk.class, view.dockHost());
    var preview = view.view3dPane();
    assertEquals("run", desk.selectedDrawerPane());
    layoutAt(view, 900, 640);
    var run = find(view, RunPane.class, null);
    assertInFrame(view, find(run, EmptyState.class, null));
    assertDemoSourceVisible(view);
    assertFalse(desk.isOpen("view3d"));
    writeScreenshot(view, "compact-" + theme.id());
    var site = find(view, JButton.class, "view.site");
    assertTrue(site.getWidth() >= site.getPreferredSize().width);
    assertTrue(site.getHeight() >= site.getPreferredSize().height);
    assertTrue(preview.getHeight() > 200);
    view.run(DockActions.focusId("view3d"));
    layoutAt(view, 900, 640);
    assertEquals("run", desk.selectedDrawerPane());
    assertInFrame(view, find(run, EmptyState.class, null));
    assertFalse(desk.isOpen("editor"));
    assertDemoPreviewVisible(view);
    writeScreenshot(view, "compact-preview-" + theme.id());
    view.run("view.editor");
    view.run("studio.close-drawer");
    assertEquals("site", desk.selectedTaskPane());
    assertNull(desk.selectedDrawerPane());
    assertSame(preview, view.view3dPane());
    var older = CommandTestHooks.stored("a".repeat(64), "manifest", Instant.EPOCH);
    var selected = CommandTestHooks.stored("b".repeat(64), "manifest", Instant.now());
    var menu =
        view.workspaceToolbar()
            .snapshotMenu(List.of(older, selected), selected.digest(), entry -> {});
    assertTrue(((JRadioButtonMenuItem) menu.getComponent(0)).isSelected());
    assertEquals(1, ((JMenu) menu.getComponent(menu.getComponentCount() - 1)).getItemCount());
  }

  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void idleAgent() throws Exception {
    var window =
        showWorkspaceWindow(
            "Assembly Studio layout check",
            Theme.DARK,
            new Dimension(1440, 900),
            () -> new WorkspaceView(DemoSite.open(DEMO_SITE)));
    var owner = window.view();
    var count = new AtomicInteger();
    var original = new AtomicReference<RepaintManager>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        original.set(RepaintManager.currentManager(owner));
        RepaintManager.setCurrentManager(
            new RepaintManager() {
              @Override
              public void addInvalidComponent(JComponent child) {
                if (child instanceof MarkdownPane && child.isShowing()) count.incrementAndGet();
                super.addInvalidComponent(child);
              }
            });
      });
      discussFirstNote(owner);
      Thread.sleep(2500);
      count.set(0);
      Thread.sleep(1200);
      assertTrue(count.get() < 20, "Idle reply layout requests " + count.get());
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("agent", owner.dockHost().selectedTaskPane());
        assertNotNull(find(owner, MarkdownPane.class, null));
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        try {
          window.dispose();
        } finally {
          if (original.get() != null) RepaintManager.setCurrentManager(original.get());
        }
      });
    }
  }

  private static void discussFirstNote(WorkspaceView owner) throws Exception {
    var notes =
        CellEditorWorkspaceTest.onEdt(() -> {
          owner.run("view.annotations");
          return (AnnotationsPanel) owner.extensionPanes().find("annotations").component();
        });
    // Keep the action on the test's timeline so a late load cannot select a note after teardown.
    var entries =
        CellEditorWorkspaceTest.onEdt(() -> AnnotationsTestHooks.refresh(notes))
            .get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      AnnotationsTestHooks.select(notes, entries.getFirst().id());
      owner.run("studio.discuss-note");
    });
  }

  private static final String RAIL_YARD_SITE =
      """
      site rail_yard {
        language = 1
        dimension = "minecraft:overworld"
        bounds = { min = [0, -64, 0] max = [255, 319, 255] }
      }
      """;
  private static final String RAIL_YARD_DESIGN =
      """
      cells platform_east {
        box = { min = [34, 70, 99] max = [42, 70, 107] }
        block = "minecraft:stone"
      }

      cells platform_east_leg_nw {
        box = { min = [34, 66, 99] max = [34, 69, 99] }
        block = "minecraft:stone"
      }

      cells platform_east_leg_ne {
        box = { min = [42, 66, 99] max = [42, 69, 99] }
        block = "minecraft:stone"
      }
      """;

  /// The Earthworks fixture has no platform design, so these tests write their own site beside a
  /// registry that also offers glass. Returns the registry's digest.
  private static String writeRailYard(Path site) throws Exception {
    Files.writeString(site.resolve("site.ae"), RAIL_YARD_SITE);
    Files.writeString(site.resolve("platform_east.ae"), RAIL_YARD_DESIGN);
    var registry =
        CellEditorWorkspaceTest.registryWithBlocks(
            site, "minecraft:glass", "minecraft:cyan_stained_glass", "minecraft:smooth_stone");
    return registry.getFileName().toString().replace(".json", "");
  }

  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  @EnabledIfEnvironmentVariable(named = "STUDIO_NEXT_EARTHWORKS", matches = ".+")
  @EnabledIfEnvironmentVariable(named = "AE_TEST_RUNTIME", matches = ".+")
  void editAndUndo(@TempDir Path directory) throws Exception {
    Path site = directory.toRealPath();
    var registry = writeRailYard(site);
    var original = Files.readString(site.resolve("platform_east.ae"));
    String element = "bay.platform_east_leg_nw";
    var model = CellEditorWorkspaceTest.world(site);
    var session = (LanguageServerSession) model.lsp();
    var preferences = CellEditorWorkspaceTest.preferences(model);
    var window =
        showWorkspaceWindow(
            "Assembly Studio block edit",
            Theme.DARK,
            new Dimension(1440, 900),
            () -> WorkspaceView.of(model).preferences(preferences).build());
    var owner = window.view();
    try {
      await("site loaded", () -> !owner.loading());
      CellEditorWorkspaceTest.connect(model);
      await(
          "engine knows the leg",
          () -> session.elements().stream().anyMatch(item -> item.name().equals(element)));
      session.setContext(Change.KEEP, Change.select(registry)).get(12, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> {
        owner.reveal(element);
        owner.dockHost().focusPane("inspector");
      });
      await(
          "editable block",
          () ->
              owner.blockListFile() != null
                  && owner.unavailableReason("studio.choose-block") == null);
      captureInspector(owner, "before");
      verifyUncommittedBlock(owner, element);
      verifyBlockPickerUndo(window, original, element);
      verifyBoundsEditUndo(owner, original);
      verifyAdoptionUndo(owner, original);
      captureInspector(owner, "restored");
    } finally {
      SwingUtilities.invokeAndWait(window::dispose);
    }
  }

  private static void verifyUncommittedBlock(WorkspaceView owner, String element) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      find(owner.elementInspector(), JTextField.class, "field-block")
          .setText("minecraft:gold_block");
      owner.reveal("bay.platform_east_leg_ne");
    });
    await(
        "other support has its own block",
        () ->
            "bay.platform_east_leg_ne"
                    .equals(InspectorTestHooks.shownElement(owner.elementInspector()))
                && blockIs(owner, "minecraft:stone"));
    SwingUtilities.invokeAndWait(() -> owner.reveal(element));
    await("return to the uncommitted block", () -> blockIs(owner, "minecraft:gold_block"));
    SwingUtilities.invokeAndWait(() -> {
      var field = find(owner.elementInspector(), JTextField.class, "field-block");
      var key = field.getInputMap().get(KeyStroke.getKeyStroke("ESCAPE"));
      field.getActionMap().get(key).actionPerformed(new ActionEvent(field, 0, "revert"));
      assertEquals("minecraft:stone", field.getText());
    });
  }

  private static void verifyBlockPickerUndo(
      WorkspaceWindow workspace, String original, String element) throws Exception {
    var owner = workspace.view();
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(original, owner.editorPanel().currentText());
      find(owner, JButton.class, "studio.choose-block").doClick(0);
    });
    await(
        "picker",
        () -> {
          for (var window : workspace.frame().getOwnedWindows()) {
            if (!window.isShowing()) continue;
            QuickPicker<?> picker = find(window, QuickPicker.class, null);
            if (picker == null) continue;
            picker.search().setText("glass");
            assertEquals("minecraft:glass", picker.rows().getFirst());
            picker.chooseSelected();
            return true;
          }
          return false;
        });
    int start =
        original.indexOf("minecraft:stone", original.indexOf(element.substring("bay.".length())));
    String changed =
        original.substring(0, start)
            + original.substring(start).replaceFirst("minecraft:stone", "minecraft:glass");
    await("glass in source", () -> changed.equals(owner.editorPanel().currentText()));
    await("glass in inspector", () -> blockIs(owner, "minecraft:glass"));
    captureInspector(owner, "glass");
    await("undo available", () -> owner.unavailableReason("edit.undo-workspace-edit") == null);
    SwingUtilities.invokeAndWait(() -> owner.run("edit.undo-workspace-edit"));
    await(
        "original source and inspector",
        () ->
            original.equals(owner.editorPanel().currentText())
                && blockIs(owner, "minecraft:stone"));
  }

  private static void verifyBoundsEditUndo(WorkspaceView owner, String original) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var lower = find(owner.elementInspector(), JTextField.class, "Box Min Y");
      assertEquals("66", lower.getText());
      lower.setText("65");
      lower.postActionEvent();
    });
    await(
        "longer leg",
        () ->
            owner.editorPanel().currentText().contains("min = [34, 65, 99]")
                && dimension(owner.elementInspector(), "1×5×1"));
    captureInspector(owner, "lower");
    SwingUtilities.invokeAndWait(() -> {
      var field = find(owner.elementInspector(), JTextField.class, "Box Min Y");
      assertTrue(owner.designUndoAt(field), "A committed number should undo the design edit");
      var key = Actions.get("edit.undo").keyStroke();
      var binding = field.getInputMap().get(key);
      assertNotNull(binding);
      var action = field.getActionMap().get(binding);
      assertNotNull(action);
      action.actionPerformed(
          new ActionEvent(field, ActionEvent.ACTION_PERFORMED, binding.toString()));
    });
    await(
        "original leg",
        () ->
            original.equals(owner.editorPanel().currentText())
                && dimension(owner.elementInspector(), "1×4×1"));
  }

  private static void verifyAdoptionUndo(WorkspaceView owner, String original) throws Exception {
    SwingUtilities.invokeAndWait(
        () -> find(owner.elementInspector(), JButton.class, "adoptSetting").doClick(0));
    await(
        "adoption in design",
        () ->
            owner.editorPanel().currentText().contains("adopt = in_place")
                && owner.unavailableReason("edit.undo-workspace-edit") == null);
    SwingUtilities.invokeAndWait(() -> owner.run("edit.undo-workspace-edit"));
    await(
        "adoption undone",
        () ->
            original.equals(owner.editorPanel().currentText())
                && find(owner.elementInspector(), JButton.class, "adoptSetting") != null
                && find(owner.elementInspector(), JButton.class, "remove-adopt--1") == null
                && blockIs(owner, "minecraft:stone"));
  }

  private static boolean blockIs(WorkspaceView owner, String id) {
    var field = find(owner.elementInspector(), JTextField.class, "field-block");
    return field != null && field.isShowing() && field.isEnabled() && field.getText().equals(id);
  }

  private static boolean dimension(Container parent, String size) {
    if (parent instanceof JLabel label && label.getText() != null && label.getText().contains(size))
      return true;
    for (var child : parent.getComponents())
      if (child.isVisible() && child instanceof Container nested && dimension(nested, size))
        return true;
    return false;
  }

  private static void captureInspector(WorkspaceView owner, String step) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var panel = owner.elementInspector();
      paint(panel, "live-" + step, panel.getWidth(), panel.getHeight());
    });
  }

  private static void await(String state, BooleanSupplier condition) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    do {
      var check = new FutureTask<>(condition::getAsBoolean);
      SwingUtilities.invokeAndWait(check);
      if (check.get()) return;
      Thread.sleep(50);
    } while (System.nanoTime() < end);
    fail("Timed out waiting for " + state);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void exploreGuidesAnUnavailableExtensionSearch(Theme theme, @TempDir Path directory)
      throws Exception {
    var site = directory.toRealPath().resolve("site");
    copySiteFixture(Path.of("fixtures/test-extension/site"), site);
    var settings = directory.resolve("state");
    rememberExtension(site, settings, "fixture.test", "declined");
    var preferences = new StudioPreferences(settings.resolve("preferences.properties"));
    var questions = new AtomicInteger();
    var recovery = new CompletableFuture<Void>();
    var create =
        new FutureTask<>(() ->
            openExploreSite(
                DemoSite.openLocal(site),
                preferences,
                theme,
                (path, answer) -> answer.accept(questions.incrementAndGet() > 1),
                recovery));
    SwingUtilities.invokeAndWait(create);
    var owner = create.get();
    try {
      verifyExploreTrust(owner, theme, questions);
      recovery.complete(null);
      owner.extensionSession().ready().get(10, TimeUnit.SECONDS);
      verifyExplorePermission(owner, theme);
      verifyForgottenExplorePermission(owner, theme);
      assertEquals(StudioPreferences.SiteTrust.UNASKED, preferences.siteTrust(site));
    } finally {
      recovery.complete(null);
      SwingUtilities.invokeAndWait(owner::dispose);
    }
  }

  private static WorkspaceView openExploreSite(
      DemoSite site,
      StudioPreferences preferences,
      Theme theme,
      EngineTestHooks.Prompt trust,
      CompletableFuture<Void> recovery) {
    StudioTheme.install(theme);
    var previous = WorkspaceView.hostFactory;
    StudioDesk.install();
    try {
      var runs = new MutationRuns();
      var owner =
          WorkspaceView.of(site)
              .onQuit(() -> {})
              .preferences(preferences)
              .mutationRuns(runs)
              .startups((path, session, stored, engines, parent, report) ->
                  EngineTestHooks.startup(
                      path,
                      session,
                      stored,
                      engines,
                      trust,
                      Runnable::run,
                      SwingUtilities::invokeLater,
                      report))
              .engine(WorkspaceEngine.none())
              .build();
      proposals(owner.proposals()).holdWorkerForTest(recovery);
      return owner;
    } finally {
      WorkspaceView.hostFactory = previous;
    }
  }

  private static void verifyExploreTrust(WorkspaceView owner, Theme theme, AtomicInteger questions)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      owner.run("studio.explore");
      var explore = find(owner, Explore.class, null);
      var search = find(explore, JTextField.class, null);
      search.setText("fixture.test");
      var trust = find(explore, JButton.class, "language.trust");
      assertNotNull(trust, "An unavailable extension search should offer trust");
      assertTrue(Buttons.acts(trust));
      assertNotNull(find(explore, JButton.class, "app.palette"));
      search.postActionEvent();
      assertEquals(1, questions.get(), "Enter on an empty search must wait for explicit action");
      captureExplore(owner, "trust", theme);
      search.setText("");
      assertNotNull(find(explore, JButton.class, "language.trust"), "While browsing");
      assertTrue(Buttons.acts(find(explore, JButton.class, "extensions.manage")));
      search.setText("fixture.test");
      trust.doClick(0);
      assertEquals(2, questions.get());
    });
    SwingUtilities.invokeAndWait(() -> {
      var explore = find(owner, Explore.class, null);
      assertNull(find(explore, JButton.class, "language.trust"));
      assertNull(find(explore, JButton.class, "extensions.manage"));
      assertTrue(exploreHelp(explore).contains("checking"));
    });
  }

  private static void verifyExplorePermission(WorkspaceView owner, Theme theme) throws Exception {
    await(
        "extension permission guidance",
        () -> find(find(owner, Explore.class, null), JButton.class, "extensions.manage") != null);
    SwingUtilities.invokeAndWait(() -> {
      var explore = find(owner, Explore.class, null);
      var search = find(explore, JTextField.class, null);
      assertEquals("fixture.test", search.getText());
      assertTrue(owner.extensionSession().loadedModules().isEmpty());
      assertTrue(exploreHelp(explore).contains("Studio didn’t load fixture.test."));
      assertTrue(exploreHelp(explore).contains("Forget its saved permission in Manage extensions"));
      assertTrue(Buttons.acts(find(explore, JButton.class, "extensions.manage")));
      assertNotNull(find(explore, JButton.class, "app.palette"));
      captureExplore(owner, "permission", theme);
      search.setText("");
      assertTrue(exploreHelp(explore).contains("Studio didn’t load fixture.test."));
      ExploreGuidanceTest.showUnavailable(explore);
      assertNotNull(find(explore, JButton.class, WorkspaceTextures.BUILD));
      paint(owner, "explore-browse-" + theme.id(), 960, 640);
      search.setText("fixture.test");
    });
  }

  private static void verifyForgottenExplorePermission(WorkspaceView owner, Theme theme)
      throws Exception {
    var session = owner.extensionSession();
    var saved = new FutureTask<>(session::rememberedDecisions);
    SwingUtilities.invokeAndWait(saved);
    var decision = saved.get().get(5, TimeUnit.SECONDS).getFirst();
    var forget = new FutureTask<>(() -> session.forgetDecision(decision.fingerprint()));
    SwingUtilities.invokeAndWait(() -> {
      var dialog = ExtensionTestHooks.forgetDialog(decision.name(), decision.fingerprint(), forget);
      dialog.primaryButton().doClick(0);
    });
    forget.get(5, TimeUnit.SECONDS).get(5, TimeUnit.SECONDS);
    await(
        "extension reopen guidance",
        () ->
            exploreHelp(find(owner, Explore.class, null))
                .equals("Close and reopen this site to check for fixture.test again."));
    SwingUtilities.invokeAndWait(() -> {
      var explore = find(owner, Explore.class, null);
      assertTrue(session.loadedModules().isEmpty());
      assertNotNull(find(explore, JButton.class, "extensions.manage"));
      assertNotNull(find(explore, JButton.class, "app.palette"));
      captureExplore(owner, "forgot", theme);
      owner.run("language.forget-trust");
    });
    SwingUtilities.invokeAndWait(() -> {
      var explore = find(owner, Explore.class, null);
      assertNotNull(find(explore, JButton.class, "language.trust"));
      assertNull(find(explore, JButton.class, "extensions.manage"));
    });
  }

  private static String exploreHelp(Explore explore) {
    var help = find(explore, JTextArea.class, "exploreExtensionHelp");
    assertNotNull(help);
    return help.getText();
  }

  private static void captureExplore(WorkspaceView owner, String state, Theme theme) {
    paint(owner, "explore-" + state + "-" + theme.id() + "-960", 960, 640);
    paint(owner, "explore-" + state + "-" + theme.id() + "-1366", 1366, 854);
  }

  @Test
  @EnabledIfEnvironmentVariable(named = "STUDIO_NEXT_EARTHWORKS", matches = ".+")
  void exploreFindsLoadedToolsAlongsideAnUnavailableExtension(@TempDir Path directory)
      throws Exception {
    var site = directory.toRealPath().resolve("site");
    copySiteFixture(Path.of(System.getenv("STUDIO_NEXT_EARTHWORKS")), site);
    addTestComponent(site);
    var settings = directory.resolve("state");
    rememberExtension(site, settings, "earthworks", "declined");
    rememberExtension(site, settings, "fixture.test", "allowed");
    var preferences = new StudioPreferences(settings.resolve("preferences.properties"));
    preferences.setSiteTrust(site, true);
    var create =
        new FutureTask<>(() ->
            openExploreSite(
                DemoSite.openLocal(site),
                preferences,
                Theme.DARK,
                (path, answer) -> fail("The site has saved trust"),
                CompletableFuture.completedFuture(null)));
    SwingUtilities.invokeAndWait(create);
    var owner = create.get();
    try {
      SwingUtilities.invokeAndWait(() -> owner.run("studio.explore"));
      owner.extensionSession().ready().get(10, TimeUnit.SECONDS);
      await(
          "mixed extension catalog",
          () -> {
            var explore = find(owner, Explore.class, null);
            return find(explore, JButton.class, "extension.fixture.test.action.greet") != null
                && find(explore, JButton.class, "extensions.manage") != null;
          });
      SwingUtilities.invokeAndWait(() -> verifyMixedExploreCatalog(owner));
    } finally {
      SwingUtilities.invokeAndWait(owner::dispose);
    }
  }

  private static void addTestComponent(Path site) throws IOException {
    var fixture = Path.of("fixtures/test-extension/site");
    var lock = Json.object(Json.read(site.resolve("ae.lock")));
    var components = new LinkedHashMap<>(Json.object(lock.get("components")));
    var fixtureLock = Json.object(Json.read(fixture.resolve("ae.lock")));
    var digest = (String) Json.object(fixtureLock.get("components")).get("fixture.test");
    var jar = Path.of(".ae/components", digest.substring(7) + ".jar");
    Files.copy(fixture.resolve(jar), site.resolve(jar));
    components.put("fixture.test", digest);
    Files.writeString(
        site.resolve("ae.lock"),
        Json.encode(Map.of("components", components, "libraries", lock.get("libraries"))));
  }

  private static void verifyMixedExploreCatalog(WorkspaceView owner) {
    assertEquals(
        List.of("fixture.test"),
        owner.extensionSession().loadedModules().stream().map(module -> module.name()).toList());
    var explore = find(owner, Explore.class, null);
    var search = find(explore, JTextField.class, null);
    var greet = "extension.fixture.test.action.greet";
    assertNotNull(find(explore, JButton.class, greet));
    assertNotNull(find(explore, JButton.class, "extensions.manage"));
    captureExplore(owner, "mixed", Theme.DARK);
    search.setText("earthworks");
    assertNull(find(explore, JButton.class, greet));
    assertTrue(exploreHelp(explore).contains("Studio didn’t load earthworks."));
    assertTrue(exploreHelp(explore).contains("Forget its saved permission"));
    assertTrue(Buttons.acts(find(explore, JButton.class, "extensions.manage")));
    search.setText("greet");
    assertTrue(Buttons.acts(find(explore, JButton.class, greet)));
    assertNull(find(explore, JButton.class, "extensions.manage"));
    assertNull(find(explore, JTextArea.class, "exploreExtensionHelp"));
    search.postActionEvent();
    var pane = owner.extensionPanes().find("extension.fixture.test.status");
    assertEquals(
        "Action invoked 1", find(pane.component(), JLabel.class, "fixture.test.status").getText());
    search.setText("manage extensions");
    assertTrue(
        find(explore, JTextArea.class, "extensions.manage.description")
            .getText()
            .contains("saved load permissions"));
  }

  @Test
  void testExtension(@TempDir Path directory) throws Exception {
    verifyTools(Path.of("fixtures/test-extension/site"), "fixture.test", directory, null);
  }

  @Test
  @EnabledIfEnvironmentVariable(named = "STUDIO_NEXT_EARTHWORKS", matches = ".+")
  void terrainTools(@TempDir Path directory) throws Exception {
    var fixture = Path.of(System.getenv("STUDIO_NEXT_EARTHWORKS"));
    var focus =
        GraphicsEnvironment.isHeadless() ? CellEditorWorkspaceTest.onEdt(DeskFocus::new) : null;
    try {
      verifyTools(fixture, "earthworks", directory, focus);
    } finally {
      if (focus != null) SwingUtilities.invokeAndWait(focus::restore);
    }
  }

  private static void verifyTools(Path fixture, String component, Path directory, DeskFocus focus)
      throws Exception {
    var site = directory.toRealPath().resolve("site");
    copySiteFixture(fixture, site);
    var settings = directory.resolve("state");
    var preferences = new StudioPreferences(settings.resolve("preferences.properties"));
    var runtime = System.getenv("AE_TEST_RUNTIME");
    boolean live = component.equals("earthworks") && runtime != null;
    var engine = live ? Path.of(runtime, "ae") : null;
    if (live) preferences.setEnginePath(engine.toAbsolutePath());
    // A local Studio module loads after site trust even when this test needs no engine.
    preferences.setSiteTrust(site, true);
    rememberExtension(site, settings, component, "allowed");
    var model = live ? CellEditorWorkspaceTest.world(site) : DemoSite.openLocal(site);
    var create =
        new FutureTask<>(() -> {
          StudioTheme.install(Theme.DARK);
          var previous = WorkspaceView.hostFactory;
          StudioDesk.install();
          try {
            return WorkspaceView.of(model).onQuit(() -> {}).preferences(preferences).build();
          } finally {
            WorkspaceView.hostFactory = previous;
          }
        });
    SwingUtilities.invokeAndWait(create);
    var owner = create.get();
    try {
      verifyExploreTools(owner, component);
      if (live) {
        verifyLiveTerrainTools(owner, (LanguageServerSession) model.lsp(), engine, focus);
        preferences.flushWrites().get(5, TimeUnit.SECONDS);
        var saved = new StudioPreferences(settings.resolve("preferences.properties"));
        assertFalse(saved.sidebarLabels().workspace());
        assertFalse(saved.sidebarLabels().preview());
      }
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        owner.dispose();
        assertTrue(owner.extensionSession().loadedModules().isEmpty());
        assertFalse(
            owner.siteActions().actions().stream()
                .anyMatch(action -> action.id().startsWith("extension." + component + ".")));
      });
    }
  }

  private static void copySiteFixture(Path fixture, Path site) throws IOException {
    try (var files = Files.walk(fixture)) {
      for (var file : files.toList()) {
        var target = site.resolve(fixture.relativize(file));
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
  }

  private static void rememberExtension(Path site, Path settings, String component, String decision)
      throws IOException {
    var components = Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
    var digest = (String) components.get(component);
    assertTrue(digest.matches("sha256:[0-9a-f]{64}"));
    Files.createDirectories(settings.resolve("extension-consent"));
    Files.writeString(
        settings.resolve("extension-consent/" + digest.substring(7) + ".decision"),
        decision + "\n");
  }

  private static void verifyExploreTools(WorkspaceView owner, String component) throws Exception {
    var started =
        new FutureTask<>(() -> {
          owner.run("studio.explore");
          return owner.extensionSession().ready();
        });
    SwingUtilities.invokeAndWait(started);
    started.get().get(10, TimeUnit.SECONDS);
    await(
        "extension tools in Explore",
        () -> {
          var explore = find(owner, Explore.class, null);
          return explore != null && find(explore, JTextArea.class, "exploreExtensionHelp") == null;
        });
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(1, owner.extensionSession().loadedModules().size());
      var explore = find(owner, Explore.class, null);
      assertNotNull(explore);
      verifyExploreWithoutRecovery(explore);
      var filter = find(explore, JTextField.class, null);
      filter.setText("textures");
      assertNotNull(find(explore, JButton.class, WorkspaceTextures.BUILD));
      assertNotNull(find(explore, JButton.class, "scene.choose-assets"));
      filter.setText("");
      var registered =
          owner.siteActions().actions().stream()
              .map(action -> action.id())
              .filter(id -> id.startsWith("extension." + component + "."))
              .toList();
      assertFalse(registered.isEmpty());
      // The extension's tools wait for the engine or a selected earthwork. The closed fold may hide
      // a blocked tool, but never one that can run now.
      for (var id : registered)
        if (Availability.of(owner, id).equals(Availability.READY))
          assertNotNull(find(explore, JButton.class, id), id);
      ExploreGuidanceTest.showUnavailable(explore);
      for (var id : registered) assertNotNull(find(explore, JButton.class, id), id);
      if (component.equals("earthworks")) {
        var search = find(explore, JTextField.class, null);
        search.setText("earthworks");
        String solve =
            registered.stream().filter(id -> id.endsWith(".solve")).findFirst().orElseThrow();
        assertEquals(
            owner.unavailableReason(solve),
            find(explore, JTextArea.class, solve + ".reason").getText());
        paint(explore, "terrain-dark", 320, 810);
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void exploreNeedsNoRecoveryAfterOpeningASiteWithoutModules(Theme theme, @TempDir Path directory)
      throws Exception {
    var site = Files.createDirectory(directory.resolve("site")).toRealPath();
    Files.writeString(
        site.resolve("site.ae"),
        """
        site example {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [-16, -64, -16] max = [-1, 319, -1] }
        }
        """);
    var preferences = new StudioPreferences(directory.resolve("state/preferences.properties"));
    var questions = new AtomicInteger();
    for (String visit : List.of("first open", "reopen")) {
      var create =
          new FutureTask<>(() ->
              openExploreSite(
                  DemoSite.openLocal(site),
                  preferences,
                  theme,
                  (path, answer) -> {
                    questions.incrementAndGet();
                    answer.accept(true);
                  },
                  CompletableFuture.completedFuture(null)));
      SwingUtilities.invokeAndWait(create);
      var owner = create.get();
      try {
        owner.extensionSession().ready().get(10, TimeUnit.SECONDS);
        SwingUtilities.invokeAndWait(() -> {
          owner.dockHost().focusPane("explore");
          var explore = find(owner, Explore.class, null);
          assertNotNull(explore);
          verifyExploreWithoutRecovery(explore);
          assertTrue(owner.extensionSession().loadedModules().isEmpty());
          captureExplore(owner, "no-modules", theme);
        });
        assertEquals(1, questions.get(), visit);
      } finally {
        SwingUtilities.invokeAndWait(owner::dispose);
      }
    }
  }

  private static void verifyExploreWithoutRecovery(Explore explore) {
    var search = find(explore, JTextField.class, null);
    assertNull(find(explore, JTextArea.class, "exploreExtensionHelp"));
    assertTrue(Buttons.acts(find(explore, JButton.class, "extensions.manage")));
    assertTrue(Buttons.acts(find(explore, JButton.class, "app.palette")));
    search.setText("no matching tool");
    assertNull(find(explore, JTextArea.class, "exploreExtensionHelp"));
    assertTrue(Buttons.acts(find(explore, JButton.class, "extensions.manage")));
    assertTrue(Buttons.acts(find(explore, JButton.class, "app.palette")));
    search.setText("manage extensions");
    assertTrue(Buttons.acts(find(explore, JButton.class, "extensions.manage")));
    search.setText("");
    assertNull(find(explore, JTextArea.class, "exploreExtensionHelp"));
  }

  private static void verifyLiveTerrainTools(
      WorkspaceView owner, LanguageServerSession session, Path engine, DeskFocus focus)
      throws Exception {
    await("workspace loaded", () -> !owner.loading());
    await(
        "Earthworks design bound",
        () -> {
          assertFalse(
              session.diagnostics().toString().contains("unsupported_api"),
              () -> engine + " cannot load this fixture: " + session.diagnostics());
          return session.elements().stream()
              .anyMatch(item -> item.name().equals("bay.grade") && item.kind().equals("earthwork"));
        });
    SwingUtilities.invokeAndWait(() -> owner.reveal("bay.grade"));
    await(
        "Earthworks tools ready",
        () -> {
          var explore = find(owner, Explore.class, null);
          return Buttons.acts(find(explore, JButton.class, "extension.earthworks.action.solve"))
              && Buttons.acts(find(explore, JButton.class, "extension.earthworks.action.pad"));
        });
    exerciseTerrain(owner, focus);
  }

  @Test
  @EnabledIfEnvironmentVariable(named = "AE_TEST_RUNTIME", matches = ".+")
  void firstView(@TempDir Path directory) throws Exception {
    var site = Files.createDirectory(directory.resolve("example")).toRealPath();
    Files.writeString(
        site.resolve("site.ae"),
        """
        site example {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [-16, -64, -16] max = [-1, 319, -1] }
        }
        """);
    var region = new SiteState.Region("minecraft:overworld", -1, -1, 1, 1);
    var starter =
        SetupTestHooks.createStarterExample(
            site, region, new ServerInfo.Dimension(region.dimension(), -64, 384));
    var preferences = new StudioPreferences(directory.resolve("settings/preferences.properties"));
    preferences.setEnginePath(Path.of(System.getenv("AE_TEST_RUNTIME"), "ae").toAbsolutePath());
    preferences.setSiteTrust(site, true);
    var model = CellEditorWorkspaceTest.world(site);
    var original = starter.apply(SiteState.empty().withRegion(region));
    var view = original.view();
    var selection = new SiteState.Selection("bay/plots/post.ae", "bay.post", null, -1, null);
    var tabs =
        original.tabs().open().stream()
            .map(tab -> new SiteState.OpenTab("bay/" + tab.file(), tab.line(), tab.column()))
            .toList();
    var state =
        original
            .withTabs(new SiteState.Tabs(tabs, selection.file()))
            .withView(
                new SiteState.View(
                    view.camera(),
                    view.framingGeneration(),
                    view.mode(),
                    view.seeThrough(),
                    view.cutHeight(),
                    view.top(),
                    view.side(),
                    selection));
    var scope = new org.assemblyengine.studio.workspace.site.SiteScope(model);
    SiteStateStore.open(scope.windowSettings(preferences.siteStatesDirectory()), site)
        .queueSave(state)
        .get(5, TimeUnit.SECONDS);
    var create =
        new FutureTask<>(() -> {
          StudioTheme.install(Theme.LIGHT);
          var previous = WorkspaceView.hostFactory;
          StudioDesk.install();
          try {
            return WorkspaceView.of(model).onQuit(() -> {}).preferences(preferences).build();
          } finally {
            WorkspaceView.hostFactory = previous;
          }
        });
    SwingUtilities.invokeAndWait(create);
    var owner = create.get();
    try {
      await(
          "post source",
          () ->
              Path.of("bay/plots/post.ae").equals(owner.editorPanel().currentFile())
                  && owner.editorPanel().currentText().contains("cells post"));
      await(
          "post selected",
          () -> "bay.post".equals(InspectorTestHooks.shownElement(owner.elementInspector())));
      SwingUtilities.invokeAndWait(() -> {
        var eye = owner.view3dPane().camera();
        assertEquals(-1.5, eye.x());
        assertEquals(79.5, eye.y());
        assertEquals(-1.5, eye.z());
        assertEquals(state.view().camera().distance(), eye.distance(), 0.0001);
        assertEquals(2, owner.editorPanel().places().open().size());
      });
    } finally {
      SwingUtilities.invokeAndWait(owner::dispose);
    }
  }

  @Test
  void preferenceDefaults(@TempDir Path directory) throws Exception {
    var prefs = new StudioPreferences(directory.resolve("preferences.properties"));
    assertFalse(prefs.sidebarLabels().workspace());
    assertTrue(prefs.sidebarLabels().preview());
  }

  private static void exerciseTerrain(WorkspaceView owner, DeskFocus focus) throws Exception {
    String area = "extension.earthworks.action.grade-area";
    SwingUtilities.invokeAndWait(() -> {
      owner.dockHost().focusPane("inspector");
    });
    await(
        "Planting menu",
        () -> find(owner.elementInspector(), JComboBox.class, "field-replant") != null);
    SwingUtilities.invokeAndWait(() -> {
      var inspector = owner.elementInspector();
      for (var theme : Theme.values()) {
        StudioTheme.switchTo(theme);
        SwingUtilities.updateComponentTreeUI(owner);
        paint(inspector, "planting-" + theme.id(), 300, 1150);
        var combo = find(inspector, JComboBox.class, "field-replant");
        var segments = find(inspector, SegmentedChoice.class, null);
        assertNotNull(segments);
        assertTrue(
            combo.getHeight() >= StudioTheme.px("control-height"),
            "Combo height " + combo.getHeight());
        assertTrue(
            segments.focusTarget().getHeight() >= StudioTheme.px("control-height-compact"),
            "Segment height " + segments.focusTarget().getHeight());
      }
      StudioTheme.switchTo(Theme.DARK);
      SwingUtilities.updateComponentTreeUI(owner);
      owner.dockHost().focusPane("explore");
      if (focus != null) DrawingTestHooks.focusRequest(owner.toolsForTest(), focus::grant);
    });
    // Solve and Pad can be ready while Area still waits for the drawing catalog.
    await("Area ready in Explore", () -> clickAreaDescriptionIfReady(owner, area));
    await(
        "Explore drawing step",
        () -> {
          var guide = find(owner, JTextArea.class, "drawingGuide");
          return guide != null && guide.getText().contains("First corner");
        });
    SwingUtilities.invokeAndWait(() -> {
      if (focus != null) verifyAreaResize(owner, focus);
      var explore = find(owner, Explore.class, null);
      assertTrue(find(explore, JButton.class, area).isSelected());
      paint(owner, "earthworks-drawing", 1440, 900);
      find(explore, JButton.class, "tools.cancel").doClick(0);
    });
    await("drawing cancelled", () -> find(owner, JTextArea.class, "drawingGuide") == null);
    SwingUtilities.invokeAndWait(() -> owner.run("view.preview-labels"));
  }

  private static boolean clickAreaDescriptionIfReady(WorkspaceView owner, String area) {
    var explore = find(owner, Explore.class, null);
    if (explore == null) return false;
    var command = find(explore, JButton.class, area);
    var description = find(explore, JTextArea.class, area + ".description");
    if (command == null || !Buttons.acts(command) || description == null) return false;
    paint(owner, "earthworks-tools", 1440, 900);
    // The Engine can invalidate the catalog while Swing is still showing the enabled row.
    if (owner.unavailableReason(area) != null) return false;
    description.dispatchEvent(
        new MouseEvent(
            description, MouseEvent.MOUSE_CLICKED, 1, 0, 1, 1, 1, false, MouseEvent.BUTTON1));
    return true;
  }

  private static void verifyAreaResize(WorkspaceView view, DeskFocus focus) {
    assertTrue(view.dockHost().isOpen("editor"));
    assertTrue(view.dockHost().isOpen("view3d"));
    assertSame(view.view3dPane(), focus.getPermanentFocusOwner());
    // With no native window the tool's mode command always reveals Preview. Reestablish
    // Source as the last choice, then return focus to the already visible canvas.
    view.run("view.editor");
    focus.grant(areaSource(view));
    focus.grant(view.view3dPane());
    focus.type('7');
    resizeDesk(view, 1440, 900);
    var field = find(view.view3dPane(), DrawingTestHooks.DRAWING_EDITOR, null);
    assertNotNull(field);
    focus.press(KeyEvent.VK_ENTER, '\n');
    String error = "Enter whole numbers for X, Y and Z within the coordinate range.";
    assertEquals(error, field.getAccessibleContext().getAccessibleDescription());
    assertEquals("7", field.getSelectedText());
    var sizes = view.dockHost().sizes();
    int editorWidth = view.editorPanel().getWidth();

    resizeDesk(view, 960, 640);
    assertTrue(view.dockHost().isOpen("view3d"));
    assertFalse(view.dockHost().isOpen("editor"));
    assertSame(field, find(view, DrawingTestHooks.DRAWING_EDITOR, null));
    assertSame(field, focus.getPermanentFocusOwner());
    assertEquals("7", field.getSelectedText());
    assertEquals(error, field.getAccessibleContext().getAccessibleDescription());
    paint(view, "earthworks-area-compact", 960, 640);
    focus.type('8');
    assertEquals("8", field.getText());

    chooseSurface(view, "view.editor");
    assertNull(find(view, DrawingTestHooks.DRAWING_EDITOR, null));
    assertTrue(view.dockHost().isOpen("editor"));
    chooseSurface(view, DockActions.focusId("view3d"));
    assertSame(field, find(view, DrawingTestHooks.DRAWING_EDITOR, null));
    assertEquals("8", field.getText());

    resizeDesk(view, 1440, 900);
    assertEquals(editorWidth, view.editorPanel().getWidth());
    assertEquals(sizes, view.dockHost().sizes());
    var source = areaSource(view);
    focus.grant(source);
    String original = source.getText();
    source.setCaretPosition(0);
    focus.type(' ');
    resizeDesk(view, 960, 640);
    assertTrue(view.dockHost().isOpen("editor"));
    assertSame(source, focus.getPermanentFocusOwner());
    assertEquals(1, source.getCaretPosition());
    assertEquals(" " + original, source.getText());
    assertFalse(view.dockHost().isOpen("view3d"));
    focus.press(KeyEvent.VK_BACK_SPACE, '\b');
    assertEquals(original, source.getText());
    resizeDesk(view, 1440, 900);
    assertSame(source, focus.getPermanentFocusOwner());
    assertEquals(editorWidth, view.editorPanel().getWidth());
  }

  private static void chooseSurface(WorkspaceView view, String id) {
    find(view, AbstractButton.class, id).doClick(0);
    layout(view);
  }

  private static JTextArea areaSource(WorkspaceView view) {
    var source = (JTextArea) view.editorPanel().revealDiagnosticCaret();
    assertEquals("Design file grade.ae", source.getAccessibleContext().getAccessibleName());
    return source;
  }

  private static void resizeDesk(WorkspaceView view, int width, int height) {
    view.setSize(width, height);
    layout(view);
  }

  private static final class DeskFocus extends DefaultKeyboardFocusManager {
    private final KeyboardFocusManager previous = getCurrentKeyboardFocusManager();

    DeskFocus() {
      setCurrentKeyboardFocusManager(this);
    }

    void grant(Component target) {
      var prior = getPermanentFocusOwner();
      if (prior == target) return;
      setGlobalFocusOwner(target);
      setGlobalPermanentFocusOwner(target);
      if (prior != null)
        redispatchEvent(prior, new FocusEvent(prior, FocusEvent.FOCUS_LOST, false, target));
      redispatchEvent(target, new FocusEvent(target, FocusEvent.FOCUS_GAINED, false, prior));
    }

    void type(char value) {
      var target = getFocusOwner();
      redispatchEvent(
          target, new KeyEvent(target, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, value));
    }

    void press(int code, char value) {
      var target = getFocusOwner();
      redispatchEvent(target, new KeyEvent(target, KeyEvent.KEY_PRESSED, 0, 0, code, value));
      redispatchEvent(target, new KeyEvent(target, KeyEvent.KEY_RELEASED, 0, 0, code, value));
    }

    void restore() {
      setGlobalFocusOwner(null);
      setGlobalPermanentFocusOwner(null);
      setCurrentKeyboardFocusManager(previous);
    }
  }

  @Test
  void catalogRejectsMissingOrUnverifiedInputs(@TempDir Path folder) throws Exception {
    var file = folder.resolve("0".repeat(64) + ".json");
    assertThrows(IOException.class, () -> BlockCatalog.load(file));
    Files.writeString(file, "{}");
    assertThrows(IOException.class, () -> BlockCatalog.load(file));
    assertEquals("Smooth stone", CellEditor.name("minecraft:smooth_stone"));
  }

  @Test
  void noteFollowsTheChosenPositionAndCannotBeRetargeted() throws Exception {
    var create = new FutureTask<>(() -> open(Theme.DARK));
    SwingUtilities.invokeAndWait(create);
    var owner = create.get();
    try {
      var notes = (AnnotationsPanel) owner.extensionPanes().find("annotations").component();
      var loaded = new FutureTask<>(() -> AnnotationsTestHooks.refresh(notes));
      SwingUtilities.invokeAndWait(loaded);
      var entries = loaded.get().get(5, TimeUnit.SECONDS);
      assertTrue(entries.size() > 1);
      SwingUtilities.invokeAndWait(() -> {
        owner.run("view.annotations");
        AnnotationsTestHooks.select(notes, entries.getFirst().id());
        assertNull(owner.unavailableReason("studio.discuss-note"));
        owner.run("studio.discuss-note");
        assertEquals("agent", owner.dockHost().selectedTaskPane());
        var handoff = find(owner, NoteHandoff.class, null);
        assertNotNull(handoff);
        paint(handoff, "note-dark", 300, 210);
        assertEquals(
            AnnotationsPanel.copyText(entries.getFirst()),
            find(handoff, JTextArea.class, "noteSummary").getText());
        assertNotNull(owner.unavailableReason("studio.attach-note"));
        AnnotationsTestHooks.select(notes, entries.get(1).id());
        assertTrue(owner.unavailableReason("studio.attach-note").contains("changed"));
        owner.run("studio.dismiss-note");
        assertFalse(handoff.isVisible());
      });
    } finally {
      SwingUtilities.invokeAndWait(owner::dispose);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  @EnabledIfEnvironmentVariable(named = "STUDIO_NEXT_EARTHWORKS", matches = ".+")
  @EnabledIfEnvironmentVariable(named = "AE_TEST_RUNTIME", matches = ".+")
  void realCellsAndRegistry(Theme theme, @TempDir Path root) throws Exception {
    var file = Path.of("bay/platform_east.ae");
    var digest = writeRailYard(root);
    var blocks = BlockCatalog.load(root.resolve(".ae/registry").resolve(digest + ".json"));
    assertTrue(blocks.containsAll(List.of("minecraft:stone", "minecraft:glass")));
    var local = CellEditorWorkspaceTest.world(root);
    var surface = CellEditorWorkspaceTest.open(local, theme);
    try {
      CellEditorWorkspaceTest.connect(local)
          .setContext(Change.KEEP, Change.select(digest))
          .get(12, TimeUnit.SECONDS);
      var archive = Optional.ofNullable(System.getenv("STUDIO_NEXT_TEXTURES")).map(Path::of);
      if (archive.isPresent())
        SwingUtilities.invokeAndWait(() -> {
          surface.view().localScene().chooseWith(() -> archive);
          surface.view().run("scene.choose-assets");
        });
      testInspector(
          surface, file, Files.readString(root.resolve(file)), theme, archive.isPresent());
    } finally {
      surface.close();
    }
  }

  private static void testInspector(
      CellEditorWorkspaceTest.Surface surface,
      Path file,
      String original,
      Theme theme,
      boolean textured)
      throws Exception {
    var element = "platform_east_leg_nw";
    var view = surface.view();
    var inspector = view.elementInspector();
    surface.inspect(file, element);
    SwingUtilities.invokeAndWait(() -> {
      assertNotNull(surface.choose());
      assertEquals("minecraft:stone", surface.block().getText());
      paint(inspector, "cells-" + theme.id(), 300, 380);
    });
    verifyStalePicker(surface, file, original);
    surface.inspect(file, element);
    var picker = browseBlocks(surface);
    SwingUtilities.invokeAndWait(() -> {
      picker.search().setText("glass");
      assertEquals("minecraft:glass", picker.rows().getFirst());
    });
    if (textured)
      await(
          "glass textures in picker",
          () ->
              texturedBlock(picker, "minecraft:glass")
                  && texturedBlock(picker, "minecraft:cyan_stained_glass"));
    SwingUtilities.invokeAndWait(() -> {
      paint(
          picker,
          "picker-" + theme.id(),
          picker.getPreferredSize().width,
          picker.getPreferredSize().height);
      CellEditorWorkspaceTest.key(picker.search(), "ENTER");
    });
    int start = original.indexOf("cells " + element);
    var changed =
        original.substring(0, start)
            + original.substring(start).replaceFirst("minecraft:stone", "minecraft:glass");
    await(
        "glass written only in the selected element",
        () -> changed.equals(view.editorPanel().currentText()));
    await("glass in current Inspector settings", () -> glassReadyForAdoption(surface));
    verifyAdoption(surface, theme, changed);
  }

  private static boolean glassReadyForAdoption(CellEditorWorkspaceTest.Surface surface) {
    return currentInspectorSettings(surface)
        && surface.block() != null
        && "minecraft:glass".equals(surface.block().getText())
        && surface.view().unavailableReason("inspector.adoptSetting") == null;
  }

  private static boolean currentInspectorSettings(CellEditorWorkspaceTest.Surface surface) {
    var view = surface.view();
    var lsp = surface.model().lsp();
    var current = view.elementInspector().currentMembers();
    if (current == null || !lsp.designCurrent()) return false;
    var retained = current.members().retained();
    return retained.versions().equals(lsp.fileVersions())
        && lsp.elementsSnapshot().filter(retained.snapshot()::equals).isPresent();
  }

  private static void verifyStalePicker(
      CellEditorWorkspaceTest.Surface surface, Path file, String original) throws Exception {
    var stale = browseBlocks(surface);
    surface.inspect(file, "platform_east_leg_ne");
    SwingUtilities.invokeAndWait(() -> {
      stale.search().setText("Smooth stone");
      assertEquals("minecraft:smooth_stone", stale.rows().getFirst());
      CellEditorWorkspaceTest.key(stale.search(), "ENTER");
      assertEquals(original, surface.view().editorPanel().currentText());
      assertEquals("minecraft:stone", surface.block().getText());
    });
  }

  private static QuickPicker<String> browseBlocks(CellEditorWorkspaceTest.Surface surface)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      surface.picker().set(null);
      surface.choose().doClick(0);
    });
    await("block picker opens", () -> surface.picker().get() != null);
    return surface.picker().get();
  }

  private static boolean texturedBlock(QuickPicker<String> picker, String block) {
    int index = picker.rows().indexOf(block);
    if (index < 0) return false;
    var list = picker.results();
    var row = list.getCellRenderer().getListCellRendererComponent(list, block, index, true, false);
    if (!(row instanceof Container container)) return false;
    var label = find(container, JLabel.class, null);
    return label != null
        && label.getIcon() instanceof ImageIcon icon
        && icon.getClass() == ImageIcon.class
        && icon.getIconWidth() == StudioTheme.px("icon-md");
  }

  private static void verifyAdoption(
      CellEditorWorkspaceTest.Surface surface, Theme theme, String before) throws Exception {
    var view = surface.view();
    var inspector = view.elementInspector();
    SwingUtilities.invokeAndWait(() -> {
      var adoption = find(inspector, JButton.class, "adoptSetting");
      assertNotNull(adoption);
      assertEquals("Adopt matching blocks", adoption.getText());
      adoption.doClick(0);
    });
    await(
        "adoption in the selected element",
        () -> {
          var text = view.editorPanel().currentText();
          int start = text.indexOf("cells platform_east_leg_nw");
          int end = text.indexOf("cells platform_east_leg_ne");
          return !text.equals(before)
              && start >= 0
              && end > start
              && text.substring(start, end).contains("adopt = in_place");
        });
    await(
        "adopted settings in inspector",
        () ->
            currentInspectorSettings(surface)
                && find(inspector, JButton.class, "adoptSetting") == null
                && find(inspector, JButton.class, "remove-adopt--1") != null);
    SwingUtilities.invokeAndWait(() -> paint(inspector, "adopted-" + theme.id(), 300, 420));
  }
}
