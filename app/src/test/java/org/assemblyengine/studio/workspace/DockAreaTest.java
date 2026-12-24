package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.formdev.flatlaf.util.UIScale;
import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.BasicSplitPaneUI;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.KeyBindings;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Tabs;
import org.assemblyengine.studio.view3d.ReviewMarks;
import org.assemblyengine.studio.view3d.TestScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.dock.DockArea;
import org.assemblyengine.studio.workspace.dock.DockOverlay;
import org.assemblyengine.studio.workspace.dock.PaneLayout;
import org.assemblyengine.studio.workspace.dock.PaneRegion;
import org.assemblyengine.studio.workspace.dock.PaneRegistry;
import org.assemblyengine.studio.workspace.dock.PaneResize;
import org.assemblyengine.studio.workspace.dock.PaneSpec;
import org.assemblyengine.studio.workspace.dock.ToolWindow;
import org.assemblyengine.studio.workspace.dock.WorkspaceFit;
import org.assemblyengine.studio.workspace.dock.WorkspacePanes;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.review.ReviewPaneTest;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

public class DockAreaTest {
  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @Test
  void paneDigitsOpenFocusAndHideTheirPaneThenReturnToSource() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var original = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      var focus = new PaneFocusManager();
      var fields = paneFocusFields(focus);
      var registry = new PaneRegistry();
      WorkspacePanes.register(
          registry,
          fields.get("site"),
          fields.get("editor"),
          fields.get("run"),
          fields.get("inspector"),
          fields.get("agent"),
          fields.get("view3d"),
          fields.get("review"),
          fields.get("plan"),
          fields.get("annotations"),
          null);
      var context = new PaneDigitActions(registry);
      var dock = new DockArea(registry, context);
      context.dock = dock;
      KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
      try {
        var unbind = KeyBindings.install(dock, JPanel.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, context);
        try {
          for (int width : List.of(1440, 1100)) {
            resize(dock, width);
            focus.give(fields.get("editor"));
            assertPaneDigits(dock, fields);
          }
        } finally {
          unbind.run();
        }
      } finally {
        try {
          dock.dispose();
        } finally {
          KeyboardFocusManager.setCurrentKeyboardFocusManager(original);
        }
      }
    });
  }

  private static Map<String, JTextField> paneFocusFields(PaneFocusManager focus) {
    var fields = new HashMap<String, JTextField>();
    for (var id :
        List.of(
            "site",
            "editor",
            "run",
            "inspector",
            "agent",
            "view3d",
            "review",
            "plan",
            "annotations")) {
      fields.put(
          id,
          new JTextField() {
            @Override
            public boolean requestFocusInWindow() {
              focus.give(this);
              return true;
            }
          });
    }
    return fields;
  }

  private static void assertPaneDigits(DockArea dock, Map<String, JTextField> fields) {
    var ids = List.of("site", "inspector", "review", "plan", "agent", "annotations", "view3d");
    int modifier = StudioAction.MAC ? KeyEvent.META_DOWN_MASK : KeyEvent.ALT_DOWN_MASK;
    for (int i = 0; i < ids.size(); i++) {
      var id = ids.get(i);
      int digit = KeyEvent.VK_1 + i;
      char display = (char) ('1' + i);
      assertTrue(
          SwingUtilities.processKeyBindings(
              new KeyEvent(
                  fields.get("editor"), KeyEvent.KEY_PRESSED, 1, modifier, digit, display)));
      assertEquals(id, dock.focusedPane());
      assertTrue(dock.isOpen(id), id);
      assertTrue(
          SwingUtilities.processKeyBindings(
              new KeyEvent(fields.get(id), KeyEvent.KEY_PRESSED, 2, modifier, digit, display)));
      assertEquals("editor", dock.focusedPane());
      assertFalse(dock.isOpen(id), id);
    }
  }

  private static final class PaneFocusManager extends DefaultKeyboardFocusManager {
    void give(Component component) {
      setGlobalFocusOwner(component);
    }
  }

  private static final class PaneDigitActions implements ActionContext {
    private final PaneRegistry registry;
    private DockArea dock;

    PaneDigitActions(PaneRegistry registry) {
      this.registry = registry;
    }

    @Override
    public void run(String id) {
      registry.panes().stream()
          .filter(spec -> id.equals(spec.viewAction()))
          .findFirst()
          .ifPresent(spec -> dock.togglePane(spec.id()));
    }

    @Override
    public String commandLine(String id) {
      return null;
    }

    @Override
    public void status(String text) {}
  }

  @Test
  void rightColumnTabIconsInEveryTheme() throws Exception {
    for (var theme : Theme.values()) {
      var parts =
          ExtensionUiFixture.edt(() -> {
            StudioTheme.install(theme);
            var registry = registry(new ToolWindow("site", "Site", "folder"));
            var area = new DockArea(registry, new FakeContext());
            area.setSize(1440, 900);
            layoutTree(area);
            var tabs = (JTabbedPane) registry.find("inspector").component().getParent();
            assertEquals(4, tabs.getTabCount());
            for (int i = 0; i < tabs.getTabCount(); i++) assertTrue(tabs.getIconAt(i) != null);
            return new Object[] {area, tabs};
          });
      var area = (DockArea) parts[0];
      var tabs = (JTabbedPane) parts[1];
      try {
        ReviewScreenshotTest.shoot("dock-right-tabs", theme, tabs, tabs.getSize());
      } finally {
        ExtensionUiFixture.edt(() -> {
          area.dispose();
          return null;
        });
      }
    }
  }

  @Test
  void fiveRightColumnTabsFitWithoutLosingNamesInEveryTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      for (var theme : Theme.values()) {
        StudioTheme.install(theme);
        var registry = registry(new ToolWindow("site", "Site", "folder"));
        registry.register(
            new PaneSpec(
                "plan",
                "Plan",
                "plan",
                PaneRegion.RIGHT,
                4,
                true,
                true,
                "view.plan",
                new ToolWindow("plan", "Plan", "plan")));
        var area = new DockArea(registry, new FakeContext());
        try {
          for (int width : List.of(1440, 1280, 960)) {
            area.setSize(width, 800);
            layoutTree(area);
            var tabs = (JTabbedPane) registry.find("inspector").component().getParent();
            assertEquals(5, tabs.getTabCount());
            assertCompactTabs(tabs);
            area.showPane("plan");
            layoutTree(area);
            assertCompactTabs(tabs);
          }
          var tabs = (JTabbedPane) registry.find("inspector").component().getParent();
          var image =
              new BufferedImage(tabs.getWidth(), tabs.getHeight(), BufferedImage.TYPE_INT_RGB);
          var graphics = image.createGraphics();
          tabs.paint(graphics);
          graphics.dispose();
          var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
          try {
            Files.createDirectories(output);
            ImageIO.write(
                image,
                "png",
                output
                    .resolve("dock-right-compact-" + theme.name().toLowerCase(Locale.ROOT) + ".png")
                    .toFile());
          } catch (IOException failure) {
            throw new UncheckedIOException(failure);
          }
        } finally {
          area.dispose();
        }
      }
    });
  }

  @Test
  void compactSiteDrawerAndFullHeightRightTabsKeepThePreviewInTheCentre() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var registry = registry(new ToolWindow("site", "Site", "folder"));
      var area = new DockArea(registry, new FakeContext());
      try {
        // The task pane folds below the roomy breakpoint, or where its own width would squeeze
        // the pair, whichever is wider.
        int boundary =
            Math.max(
                PaneLayout.compactWidth(
                    PaneLayout.defaultNavigationWidth(1),
                    DockOverlay.px("dock-properties-width"),
                    false),
                UIScale.scale(WorkspaceFit.ROOMY));
        resize(area, boundary);
        var site = registry.find("site").component();
        var editor = registry.find("editor").component();
        var preview = registry.find("view3d").component();
        var review = registry.find("review").component();
        var drawer = (JPanel) findNamed(area, "dockOverlay");
        assertEquals(PaneLayout.defaultNavigationWidth(boundary), site.getWidth());
        resize(area, boundary - 1);
        assertFalse(site.getParent().isVisible());
        resize(area, 960);
        var sourceBounds = boundsIn(editor, area);
        var previewBounds = boundsIn(preview, area);
        area.toggleLeft();
        layoutTree(area);
        assertTrue(drawer.isVisible());
        assertSame(drawer, site.getParent());
        assertEquals(DockOverlay.px("dock-overlay-width"), drawer.getWidth());
        assertTrue(sourceBounds.intersects(boundsIn(drawer, area)));
        assertTrue(previewBounds.intersects(boundsIn(drawer, area)));
        assertEquals(previewBounds, boundsIn(preview, area));
        var escape = new KeyEvent(site, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ESCAPE, (char) 27);
        assertTrue(((DockOverlay) drawer.getParent()).escape(escape));
        assertFalse(drawer.isVisible());
        area.showPane("review");
        layoutTree(area);
        assertFalse(SwingUtilities.isDescendingFrom(review, drawer));
        assertSame(review, ((JTabbedPane) review.getParent()).getSelectedComponent());
        assertEquals(previewBounds.x, boundsIn(preview, area).x);
        assertFalse(drawer.isVisible());
        resize(area, 1440);
        assertFalse(drawer.isVisible());
        assertSame(review, ((JTabbedPane) review.getParent()).getSelectedComponent());
        assertTrue(boundsIn(editor, area).x < boundsIn(preview, area).x);
        layoutTree(area);
        assertTrue(boundsIn(editor, area).x < boundsIn(preview, area).x);
        assertSame(review, ((JTabbedPane) review.getParent()).getSelectedComponent());
      } finally {
        area.dispose();
      }
    });
  }

  public static Rectangle boundsIn(Component component, Container host) {
    return SwingUtilities.convertRectangle(component.getParent(), component.getBounds(), host);
  }

  public static void assertCompactTabs(JTabbedPane tabs) {
    assertTrue(tabs.getTabCount() > 0);
    assertTabNames(tabs);
    for (int i = 0; i < tabs.getTabCount(); i++) {
      var bounds = tabs.getBoundsAt(i);
      assertTrue(bounds.width > 0);
      assertTrue(bounds.x >= 0, tabs.getTitleAt(i) + ": " + bounds);
      assertTrue(bounds.x + bounds.width <= tabs.getWidth(), tabs.getTitleAt(i) + ": " + bounds);
      assertTrue(bounds.y >= 0 && bounds.y + bounds.height <= tabs.getHeight());
    }
  }

  @Test
  void siteAndBothCenterPanesStayUsableAtMinimumWidthInEveryTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var root = Path.of(System.getProperty("studio.root", "."));
      for (var theme : Theme.values()) {
        StudioTheme.install(theme);
        var view = new WorkspaceView(DemoSite.open(root.resolve("demo/sites/neotrains-east")));
        try {
          for (int width : List.of(960, 1440)) {
            layoutWorkspace(view, width, 900);
            var editor = findType(view, EditorPanel.class);
            var preview = findType(view, View3dPane.class);
            assertTrue(
                editor.getWidth() >= 200,
                theme + " at " + width + ": editor width=" + editor.getWidth());
            assertTrue(
                preview.getWidth() >= 200,
                theme + " at " + width + ": preview width=" + preview.getWidth());
            if (PaneLayout.stacked(width, 0, false))
              assertEquals(editor.getWidth(), preview.getWidth());
            else
              assertTrue(
                  DockAreaTest.boundsIn(editor, view).x < DockAreaTest.boundsIn(preview, view).x);
            assertEquals(
                !PaneLayout.compact(width, PaneLayout.defaultNavigationWidth(width), 0, false),
                view.dockHost().isOpen("site"));
          }
        } finally {
          view.dispose();
        }
      }
    });
  }

  @Test
  void previewSharesCentreAndInspectorHasFullHeight() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var registry = registry(new ToolWindow("site", "Site", "folder"));
      var area = new DockArea(registry, new FakeContext());
      try {
        for (int width : List.of(960, 1440)) {
          area.setSize(width, 800);
          layoutTree(area);
          var preview = registry.find("view3d").component();
          var editor = registry.find("editor").component();
          var tools = registry.find("inspector").component();
          var source = boundsIn(editor, area);
          var drawing = boundsIn(preview, area);
          var properties = boundsIn(tools, area);
          assertTrue(drawing.getMaxX() <= properties.x);
          assertTrue(boundsIn(tools.getParent(), area).y <= source.y);
          assertTrue(properties.getMaxY() >= drawing.getMaxY());
          if (PaneLayout.stacked(width, DockOverlay.px("dock-properties-width"), false)) {
            assertEquals(source.x, drawing.x);
            assertTrue(source.getMaxY() <= drawing.y);
          } else {
            assertTrue(source.getMaxX() <= drawing.x);
            assertEquals(source.y, drawing.y);
          }
          assertFalse(area.isOpen("run"));
          assertEquals(
              "Run", registry.find("run").component().getAccessibleContext().getAccessibleName());
          var right = (JTabbedPane) registry.find("inspector").component().getParent();
          assertEquals(JTabbedPane.SCROLL_TAB_LAYOUT, right.getTabLayoutPolicy());
          assertEquals(List.of("Inspector", "Review", "Agent", "Annotations"), tabTitles(right));
          assertEquals(0, right.getSelectedIndex());
          assertTabNames(right);
        }
        area.showPane("agent");
        area.showPane("run");
        assertTrue(area.isOpen("run"));
        assertTrue(registry.find("run").component().getParent().isVisible());
        area.resetLayout();
        assertTrue(registry.find("inspector").component().isVisible());
        assertFalse(area.isOpen("run"));
      } finally {
        area.dispose();
      }
    });
  }

  private static List<String> tabTitles(JTabbedPane tabs) {
    return IntStream.range(0, tabs.getTabCount()).mapToObj(tabs::getTitleAt).toList();
  }

  public static void assertTabNames(JTabbedPane tabs) {
    assertEquals("Workspace panes", tabs.getAccessibleContext().getAccessibleName());
    for (int i = 0; i < tabs.getTabCount(); i++) {
      assertEquals(
          tabs.getTitleAt(i),
          tabs.getAccessibleContext()
              .getAccessibleChild(i)
              .getAccessibleContext()
              .getAccessibleName());
    }
  }

  /// The pair is fitted to the room it has, so the room the Site pane gives up and takes back has
  /// to be handed on. Without that the editor came back narrower than it left.
  @Test
  void hidingAndShowingSiteGivesTheEditorItsWidthBack() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = area(new FakeContext(), new ToolWindow("site", "Site", "folder"));
      area.setSize(1440, 900);
      layoutTree(area);
      var editor = find(area, "Editor");
      int before = editor.getWidth();
      area.toggleLeft();
      layoutTree(area);
      assertTrue(editor.getWidth() >= before, "the editor does not shrink when Site hides");
      area.toggleLeft();
      layoutTree(area);
      assertEquals(before, editor.getWidth(), 2, "the editor is as wide as before");
    });
  }

  @Test
  void resetRestoresInitialVisibilityAfterCollapseAndExpansion() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var site = new ToolWindow("site", "Site", "folder");
      var area = area(new FakeContext(), site);
      area.setSize(1200, 800);
      area.doLayout();
      area.toggleLeft();
      area.toggleBottom();
      area.resetLayout();

      assertTrue(site.isVisible());
      assertTrue(find(area, "Editor").isVisible());
      assertTrue(find(area, "3D view").isVisible());
      assertFalse(area.bottomExpanded());
    });
  }

  @Test
  void revealingPreviewRestoresItsColumnFromExpandedFindings() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = area(new FakeContext(), new ToolWindow("site", "Site", "folder"));
      area.setSize(1200, 800);
      area.doLayout();
      assertTrue(area.toggleBottom());
      area.revealPreview();
      assertFalse(area.bottomExpanded());
      assertTrue(find(area, "Editor").isVisible());
      var preview = find(area, "3D view");
      assertTrue(preview.isVisible());
      assertTrue(preview.getParent().isVisible());
    });
  }

  @Test
  void resizeKeepsEditorUsableAndRestoresDraggedShare() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = area(new FakeContext(), new ToolWindow("site", "Site", "folder"));
      resize(area, 1440);
      var split = widthSplit(find(area, "Editor"));
      int initial = split.getDividerLocation();
      assertTrue(find(area, "Inspector").getWidth() >= 300);
      resize(area, 960);
      assertTrue(
          find(area, "Editor").getWidth() >= 200,
          "Editor width="
              + find(area, "Editor").getWidth()
              + " center divider="
              + split.getDividerLocation());
      resize(area, 1440);
      assertTrue(Math.abs(initial - split.getDividerLocation()) <= 1);

      int dragged = initial + 40;
      split.setDividerLocation(dragged);
      resize(area, 960);
      assertTrue(find(area, "Editor").getWidth() >= 200);
      resize(area, 1440);
      assertTrue(Math.abs(dragged - split.getDividerLocation()) <= 1);
      area.toggleBottom();
      area.revealPreview();
      assertTrue(Math.abs(dragged - split.getDividerLocation()) <= 1);
      area.resetLayout();
      assertTrue(Math.abs(initial - split.getDividerLocation()) <= 1);
    });
  }

  @Test
  void keyboardResizeKeepsThePreviewSplitAcrossStackingAndEscapeRestoresIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new FakeContext();
      var area = area(context, new ToolWindow("site", "Site", "folder"));
      try {
        resize(area, 1440);
        var split = ancestorSplit(find(area, "Editor"), JSplitPane.HORIZONTAL_SPLIT);
        assertTrue(SwingUtilities.isDescendingFrom(find(area, "3D view"), split));
        int initial = split.getDividerLocation();
        resizePreviewByKeyboard(area, split, KeyEvent.VK_ENTER);
        int kept = split.getDividerLocation();
        assertEquals(initial - StudioTheme.px("divider-key-step"), kept);

        resize(area, 700);
        assertEquals(JSplitPane.VERTICAL_SPLIT, split.getOrientation());
        resize(area, 1440);
        assertEquals(JSplitPane.HORIZONTAL_SPLIT, split.getOrientation());
        assertEquals(kept, split.getDividerLocation(), 1);

        int beforeCancel = split.getDividerLocation();
        resizePreviewByKeyboard(area, split, KeyEvent.VK_ESCAPE);
        assertEquals(beforeCancel, split.getDividerLocation());
        resize(area, 700);
        resize(area, 1440);
        assertEquals(beforeCancel, split.getDividerLocation(), 1);
      } finally {
        area.dispose();
        context.siteActions().close();
      }
    });
  }

  /// Swing lays a split out on its own, being its own validate root, and squeezes the right column
  /// where there is no room. That is not the width the builder chose for it.
  @Test
  void aSqueezedRightColumnIsNotRecorded() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new FakeContext();
      var area = area(context, new ToolWindow("site", "Site", "folder"));
      try {
        var defaults = area.sizes();
        var chosen =
            new PaneLayout.Sizes(defaults.left(), 600, defaults.editor(), defaults.bottom());
        area.sizes(chosen);
        area.setSize(1900, 700);
        layoutTree(area);
        paint(area);
        var column = find(area, "Inspector");
        var split = ancestorSplit(column, JSplitPane.HORIZONTAL_SPLIT);
        squeeze(split, split.getRightComponent(), chosen.right());
        area.setSize(1800, 700);
        layoutTree(area);
        assertEquals(chosen.right(), area.sizes().right(), "after a resize");
        paint(area);
        squeeze(split, split.getRightComponent(), chosen.right());
        focused(column, () -> area.togglePane("inspector"));
        assertFalse(split.getRightComponent().isVisible(), "closed");
        assertEquals(chosen.right(), area.sizes().right(), "after closing the column");
      } finally {
        area.dispose();
        context.siteActions().close();
      }
    });
  }

  @Test
  void aSqueezedSiteColumnIsNotRecorded() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new FakeContext();
      var area = area(context, new ToolWindow("site", "Site", "folder"));
      try {
        var defaults = area.sizes();
        var chosen =
            new PaneLayout.Sizes(500, defaults.right(), defaults.editor(), defaults.bottom());
        area.sizes(chosen);
        area.setSize(1900, 700);
        layoutTree(area);
        paint(area);
        var split = ancestorSplit(find(area, "Site"), JSplitPane.HORIZONTAL_SPLIT);
        squeeze(split, split.getLeftComponent(), chosen.left());
        area.toggleLeft();
        assertEquals(chosen.left(), area.sizes().left(), "after closing the column");
        area.toggleLeft();
        layoutTree(area);
        paint(area);
        squeeze(split, split.getLeftComponent(), chosen.left());
        area.setSize(900, 700);
        layoutTree(area);
        assertEquals(chosen.left(), area.sizes().left(), "after the window narrows");
      } finally {
        area.dispose();
        context.siteActions().close();
      }
    });
  }

  @Test
  void layingTheWindowOutChoosesNothing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new FakeContext();
      var area = area(context, new ToolWindow("site", "Site", "folder"));
      try {
        var defaults = area.sizes();
        // The bottom region's share of this height is no whole number of pixels.
        area.setSize(1900, 701);
        layoutTree(area);
        paint(area);
        area.focusPane("run");
        layoutTree(area);
        paint(area);
        for (int width : List.of(900, 1900)) {
          area.setSize(width, 701);
          layoutTree(area);
          paint(area);
        }
        assertEquals(Set.of(), area.chosenSizes());
        assertEquals(defaults, area.sizes());
      } finally {
        area.dispose();
        context.siteActions().close();
      }
    });
  }

  @Test
  void aDragOfEachDividerChoosesItsOwnSize() throws Exception {
    for (var size : PaneLayout.Size.values())
      inEveryRegion((area, context) -> {
        var before = area.sizes();
        var split = divider(area, size);
        dragDivider(split, toward(size), false);
        layoutTree(area);
        pointer(split, MouseEvent.MOUSE_RELEASED, 0);
        assertOnly(size, split, before, area);
      });
  }

  @Test
  void aKeptStepOfEachDividerChoosesItsOwnSize() throws Exception {
    for (var size : PaneLayout.Size.values())
      inEveryRegion((area, context) -> {
        var before = area.sizes();
        var split = divider(area, size);
        var mode = PaneResize.start(area, text -> {}, () -> {});
        step(area, mode, split, size);
        key(area, mode, KeyEvent.VK_ENTER);
        assertOnly(size, split, before, area);
      });
  }

  /// A step on one divider changes the room of those inside it, which keeps the share or width each
  /// was given.
  @Test
  void stepsOnEveryDividerAreAllKeptOrAllPutBack() throws Exception {
    var order =
        List.of(
            PaneLayout.Size.EDITOR,
            PaneLayout.Size.RIGHT,
            PaneLayout.Size.BOTTOM,
            PaneLayout.Size.LEFT);
    for (int end : List.of(KeyEvent.VK_ENTER, KeyEvent.VK_ESCAPE))
      inEveryRegion((area, context) -> {
        var before = area.sizes();
        var at = order.stream().map(size -> divider(area, size).getDividerLocation()).toList();
        var mode = PaneResize.start(area, text -> {}, () -> {});
        var given = new EnumMap<PaneLayout.Size, Double>(PaneLayout.Size.class);
        for (var size : order) {
          var split = divider(area, size);
          step(area, mode, split, size);
          given.put(size, givenBy(split, size));
        }
        for (var size : order)
          assertEquals(
              given.get(size),
              givenBy(divider(area, size), size),
              size == PaneLayout.Size.EDITOR ? .02 : size == PaneLayout.Size.BOTTOM ? .002 : 1,
              size + " stays where it was stepped while the others move");
        key(area, mode, end);
        paint(area);
        layoutTree(area);
        if (end == KeyEvent.VK_ESCAPE) {
          assertEquals(before, area.sizes());
          assertEquals(Set.of(), area.chosenSizes());
          assertEquals(
              at,
              order.stream().map(size -> divider(area, size).getDividerLocation()).toList(),
              "put back");
          return;
        }
        assertEquals(EnumSet.allOf(PaneLayout.Size.class), area.chosenSizes());
        for (var size : order) {
          assertEquals(given.get(size), sizeOf(area.sizes(), size), 1e-9, "kept " + size);
          assertEquals(
              given.get(size),
              givenBy(divider(area, size), size),
              tolerance(size),
              "shows " + size);
        }
      });
  }

  @Test
  void aDragDuringAKeyboardResizeStandsOverTheSteps() throws Exception {
    for (var size : PaneLayout.Size.values())
      inEveryRegion((area, context) -> {
        var split = divider(area, size);
        var mode = PaneResize.start(area, text -> {}, () -> {});
        step(area, mode, split, size);
        dragDivider(split, toward(size), false);
        layoutTree(area);
        pointer(split, MouseEvent.MOUSE_RELEASED, 0);
        double dragged = givenBy(split, size);
        key(area, mode, KeyEvent.VK_ENTER);
        assertEquals(dragged, sizeOf(area.sizes(), size), 1e-9, size.toString());
      });
  }

  /// A step on a divider outside can put a stepped one back on the pixel it started from.
  @Test
  void aStepThatEndsOnTheSamePixelIsStillKept() throws Exception {
    inEveryRegion((area, context) -> {
      var column = divider(area, PaneLayout.Size.RIGHT);
      var site = divider(area, PaneLayout.Size.LEFT);
      int width = area.sizes().right();
      int from = column.getDividerLocation();
      var mode = PaneResize.start(area, text -> {}, () -> {});
      press(area, mode, column, KeyEvent.VK_RIGHT, 1);
      press(area, mode, site, KeyEvent.VK_RIGHT, 2);
      press(area, mode, column, KeyEvent.VK_RIGHT, 1);
      assertEquals(from, column.getDividerLocation(), "back on its pixel");
      key(area, mode, KeyEvent.VK_ENTER);
      assertEquals(width - 2 * StudioTheme.px("divider-key-step"), area.sizes().right());
      assertEquals(Set.of(PaneLayout.Size.LEFT, PaneLayout.Size.RIGHT), area.chosenSizes());
    });
  }

  @Test
  void aStepAfterADragIsKeptThoughItUndoesAnEarlierOne() throws Exception {
    inEveryRegion((area, context) -> {
      var column = divider(area, PaneLayout.Size.RIGHT);
      var mode = PaneResize.start(area, text -> {}, () -> {});
      press(area, mode, column, KeyEvent.VK_RIGHT, 1);
      dragDivider(column, -60, true);
      layoutTree(area);
      int dragged = area.sizes().right();
      press(area, mode, column, KeyEvent.VK_LEFT, 1);
      key(area, mode, KeyEvent.VK_ENTER);
      assertEquals(dragged + StudioTheme.px("divider-key-step"), area.sizes().right());
    });
  }

  @Test
  void aDragBroughtBackChoosesNothing() throws Exception {
    for (var size : PaneLayout.Size.values())
      inEveryRegion((area, context) -> {
        var before = area.sizes();
        var split = divider(area, size);
        boolean across = split.getOrientation() == JSplitPane.HORIZONTAL_SPLIT;
        var grip = ((BasicSplitPaneUI) split.getUI()).getDivider();
        int from = across ? grip.getX() : grip.getY();
        pointer(split, MouseEvent.MOUSE_PRESSED, 0);
        pointer(split, MouseEvent.MOUSE_DRAGGED, toward(size));
        layoutTree(area);
        int moved = (across ? grip.getX() : grip.getY()) - from;
        assertNotEquals(0, moved, size.toString());
        pointer(split, MouseEvent.MOUSE_DRAGGED, -moved);
        layoutTree(area);
        pointer(split, MouseEvent.MOUSE_RELEASED, 0);
        assertEquals(before, area.sizes(), size.toString());
        assertEquals(Set.of(), area.chosenSizes(), "after the " + size + " divider");
      });
  }

  /// The drawer's full height hides the editor and preview, so restoring it has to place them.
  @Test
  void expandingAndRestoringTheDrawerLeavesThePairInPlace() throws Exception {
    for (var meanwhile : List.of("nothing", "wider", "lower", "right column"))
      inEveryRegion((area, context) -> {
        var pair = divider(area, PaneLayout.Size.EDITOR);
        var fresh = area.sizes();
        area.sizes(new PaneLayout.Sizes(fresh.left(), 420, .25, fresh.bottom()));
        area.setSize(1000, 900);
        layoutTree(area);
        paint(area);
        layoutTree(area);
        int before = pair.getDividerLocation();
        area.toggleBottom();
        layoutTree(area);
        paint(area);
        if (meanwhile.equals("wider")) area.setSize(1100, 900);
        if (meanwhile.equals("lower")) area.setSize(1000, 700);
        if (meanwhile.equals("right column")) {
          var sizes = area.sizes();
          area.sizes(new PaneLayout.Sizes(sizes.left(), 320, sizes.editor(), sizes.bottom()));
        }
        layoutTree(area);
        area.toggleBottom();
        layoutTree(area);
        if (meanwhile.equals("nothing")) assertEquals(before, pair.getDividerLocation());
        assertPlaced(area, pair, meanwhile);
      });
  }

  /// A narrower right column gives the pair room to stand side by side.
  @Test
  void aDragThatChangesHowThePairStandsPlacesItAgain() throws Exception {
    inEveryRegion((area, context) -> {
      var pair = divider(area, PaneLayout.Size.EDITOR);
      var column = divider(area, PaneLayout.Size.RIGHT);
      var fresh = area.sizes();
      area.sizes(new PaneLayout.Sizes(fresh.left(), 420, .25, fresh.bottom()));
      area.setSize(1050, 900);
      layoutTree(area);
      paint(area);
      layoutTree(area);
      int orientation = pair.getOrientation();
      dragDivider(column, 60, true);
      layoutTree(area);
      assertNotEquals(orientation, pair.getOrientation(), "stacked or unstacked");
      assertPlaced(area, pair, "after the drag");
    });
  }

  /// Fails unless the pair stands where placing every divider afresh puts it.
  private static void assertPlaced(DockArea area, JSplitPane pair, String what) {
    int at = pair.getDividerLocation();
    area.sizes(area.sizes());
    layoutTree(area);
    assertEquals(pair.getDividerLocation(), at, what);
  }

  private static void press(DockArea area, PaneResize mode, JSplitPane split, int code, int times) {
    for (int i = 0; i < 8 && mode.current() != split; i++) key(area, mode, KeyEvent.VK_TAB);
    assertSame(split, mode.current());
    for (int i = 0; i < times; i++) key(area, mode, code);
  }

  /// Stepped far from where it started, so that sharing new room out by its old weight would show.
  @Test
  void aSteppedPairKeepsItsShareWhileTheRoomBesideItChanges() throws Exception {
    inEveryRegion((area, context) -> {
      var fresh = area.sizes();
      area.sizes(new PaneLayout.Sizes(fresh.left(), fresh.right(), .75, fresh.bottom()));
      layoutTree(area);
      var pair = divider(area, PaneLayout.Size.EDITOR);
      var site = divider(area, PaneLayout.Size.LEFT);
      var mode = PaneResize.start(area, text -> {}, () -> {});
      for (int i = 0; i < 8 && mode.current() != pair; i++) key(area, mode, KeyEvent.VK_TAB);
      for (int i = 0; i < 24; i++) key(area, mode, KeyEvent.VK_LEFT);
      double given = givenBy(pair, PaneLayout.Size.EDITOR);
      for (int i = 0; i < 8 && mode.current() != site; i++) key(area, mode, KeyEvent.VK_TAB);
      for (int i = 0; i < 10; i++) key(area, mode, KeyEvent.VK_RIGHT);
      assertEquals(given, givenBy(pair, PaneLayout.Size.EDITOR), .012);
      // A mode left running would take the keys of a later test.
      key(area, mode, KeyEvent.VK_ESCAPE);
    });
  }

  /// A divider that another's step moved is put back without becoming a choice.
  @Test
  void aStepPutBackChoosesNothing() throws Exception {
    for (var size : PaneLayout.Size.values())
      inEveryRegion((area, context) -> {
        // A remembered share, which follows the room the pair has.
        var fresh = area.sizes();
        area.sizes(new PaneLayout.Sizes(fresh.left(), fresh.right(), .6, fresh.bottom()));
        layoutTree(area);
        var before = area.sizes();
        var mode = PaneResize.start(area, text -> {}, () -> {});
        step(area, mode, divider(area, size), size);
        key(area, mode, KeyEvent.VK_ESCAPE);
        assertEquals(before, area.sizes(), size.toString());
        assertEquals(Set.of(), area.chosenSizes(), "after the " + size + " divider");
      });
  }

  /// Once painted, Swing's first layout after a size change moves the divider by its own rule, from
  /// where a narrow window's limit held it.
  @Test
  void aPaintedPairStandsAtItsShareAfterAResize() throws Exception {
    inEveryRegion((area, context) -> {
      var chosen = area.sizes();
      area.sizes(new PaneLayout.Sizes(chosen.left(), chosen.right(), .7, chosen.bottom()));
      for (int width : List.of(1900, 1400, 1700, 2100)) {
        area.setSize(width, 900);
        layoutTree(area);
        paint(area);
        var pair = divider(area, PaneLayout.Size.EDITOR);
        if (width != 1400)
          assertEquals(.7, givenBy(pair, PaneLayout.Size.EDITOR), .002, "at " + width);
      }
    });
  }

  @Test
  void aColumnThatComesBackHasItsWidthAtOnce() throws Exception {
    inEveryRegion((area, context) -> {
      var column = find(area, "Inspector");
      var slot = divider(area, PaneLayout.Size.RIGHT).getRightComponent();
      int width = slot.getWidth();
      focused(column, () -> area.togglePane("inspector"));
      layoutTree(area);
      paint(area);
      assertFalse(slot.isVisible(), "closed");
      area.showPane("inspector");
      layoutTree(area);
      assertEquals(width, slot.getWidth(), "shown again in the same window");
    });
  }

  @Test
  void resettingAnExpandedDrawerShowsTheEditorAndPreview() throws Exception {
    inEveryRegion((area, context) -> {
      area.toggleBottom();
      layoutTree(area);
      area.resetLayout();
      layoutTree(area);
      for (var name : List.of("Editor", "3D view")) {
        for (var part = find(area, name); part != area; part = part.getParent())
          assertTrue(part.isVisible(), name + " in " + part.getClass().getSimpleName());
        assertTrue(find(area, name).getHeight() > 0, name);
      }
    });
  }

  /// The pair is limited here, so the room the Site divider gives it is not shared out as Swing
  /// would, and the right column squeezed by a wide Site column comes back.
  @Test
  void aMovedDividerFitsTheSplitsInsideIt() throws Exception {
    inEveryRegion((area, context) -> {
      var defaults = area.sizes();
      area.sizes(new PaneLayout.Sizes(defaults.left(), 340, .7, defaults.bottom()));
      area.setSize(1300, 900);
      layoutTree(area);
      paint(area);
      var site = divider(area, PaneLayout.Size.LEFT);
      var pair = divider(area, PaneLayout.Size.EDITOR);
      int start = site.getDividerLocation();
      for (int at : List.of(start - 60, start + 30, start)) {
        site.setDividerLocation(at);
        layoutTree(site);
        int placed = pair.getDividerLocation();
        // Placing the whole window again moves nothing when the move already did it.
        area.sizes(area.sizes());
        layoutTree(area);
        assertEquals(pair.getDividerLocation(), placed, 1, "pair with the Site column at " + at);
      }
      var right = divider(area, PaneLayout.Size.RIGHT);
      assertEquals(340, right.getRightComponent().getWidth(), "right column");
      site.setDividerLocation(start + 900);
      layoutTree(site);
      assertTrue(right.getRightComponent().getWidth() < 340, "squeezed");
      site.setDividerLocation(start);
      layoutTree(site);
      assertEquals(340, right.getRightComponent().getWidth(), "right column let go");
    });
  }

  @Test
  void aPanesMinimumWidensTheSiteColumnWithoutChoosingItsWidth() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new FakeContext();
      var panes = inspectorInTheTaskSlot(registry(new ToolWindow("site", "Site", "folder")));
      var area = new DockArea(panes, context);
      try {
        var defaults = area.sizes();
        area.sizes(new PaneLayout.Sizes(240, defaults.right(), .5, defaults.bottom()));
        area.setSize(1900, 900);
        layoutTree(area);
        paint(area);
        var split = ancestorSplit(find(area, "Site"), JSplitPane.HORIZONTAL_SPLIT);
        int minimum = PaneLayout.taskMinimum("inspector");
        for (int round = 0; round < 2; round++) {
          area.showPane("inspector");
          layoutTree(area);
          assertEquals(minimum, split.getDividerLocation(), "the Inspector's minimum");
          dragDivider(split, -100, false);
          assertEquals(minimum, split.getDividerLocation(), "the drag stops at the minimum");
          layoutTree(area);
          pointer(split, MouseEvent.MOUSE_RELEASED, 0);
          assertEquals(240, area.sizes().left(), "not chosen");
          area.showPane("site");
          layoutTree(area);
          assertEquals(240, split.getDividerLocation(), "the Site pane has its own width");
          assertEquals(240, area.sizes().left());
        }
        assertEquals(Set.of(), area.chosenSizes());
      } finally {
        area.dispose();
        context.siteActions().close();
      }
    });
  }

  /// Every region shown, painted, in a window with room for all of them.
  private static void inEveryRegion(BiConsumer<DockArea, FakeContext> test) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new FakeContext();
      var area = area(context, new ToolWindow("site", "Site", "folder"));
      try {
        area.setSize(1900, 900);
        layoutTree(area);
        area.showPane("run");
        layoutTree(area);
        paint(area);
        layoutTree(area);
        test.accept(area, context);
      } finally {
        area.dispose();
        context.siteActions().close();
      }
    });
  }

  public static JSplitPane divider(DockArea area, PaneLayout.Size size) {
    return switch (size) {
      case LEFT -> ancestorSplit(find(area, "Site"), JSplitPane.HORIZONTAL_SPLIT);
      case EDITOR -> ancestorSplit(find(area, "Editor"), JSplitPane.HORIZONTAL_SPLIT);
      case RIGHT -> ancestorSplit(find(area, "Inspector"), JSplitPane.HORIZONTAL_SPLIT);
      case BOTTOM -> ancestorSplit(find(area, "Run"), JSplitPane.VERTICAL_SPLIT);
    };
  }

  /// How far a test moves a divider, away from its default place and clear of every limit.
  private static int toward(PaneLayout.Size size) {
    return size == PaneLayout.Size.LEFT ? 60 : -60;
  }

  private static void step(DockArea area, PaneResize mode, JSplitPane split, PaneLayout.Size size) {
    for (int i = 0; i < 8 && mode.current() != split; i++) key(area, mode, KeyEvent.VK_TAB);
    assertSame(split, mode.current());
    boolean across = split.getOrientation() == JSplitPane.HORIZONTAL_SPLIT;
    int forward = across ? KeyEvent.VK_RIGHT : KeyEvent.VK_DOWN;
    int back = across ? KeyEvent.VK_LEFT : KeyEvent.VK_UP;
    for (int i = 0; i < 3; i++) key(area, mode, toward(size) > 0 ? forward : back);
  }

  private static void key(DockArea area, PaneResize mode, int code) {
    mode.dispatchKeyEvent(
        new KeyEvent(area, KeyEvent.KEY_PRESSED, 0, 0, code, KeyEvent.CHAR_UNDEFINED));
    layoutTree(area);
  }

  private static void assertOnly(
      PaneLayout.Size size, JSplitPane split, PaneLayout.Sizes before, DockArea area) {
    assertEquals(Set.of(size), area.chosenSizes(), "chosen by the " + size + " divider");
    assertNotEquals(sizeOf(before, size), sizeOf(area.sizes(), size), "moved " + size);
    for (var other : PaneLayout.Size.values())
      assertEquals(
          other == size ? givenBy(split, size) : sizeOf(before, other),
          sizeOf(area.sizes(), other),
          1e-9,
          other + " after the " + size + " divider");
  }

  /// The number of the divider a keyboard resize says it moves, counted from one.
  public static int resizing(Container root) {
    for (var child : root.getComponents()) {
      if (child instanceof JLabel label && label.getText().contains("divider ")) {
        var after = label.getText().split("divider ", 2)[1];
        return Integer.parseInt(after.substring(0, after.indexOf(' ')));
      }
      if (child instanceof Container container && resizing(container) > 0)
        return resizing(container);
    }
    return 0;
  }

  /// The size a divider gives where it stands.
  public static double givenBy(JSplitPane split, PaneLayout.Size size) {
    int extent =
        (split.getOrientation() == JSplitPane.HORIZONTAL_SPLIT
                ? split.getWidth()
                : split.getHeight())
            - split.getDividerSize();
    int at = split.getDividerLocation();
    return switch (size) {
      case LEFT -> at;
      case RIGHT -> extent - at;
      case EDITOR -> at / (double) extent;
      case BOTTOM -> 1 - at / (double) extent;
    };
  }

  public static double sizeOf(PaneLayout.Sizes sizes, PaneLayout.Size size) {
    return switch (size) {
      case LEFT -> sizes.left();
      case RIGHT -> sizes.right();
      case EDITOR -> sizes.editor();
      case BOTTOM -> sizes.bottom();
    };
  }

  private static double tolerance(PaneLayout.Size size) {
    return size == PaneLayout.Size.LEFT || size == PaneLayout.Size.RIGHT ? 1 : .002;
  }

  /// A drag of the divider `by` pixels along its axis, with each event where the pointer would be
  /// whether or not the divider has been laid out where the last one put it.
  public static void dragDivider(JSplitPane split, int by, boolean release) {
    var divider = ((BasicSplitPaneUI) split.getUI()).getDivider();
    boolean across = split.getOrientation() == JSplitPane.HORIZONTAL_SPLIT;
    int from = across ? divider.getX() : divider.getY();
    pointer(split, MouseEvent.MOUSE_PRESSED, 0);
    pointer(split, MouseEvent.MOUSE_DRAGGED, by);
    int moved = (across ? divider.getX() : divider.getY()) - from;
    if (release) pointer(split, MouseEvent.MOUSE_RELEASED, by - moved);
  }

  /// A pointer event `at` pixels along the axis from where a press takes the divider.
  public static void pointer(JSplitPane split, int id, int at) {
    var divider = ((BasicSplitPaneUI) split.getUI()).getDivider();
    boolean across = split.getOrientation() == JSplitPane.HORIZONTAL_SPLIT;
    divider.dispatchEvent(
        new MouseEvent(
            divider,
            id,
            System.currentTimeMillis(),
            InputEvent.BUTTON1_DOWN_MASK,
            across ? 3 + at : 50,
            across ? 50 : 3 + at,
            1,
            false,
            MouseEvent.BUTTON1));
  }

  /// The registry with the Inspector sharing the Site's slot, as a narrow window has it.
  public static PaneRegistry inspectorInTheTaskSlot(PaneRegistry panes) {
    var inspector = panes.find("inspector");
    panes.remove("inspector");
    panes.register(
        new PaneSpec(
            inspector.id(),
            inspector.title(),
            inspector.icon(),
            PaneRegion.LEFT,
            1,
            inspector.closable(),
            inspector.floatable(),
            inspector.viewAction(),
            inspector.component()));
    return panes;
  }

  private static void squeeze(JSplitPane split, Component column, int width) {
    split.setSize(width + 100, split.getHeight());
    layoutTree(split);
    assertTrue(column.getWidth() < width, "squeezed to " + column.getWidth());
  }

  /// A headless window gives no focus, and a pane's toggle closes it only when it has it.
  private static void focused(Component owner, Runnable action) {
    KeyboardFocusManager.setCurrentKeyboardFocusManager(
        new DefaultKeyboardFocusManager() {
          @Override
          public Component getFocusOwner() {
            return owner;
          }
        });
    try {
      action.run();
    } finally {
      KeyboardFocusManager.setCurrentKeyboardFocusManager(null);
    }
  }

  /// Moving a divider lays out the splits inside it, and those writes choose nothing. They only
  /// happen once a split has been painted.
  @Test
  void movingOneDividerRecordsNoOther() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new FakeContext();
      var area = area(context, new ToolWindow("site", "Site", "folder"));
      try {
        var defaults = area.sizes();
        var chosen = new PaneLayout.Sizes(defaults.left(), 340, .7, defaults.bottom());
        area.sizes(chosen);
        area.setSize(1300, 700);
        layoutTree(area);
        paint(area);
        var pair = ancestorSplit(find(area, "Editor"), JSplitPane.HORIZONTAL_SPLIT);
        var site = PaneResize.dividers(area).getFirst();
        int pairAt = pair.getDividerLocation();
        int columnWidth = find(area, "Inspector").getWidth();
        for (int finish : List.of(KeyEvent.VK_ESCAPE, KeyEvent.VK_ENTER)) {
          var mode = PaneResize.start(area, ignored -> {}, () -> {});
          for (int i = 0; i < 8 && mode.current() != site; i++)
            pressResizeKey(mode, area, KeyEvent.VK_TAB);
          assertSame(site, mode.current());
          for (int i = 0; i < 60; i++) pressResizeKey(mode, area, KeyEvent.VK_RIGHT);
          paint(area);
          pressResizeKey(mode, area, finish);
          paint(area);
          assertEquals(chosen.editor(), area.sizes().editor(), "editor share");
          assertEquals(chosen.right(), area.sizes().right(), "right column");
          assertEquals(chosen.bottom(), area.sizes().bottom(), "drawer share");
          if (finish == KeyEvent.VK_ESCAPE) {
            assertEquals(pairAt, pair.getDividerLocation(), 1, "the pair is put back");
            assertEquals(columnWidth, find(area, "Inspector").getWidth(), 1, "and the column");
          }
        }
      } finally {
        area.dispose();
        context.siteActions().close();
      }
    });
  }

  public static void paint(DockArea area) {
    var image = new BufferedImage(area.getWidth(), area.getHeight(), BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    try {
      area.paint(graphics);
    } finally {
      graphics.dispose();
    }
    layoutTree(area);
  }

  private static void resizePreviewByKeyboard(DockArea area, JSplitPane split, int finishKey) {
    var mode = PaneResize.start(area, ignored -> {}, () -> {});
    assertNotNull(mode);
    try {
      int dividers = PaneResize.dividers(area).size();
      for (int i = 0; i < dividers && mode.current() != split; i++)
        pressResizeKey(mode, area, KeyEvent.VK_TAB);
      assertSame(split, mode.current());
      int before = split.getDividerLocation();
      pressResizeKey(mode, area, KeyEvent.VK_LEFT);
      assertTrue(split.getDividerLocation() < before);
      pressResizeKey(mode, area, finishKey);
      assertFalse(mode.active());
    } finally {
      mode.finish(false);
    }
  }

  private static void pressResizeKey(PaneResize mode, DockArea area, int code) {
    assertTrue(
        mode.dispatchKeyEvent(
            new KeyEvent(area, KeyEvent.KEY_PRESSED, 0, 0, code, KeyEvent.CHAR_UNDEFINED)));
    layoutTree(area);
  }

  @Test
  void paintedWorkspaceKeepsEditorUsableAndRestoresDraggedShare() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var root = Path.of(System.getProperty("studio.root", "."));
      var view = new WorkspaceView(DemoSite.open(root.resolve("demo/sites/neotrains-east")));
      try {
        layoutWorkspace(view, 1440, 900);
        paintWorkspace(view);
        var editor = find(view, "editor");
        // The editor and preview divider: nothing is pinned on the right by default.
        var split = ancestorSplit(editor, JSplitPane.HORIZONTAL_SPLIT);
        int dragged = split.getDividerLocation() + 40;
        split.setDividerLocation(dragged);
        layoutTree(view);
        paintWorkspace(view);

        layoutWorkspace(view, 960, 640);
        assertTrue(editor.getWidth() >= 200, "Editor width: " + editor.getWidth());
        layoutWorkspace(view, 1440, 900);
        assertTrue(
            Math.abs(dragged - split.getDividerLocation()) <= 1,
            "Center divider: " + split.getDividerLocation());
      } finally {
        view.dispose();
      }
    });
  }

  @Test
  void resizedWorkspaceKeepsActualEditorViewportUsableInEveryTheme() throws Exception {
    var root = Files.createTempDirectory("studio-dock-resize-");
    Files.writeString(root.resolve("site.ae"), "site = {}\n");
    for (Theme theme : Theme.values()) {
      var view = new WorkspaceView[1];
      var opened = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        view[0] = new WorkspaceView(DemoSite.openLocal(root));
        var editor = findType(view[0], EditorPanel.class);
        editor.onStateChanged(() -> {
          if (Path.of("site.ae").equals(editor.currentFile())) opened.countDown();
        });
        editor.open(Path.of("site.ae"));
      });
      try {
        assertTrue(opened.await(5, TimeUnit.SECONDS));
        SwingUtilities.invokeAndWait(() -> {
          layoutWorkspace(view[0], 1440, 900);
          paintWorkspace(view[0]);
          layoutWorkspace(view[0], 960, 640);
          paintWorkspace(view[0]);
          layoutTree(view[0]);
          var text = findType(view[0], RSyntaxTextArea.class);
          var viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, text);
          assertTrue(
              viewport.getHeight() >= 4 * StudioTheme.px("row-height"),
              theme + " editor viewport height: " + viewport.getHeight());
          assertFalse(view[0].dockHost().isOpen("run"));
          var image = new BufferedImage(960, 640, BufferedImage.TYPE_INT_ARGB);
          var graphics = image.createGraphics();
          view[0].paint(graphics);
          graphics.dispose();
          try {
            var path =
                Path.of("build/screenshots/dock-resize-" + theme.name().toLowerCase() + ".png");
            Files.createDirectories(path.getParent());
            ImageIO.write(image, "png", path.toFile());
          } catch (IOException e) {
            throw new UncheckedIOException(e);
          }
        });
      } finally {
        SwingUtilities.invokeAndWait(() -> view[0].dispose());
      }
    }
  }

  private static <T extends Component> T findType(Container root, Class<T> type) {
    for (var child : root.getComponents()) {
      if (type.isInstance(child)) return type.cast(child);
      if (child instanceof Container nested) {
        var result = findTypeOptional(nested, type);
        if (result != null) return result;
      }
    }
    throw new AssertionError("Missing " + type.getSimpleName());
  }

  private static <T extends Component> T findTypeOptional(Container root, Class<T> type) {
    for (var child : root.getComponents()) {
      if (type.isInstance(child)) return type.cast(child);
      if (child instanceof Container nested) {
        var result = findTypeOptional(nested, type);
        if (result != null) return result;
      }
    }
    return null;
  }

  public static Component findNamed(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested) {
        try {
          return findNamed(nested, name);
        } catch (AssertionError ignored) {
          // Continue searching siblings.
        }
      }
    }
    throw new AssertionError("Missing " + name);
  }

  @Test
  void theInspectorIsPinnedOnTheRightOnlyWhereItFitsUnlessTheBuilderChose() throws Exception {
    var root = Files.createTempDirectory("studio-inspector-pin-");
    Files.writeString(root.resolve("site.ae"), "site = {}\n");
    var view = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view[0] = new WorkspaceView(DemoSite.openLocal(root));
    });
    try {
      pinAt(view[0], 1920, 983, true, "a 1920 window has room beside both surfaces");
      pinAt(view[0], 1440, 900, false, "the pin goes before a work surface loses space");
      pinAt(view[0], 1920, 983, true, "and comes back with the room");
      SwingUtilities.invokeAndWait(() -> view[0].pinInspector(false));
      pinAt(view[0], 1920, 983, false, "an explicit unpin is kept");
      pinAt(view[0], 2200, 983, false, "at every width");
      SwingUtilities.invokeAndWait(() -> view[0].pinInspector(true));
      pinAt(view[0], 1440, 900, true, "a chosen pin stays where a task pane still fits");
      placeAt(view[0], 1100, 700, false, "but not where it would squeeze the work");
      SwingUtilities.invokeAndWait(() ->
          assertTrue(
              view[0].isActionSelected("view.pin-inspector"),
              "the menu still shows the choice while the pin waits for room"));
      SwingUtilities.invokeAndWait(() -> {
        var inspector = findType(view[0], ElementInspector.class);
        assertTrue(inspector != null, "the same Inspector moves; no second one is made");
      });
    } finally {
      SwingUtilities.invokeAndWait(view[0]::dispose);
    }
  }

  private static void pinAt(WorkspaceView view, int width, int height, boolean pinned, String why)
      throws Exception {
    placeAt(view, width, height, pinned, why);
    SwingUtilities.invokeAndWait(
        () -> assertEquals(pinned, view.isActionSelected("view.pin-inspector"), why));
  }

  private static void placeAt(WorkspaceView view, int width, int height, boolean pinned, String why)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> layoutWorkspace(view, width, height));
    // The resize arrives as a component event, after the layout.
    SwingUtilities.invokeAndWait(() -> {});
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(pinned, view.inspectorPinned(), why + " (" + width + " wide)");
    });
  }

  private static void layoutWorkspace(WorkspaceView view, int width, int height) {
    view.setSize(width, height);
    layoutTree(view);
    layoutTree(view);
  }

  public static void layoutTree(Container container) {
    container.doLayout();
    for (var child : container.getComponents()) {
      if (child instanceof Container nested) layoutTree(nested);
    }
  }

  private static void paintWorkspace(WorkspaceView view) {
    var image = new BufferedImage(view.getWidth(), view.getHeight(), BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    try {
      view.paint(graphics);
    } finally {
      graphics.dispose();
    }
  }

  private static void resize(DockArea area, int width) {
    area.setSize(width, 640);
    layoutTree(area);
  }

  /// A review moves the preview over the editor and draws Before and after in place of its header;
  /// closing it moves the preview back to the right column. The mode tabs are laid out again on the
  /// way back, through Swing's own validation, and the docking library's hidden tab row of a pane
  /// with its own header leaves them uncovered.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void previewModeTabsStayWholeIntoAndOutOfTheReviewLayout(Theme theme) throws Exception {
    var group = new JTabbedPane[1];
    var preview = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var registry = registry(new ToolWindow("site", "Site", "folder"));
      var old = registry.find("view3d");
      registry.remove("view3d");
      preview[0] = new View3dPane(new TestScene(), text -> {});
      registry.register(
          new PaneSpec(
              old.id(),
              old.title(),
              old.icon(),
              old.region(),
              old.order(),
              old.closable(),
              old.floatable(),
              old.viewAction(),
              preview[0]));
      var area = new DockArea(registry, new FakeContext());
      try {
        // Displayable, so validate() lays out only what Swing marked invalid, as in a window.
        area.addNotify();
        area.setSize(1440, 900);
        area.validate();
        for (boolean review : List.of(false, true, false)) {
          try {
            preview[0].compareReview(
                review ? ReviewPaneTest.demoReview() : null,
                List.of(),
                ReviewMarks.NONE,
                null,
                false);
          } catch (Exception e) {
            throw new AssertionError(e);
          }
          area.validate();
          if (review) continue;
          assertTrue(preview[0].getWidth() < 520, "width " + preview[0].getWidth());
          var modes = preview[0].headerDragArea();
          assertEquals(4, modes.getComponentCount());
          for (var tab : modes.getComponents()) assertUncovered(tab, area);
        }
        area.removeNotify();
      } finally {
        area.dispose();
      }
      // The docking library holds the preview alone in a tab group whose row is hidden.
      group[0] = Tabs.create();
      Tabs.namePages(group[0]);
      group[0].addTab("3D view", preview[0]);
      Tabs.namePages(group[0]);
      Tabs.ownHeader(group[0], true);
    });
    try {
      ReviewScreenshotTest.shoot("preview-after-review", theme, group[0], new Dimension(500, 320));
      SwingUtilities.invokeAndWait(() -> {
        for (var tab : preview[0].headerDragArea().getComponents()) assertUncovered(tab, group[0]);
      });
    } finally {
      SwingUtilities.invokeAndWait(preview[0]::close);
    }
  }

  /// Fails when `target` is hidden, clipped by an ancestor, or under a sibling painted after it.
  public static void assertUncovered(Component target, Component root) {
    assertTrue(target.isVisible(), target + " is hidden");
    var area = new Rectangle(target.getSize());
    for (Component child = target; child != root; child = child.getParent()) {
      var parent = child.getParent();
      assertTrue(parent != null, target + " is outside " + root);
      assertTrue(child.isVisible(), child + " is hidden");
      area.translate(child.getX(), child.getY());
      assertEquals(area, area.intersection(new Rectangle(parent.getSize())), "clipped");
      // Swing paints lower indexes last, over the later ones.
      for (var sibling : parent.getComponents()) {
        if (sibling == child) break;
        assertFalse(
            sibling.isVisible() && sibling.getBounds().intersects(area),
            sibling.getClass().getName() + " at " + sibling.getBounds() + " covers " + target);
      }
    }
  }

  @Test
  void railNeedsTwoLeftPanesAndRevealsTheChosenOne() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new FakeContext();
      var panes = registry(new ToolWindow("site", "Site", "folder"));
      var area = new DockArea(panes, context);
      try {
        resize(area, 1440);
        assertNull(findButton(area, "Site"));
        var extension =
            new PaneSpec(
                "left-extension",
                "Extension",
                "extension",
                PaneRegion.LEFT,
                1,
                true,
                true,
                "view.left-extension",
                new JPanel());
        context
            .siteActions()
            .register(
                SiteActions.SiteAction.of(
                    extension.viewAction(),
                    "View extension",
                    () -> area.focusPane(extension.id())));
        panes.register(extension);
        assertNull(findButton(area, "Search"));
        assertNull(findButton(area, "Agent"));
        button(area, "Extension").doClick();
        var tabs = (JTabbedPane) extension.component().getParent();
        assertSame(extension.component(), tabs.getSelectedComponent());
        button(area, "Site").doClick();
        assertSame(panes.find("site").component(), tabs.getSelectedComponent());
        panes.remove(extension.id());
        assertNull(findButton(area, "Site"));
      } finally {
        area.dispose();
        context.siteActions().close();
      }
    });
  }

  @Test
  void pressingTheRailIconOfWhatIsInFrontHidesItAndReturnsToTheEditor() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new FakeContext();
      var panes = registry(new ToolWindow("site", "Site", "folder"));
      var area = new DockArea(panes, context);
      try {
        resize(area, 1440);
        var extension =
            new PaneSpec(
                "left-extension",
                "Extension",
                "extension",
                PaneRegion.LEFT,
                1,
                true,
                true,
                "view.left-extension",
                new JPanel());
        panes.register(extension);
        assertEquals("site", area.selectedTaskPane());
        button(area, "Site").doClick();
        assertNull(area.selectedTaskPane(), "the second press hides the task slot");
        assertFalse(area.isOpen("site"));
        button(area, "Site").doClick();
        assertEquals("site", area.selectedTaskPane(), "a third press shows it again");

        var run = panes.find("run");
        assertNull(area.selectedDrawerPane());
        area.showPane("run");
        assertEquals("run", area.selectedDrawerPane());
        assertTrue(area.railPressed(run));
        assertNull(area.selectedDrawerPane(), "the drawer closes");
        assertFalse(area.isOpen("run"));
        assertFalse(area.railPressed(run), "a closed drawer is shown by the press instead");
      } finally {
        area.dispose();
        context.siteActions().close();
      }
    });
  }

  private static DockArea area(ActionContext context, ToolWindow site) {
    return new DockArea(registry(site), context);
  }

  /// The default workspace panes, as bare tool windows.
  public static PaneRegistry registry(ToolWindow site) {
    var registry = new PaneRegistry();
    registry.register(
        new PaneSpec("site", "Site", "folder", PaneRegion.LEFT, 0, true, true, "view.site", site));
    registry.register(
        new PaneSpec(
            "view3d",
            "3D view",
            "tree",
            PaneRegion.CENTER,
            0,
            true,
            true,
            "view.3d",
            new ToolWindow("view3d", "3D view", "tree")));
    registry.register(
        new PaneSpec(
            "editor",
            "Editor",
            "design-file",
            PaneRegion.CENTER,
            1,
            false,
            false,
            null,
            new ToolWindow("editor", "Editor", "design-file")));
    registry.register(
        new PaneSpec(
            "run",
            "Run",
            "tree",
            PaneRegion.BOTTOM,
            1,
            true,
            true,
            "view.run",
            new ToolWindow("run", "Run", "tree")));
    registry.register(
        new PaneSpec(
            "inspector",
            "Inspector",
            "inspect",
            PaneRegion.RIGHT,
            0,
            true,
            true,
            "view.inspector",
            new ToolWindow("inspector", "Inspector", "inspect")));
    registry.register(
        new PaneSpec(
            "agent",
            "Agent",
            "agent",
            PaneRegion.RIGHT,
            2,
            true,
            true,
            "view.agent",
            new ToolWindow("agent", "Agent", "agent")));
    for (var entry : List.of("review", "annotations")) {
      var title = entry.equals("review") ? "Review" : "Annotations";
      var icon = entry.equals("review") ? "proposal" : "annotation";
      registry.register(
          new PaneSpec(
              entry,
              title,
              icon,
              PaneRegion.RIGHT,
              entry.equals("review") ? 1 : 3,
              true,
              true,
              "view." + entry,
              new ToolWindow(entry, title, icon)));
    }
    return registry;
  }

  private static JSplitPane ancestorSplit(Component component, int orientation) {
    for (var parent = component.getParent(); parent != null; parent = parent.getParent()) {
      if (parent instanceof JSplitPane split && split.getOrientation() == orientation) return split;
    }
    throw new AssertionError("Missing split");
  }

  private static JSplitPane widthSplit(Component editor) {
    return ancestorSplit(
        ancestorSplit(editor, JSplitPane.VERTICAL_SPLIT), JSplitPane.HORIZONTAL_SPLIT);
  }

  private static JButton button(Container root, String accessibleName) {
    var result = findButton(root, accessibleName);
    if (result == null) throw new AssertionError("Missing button " + accessibleName);
    return result;
  }

  private static JButton findButton(Container root, String accessibleName) {
    for (var component : root.getComponents()) {
      if (component instanceof JButton button
          && accessibleName.equals(button.getAccessibleContext().getAccessibleName())) {
        return button;
      }
      if (component instanceof Container container) {
        var match = findButton(container, accessibleName);
        if (match != null) return match;
      }
    }
    return null;
  }

  private static Component find(Container root, String name) {
    for (var component : root.getComponents()) {
      if (component instanceof ToolWindow window && name.equals(window.getName())) return window;
      if (component instanceof Container container) {
        var match = findOptional(container, name);
        if (match != null) return match;
      }
    }
    throw new AssertionError("Missing tool window " + name);
  }

  private static Component findOptional(Container root, String name) {
    for (var component : root.getComponents()) {
      if (component instanceof ToolWindow window && name.equals(window.getName())) return window;
      if (component instanceof Container container) {
        var match = findOptional(container, name);
        if (match != null) return match;
      }
    }
    return null;
  }

  public static final class FakeContext implements ActionContext {
    private final SiteActions actions = new SiteActions();

    @Override
    public void run(String id) {
      if (actions.has(id)) actions.run(id);
    }

    @Override
    public String commandLine(String id) {
      return null;
    }

    @Override
    public void status(String text) {}

    @Override
    public SiteActions siteActions() {
      return actions;
    }
  }
}
