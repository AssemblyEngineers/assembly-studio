package org.assemblyengine.studio.workspace.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.formdev.flatlaf.FlatClientProperties;
import com.formdev.flatlaf.util.UIScale;
import io.github.andrewauclair.moderndocking.app.Docking;
import io.github.andrewauclair.moderndocking.internal.DisplayPanel;
import io.github.andrewauclair.moderndocking.internal.DockedTabbedPanel;
import io.github.andrewauclair.moderndocking.layouts.DockingSplitPanelNode;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.DockAreaTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DockingHostTest {
  @TempDir Path directory;
  private PaneRegistry registry;
  private DockingHost host;
  private JFrame frame;

  @BeforeEach
  void openHost() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "ModernDocking requires a display");
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      open(DockAreaTest.registry(new ToolWindow("site", "Site", "folder")));
    });
    settle();
  }

  private void open(PaneRegistry panes) {
    create(panes);
    show(1440, 900);
  }

  private void create(PaneRegistry panes) {
    registry = panes;
    host =
        DockingHost.tryCreate(
            registry,
            new ActionContext() {
              public void run(String id) {
                registry.panes().stream()
                    .filter(spec -> id.equals(spec.viewAction()))
                    .findFirst()
                    .ifPresent(spec -> host.focusPane(spec.id()));
              }

              public String commandLine(String id) {
                return null;
              }

              public void status(String text) {}
            });
    assertNotNull(host);
    frame = new JFrame("Docking host test");
    frame.setContentPane(host);
  }

  private void show(int width, int height) {
    frame.setSize(width, height);
    frame.setVisible(true);
    layoutTree(frame);
  }

  @AfterEach
  void closeHost() throws Exception {
    if (host == null) return;
    SwingUtilities.invokeAndWait(() -> {
      host.dispose();
      frame.dispose();
    });
  }

  @Test
  void defaultRegionsSurviveResetAtBothWidths() throws Exception {
    for (int width : List.of(960, 1440)) {
      SwingUtilities.invokeAndWait(() -> {
        frame.setSize(width, 900);
        host.resetLayout();
        layoutTree(frame);
      });
      settle();
      SwingUtilities.invokeAndWait(() -> {
        assertDefaultCenter();
        assertTabs(pane("inspector"), List.of("Inspector", "Review", "Agent", "Annotations"), 0);
        assertFalse(host.isOpen("run"));
        assertTrue(pane("view3d").isShowing());
        assertTrue(pane("editor").isShowing());
        assertTrue(pane("inspector").isShowing());
        assertEquals(
            !PaneLayout.compact(
                host.getWidth(),
                DockOverlay.px("dock-navigation-width"),
                DockOverlay.px("dock-properties-width"),
                false),
            pane("site").isShowing());
        assertFalse(host.isOpen("run"));
      });
    }
  }

  @Test
  void everyPaneUsesOneTopHeaderAndFrameColoredGapsAfterThemeSwitches() throws Exception {
    for (var theme : Theme.values()) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.switchTo(theme);
        host.resetLayout();
      });
      settle();
      SwingUtilities.invokeAndWait(() -> {
        layoutTree(frame);
        for (var spec : registry.panes()) {
          if (!host.isOpen(spec.id())) continue;
          var display =
              (DisplayPanel)
                  SwingUtilities.getAncestorOfClass(DisplayPanel.class, spec.component());
          assertNotNull(display);
          assertEquals(1, display.getComponentCount(), spec.title());
          var tabs =
              (JTabbedPane) SwingUtilities.getAncestorOfClass(JTabbedPane.class, spec.component());
          assertNotNull(tabs);
          assertEquals(JTabbedPane.TOP, tabs.getTabPlacement());
          assertEquals(
              UIScale.scale(StudioTheme.px("header-height") - StudioTheme.px("stroke-focus")),
              tabs.getBoundsAt(0).height);
          assertEquals(UIScale.scale(StudioTheme.px("header-height")), display.getY());
          assertEquals(StudioTheme.color("surface-header"), tabs.getBackground());
          assertEquals(
              true,
              tabs.getClientProperty(FlatClientProperties.TABBED_PANE_SHOW_CONTENT_SEPARATOR));
          var group =
              (DockedTabbedPanel) SwingUtilities.getAncestorOfClass(DockedTabbedPanel.class, tabs);
          assertNotNull(group);
          assertEquals(
              theme == Theme.HIGH_CONTRAST ? UIScale.scale(StudioTheme.px("stroke-hairline")) : 0,
              group.getInsets().top);
        }
        assertSplitGaps(host);
      });
    }
  }

  @Test
  void compactPaneOptionsKeepCloseFloatAndMaximizeReachable() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var tabs = (JTabbedPane) SwingUtilities.getAncestorOfClass(JTabbedPane.class, pane("view3d"));
      var trailing =
          (JPanel) tabs.getClientProperty(FlatClientProperties.TABBED_PANE_TRAILING_COMPONENT);
      var options = (JButton) trailing.getComponent(0);
      assertEquals("Pane options", options.getAccessibleContext().getAccessibleName());
      assertEquals("Pane options", options.getToolTipText());
      assertNotNull(options.getIcon());
      assertNull(options.getText());
      options.doClick();
      var items =
          java.util.Arrays.stream(MenuSelectionManager.defaultManager().getSelectedPath())
              .filter(javax.swing.JPopupMenu.class::isInstance)
              .map(javax.swing.JPopupMenu.class::cast)
              .flatMap(menu -> java.util.Arrays.stream(menu.getComponents()))
              .filter(JMenuItem.class::isInstance)
              .map(JMenuItem.class::cast)
              .toList();
      assertTrue(items.stream().anyMatch(item -> item.getText().equals("Float pane")));
      assertTrue(items.stream().anyMatch(item -> item.getText().equals("Maximize pane")));
      var close =
          items.stream()
              .filter(item -> item.getText().equals("Close pane"))
              .findFirst()
              .orElseThrow();
      assertTrue(close.isEnabled());
      MenuSelectionManager.defaultManager().clearSelectedPath();
      close.doClick();
      assertFalse(host.isOpen("view3d"));
      host.showPane("view3d");
      assertTrue(host.isOpen("view3d"));
    });
  }

  @Test
  void hidingAndShowingAPaneKeepsTheDefaultTabOrder() throws Exception {
    var order = List.of("Inspector", "Review", "Agent", "Annotations");
    for (var id : List.of("agent", "review", "inspector", "annotations")) {
      SwingUtilities.invokeAndWait(() -> {
        host.resetLayout();
        layoutTree(frame);
      });
      settle();
      SwingUtilities.invokeAndWait(() -> {
        // Pressing the key or View > Agent in a focused pane closes it, then shows it again.
        host.focusPane(id);
        host.closePane(id);
      });
      settle();
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(host.isOpen(id), id + " is hidden");
        var title = registry.find(id).title();
        var others = order.stream().filter(t -> !t.equals(title)).toList();
        assertEquals(others, tabTitles(pane(id.equals("inspector") ? "review" : "inspector")));
        host.togglePane(id);
      });
      settle();
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(host.isOpen(id), id + " is shown again");
        assertTabs(pane(id), order, order.indexOf(registry.find(id).title()));
      });
    }
  }

  private static List<String> tabTitles(Component component) {
    var tabs = (JTabbedPane) SwingUtilities.getAncestorOfClass(JTabbedPane.class, component);
    assertNotNull(tabs);
    return java.util.stream.IntStream.range(0, tabs.getTabCount())
        .mapToObj(tabs::getTitleAt)
        .toList();
  }

  @Test
  void fiveRealRightColumnTabsStayVisibleAtNarrowWidths() throws Exception {
    SwingUtilities.invokeAndWait(() ->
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
                new ToolWindow("plan", "Plan", "plan"))));
    settle();
    for (int width : List.of(1440, 1280 + frame.getInsets().left + frame.getInsets().right)) {
      SwingUtilities.invokeAndWait(() -> {
        frame.setSize(width, 900);
        host.resetLayout();
        layoutTree(frame);
      });
      settle();
      SwingUtilities.invokeAndWait(() -> {
        var tabs =
            (JTabbedPane) SwingUtilities.getAncestorOfClass(JTabbedPane.class, pane("inspector"));
        assertNotNull(tabs);
        assertEquals(5, tabs.getTabCount());
        DockAreaTest.assertCompactTabs(tabs);
        for (var id : List.of("inspector", "agent", "review", "annotations", "plan")) {
          host.showPane(id);
          layoutTree(frame);
          DockAreaTest.assertCompactTabs(tabs);
          assertEquals(registry.find(id).title(), tabs.getTitleAt(tabs.getSelectedIndex()));
        }
      });
    }
  }

  /// A split the builder never dragged follows the fit policy at every width, not the fraction it
  /// had at the last one, so narrowing the window keeps the editor at the width the policy gives.
  @Test
  void anUndraggedPairIsFittedAgainWhenTheWindowNarrows() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      frame.setSize(1920, 900);
      host.resetLayout();
      layoutTree(frame);
    });
    settle();
    SwingUtilities.invokeAndWait(() -> {
      frame.setSize(1440, 900);
      layoutTree(frame);
    });
    settle();
    SwingUtilities.invokeAndWait(() -> {
      JSplitPane split = null;
      for (var parent = pane("editor").getParent(); parent != null; parent = parent.getParent())
        if (parent instanceof JSplitPane candidate
            && SwingUtilities.isDescendingFrom(pane("view3d"), candidate)) {
          split = candidate;
          break;
        }
      assertNotNull(split);
      assertEquals(JSplitPane.HORIZONTAL_SPLIT, split.getOrientation());
      int extent = split.getWidth() - split.getDividerSize();
      double share =
          PaneLayout.editorShare(
              PaneLayout.freshEditorShare(extent, host.getWidth()), extent, false, false);
      assertEquals(
          share * extent,
          split.getDividerLocation(),
          UIScale.scale(4),
          "Editor at 1440 of a " + extent + " pair");
    });
  }

  /// The first layout places the dividers before the column has stacked, so at the smallest window
  /// size the pair between the two side panes is narrower than the preview's minimum. The share
  /// fitted to that pass is temporary, so the saved one returns when there is room.
  @Test
  void theSmallestWindowOpensWithBothSidePanesAndKeepsTheSavedShare() throws Exception {
    double saved = 0.7;
    SwingUtilities.invokeAndWait(() -> {
      host.dispose();
      frame.dispose();
      create(DockAreaTest.registry(new ToolWindow("site", "Site", "folder")));
      host.sizes(
          new PaneLayout.Sizes(
              DockOverlay.px("layout-site-width"),
              DockOverlay.px("dock-properties-width"),
              saved,
              PaneLayout.BOTTOM_SHARE));
      show(960, 640);
    });
    settle();
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(host.isOpen("site"));
      assertTrue(host.isOpen("inspector"));
      assertDefaultCenter();
      assertEquals(saved, host.sizes().editor());
      frame.setSize(1920, 900);
      layoutTree(frame);
    });
    settle();
    SwingUtilities.invokeAndWait(() -> {
      var split = ancestorSplit(pane("view3d"), JSplitPane.HORIZONTAL_SPLIT);
      assertTrue(SwingUtilities.isDescendingFrom(pane("editor"), split.getLeftComponent()));
      assertEquals(
          saved * (split.getWidth() - split.getDividerSize()),
          split.getDividerLocation(),
          UIScale.scale(4));
      assertEquals(saved, host.sizes().editor());
    });
  }

  @Test
  void theRailHidesTheTaskSlotAndDrawerItShowsInFront() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      frame.setSize(1440, 900);
      host.resetLayout();
      layoutTree(frame);
    });
    settle();
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("site", host.selectedTaskPane());
      assertTrue(host.railPressed(registry.find("site")));
      assertFalse(host.isOpen("site"));
      assertNull(host.selectedTaskPane());
      host.showPane("run");
    });
    settle();
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("run", host.selectedDrawerPane());
      assertTrue(host.railPressed(registry.find("run")));
    });
    settle();
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(host.isOpen("run"));
      assertNull(host.selectedDrawerPane());
      assertTrue(pane("editor").isShowing());
      assertTrue(pane("view3d").isShowing());
      host.showPane("run");
    });
    settle();
    SwingUtilities.invokeAndWait(() -> assertEquals("run", host.selectedDrawerPane()));
  }

  @Test
  void foldedNavigationDoesNotMoveOtherPanesOrChangeTheirSavedLayout() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      host.closePane("annotations");
      host.floatPane("agent");
      host.movePane("review", PaneRegion.BOTTOM);
      frame.setSize(960, 640);
      layoutTree(frame);
    });
    settle();
    SwingUtilities.invokeAndWait(() -> {
      var before = savedEastSplit().getDividerProportion();
      var source = DockAreaTest.boundsIn(pane("editor"), host);
      var preview = DockAreaTest.boundsIn(pane("view3d"), host);
      host.toggleLeft();
      layoutTree(frame);
      var drawer = (JPanel) DockAreaTest.findNamed(host, "dockOverlay");
      assertTrue(SwingUtilities.isDescendingFrom(pane("site"), drawer));
      // The folded Site opens over the editor; the editor keeps its fit width at 960, so the
      // overlay leaves the preview uncovered.
      assertTrue(DockAreaTest.boundsIn(drawer, host).intersects(source));
      assertEquals(preview, DockAreaTest.boundsIn(pane("view3d"), host));
      assertEquals(before, savedEastSplit().getDividerProportion(), 0.002);
      host.toggleLeft();
      assertFalse(drawer.isShowing());
      assertTrue(host.isFloating("agent"));
      assertFalse(host.isOpen("annotations"));
      assertTrue(pane("review").isShowing());
    });
  }

  /// Acceptance at 960 by 640: Plan review gives Plan 360 and the preview the rest, and looking at
  /// the preview leaves the plan open.
  @Test
  void aFoldedPlanSitsBesideTheWholePreviewAndGivesTheEditorBackWhenItGoes() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      host.dispose();
      frame.dispose();
      var panes = DockAreaTest.registry(new ToolWindow("site", "Site", "folder"));
      panes.register(
          new PaneSpec(
              "plan",
              "Plan",
              "plan",
              PaneRegion.LEFT,
              3,
              true,
              true,
              "view.plan",
              new ToolWindow("plan", "Plan", "plan")));
      open(panes);
      frame.setSize(1200, 640);
      layoutTree(frame);
    });
    settle();
    SwingUtilities.invokeAndWait(() -> {
      var before = savedEastSplit().getDividerProportion();
      var editor = DockAreaTest.boundsIn(pane("editor"), host);
      host.showPane("plan");
      layoutTree(frame);
      var drawer = (JPanel) DockAreaTest.findNamed(host, "dockOverlay");
      assertTrue(SwingUtilities.isDescendingFrom(pane("plan"), drawer));
      var plan = DockAreaTest.boundsIn(drawer, host);
      var preview = DockAreaTest.boundsIn(pane("view3d"), host);
      assertFalse(plan.intersects(preview), "the plan never covers the preview");
      assertTrue(preview.x - plan.getMaxX() <= DockOverlay.px("pane-gap") + 8);
      pane("view3d")
          .dispatchEvent(
              new java.awt.event.MouseEvent(
                  pane("view3d"), java.awt.event.MouseEvent.MOUSE_PRESSED, 0, 0, 10, 10, 1, false));
      assertTrue(drawer.isShowing(), "a press in the preview keeps the plan");
      host.showPane("site");
      layoutTree(frame);
      assertEquals(editor.width, DockAreaTest.boundsIn(pane("editor"), host).width, 2);
      host.toggleLeft();
      layoutTree(frame);
      assertFalse(drawer.isShowing());
      assertEquals(editor.width, DockAreaTest.boundsIn(pane("editor"), host).width, 2);
      assertEquals(before, savedEastSplit().getDividerProportion(), 0.002);
    });
  }

  /// The pair is fitted to the room it has, so the room the Site pane gives up and takes back has
  /// to be handed on. Without that the editor came back narrower than it left.
  @Test
  void hidingAndShowingSiteGivesTheEditorItsWidthBack() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      frame.setSize(1440, 900);
      layoutTree(frame);
    });
    settle();
    int[] width = new int[3];
    SwingUtilities.invokeAndWait(() -> {
      width[0] = pane("editor").getWidth();
      host.toggleLeft();
      layoutTree(frame);
    });
    settle();
    SwingUtilities.invokeAndWait(() -> {
      layoutTree(frame);
      width[1] = pane("editor").getWidth();
      host.toggleLeft();
      layoutTree(frame);
    });
    settle();
    SwingUtilities.invokeAndWait(() -> {
      layoutTree(frame);
      width[2] = pane("editor").getWidth();
    });
    assertTrue(pane("site").isShowing(), "Site is back");
    assertTrue(width[1] >= width[0], "the editor does not shrink when Site hides");
    assertEquals(width[0], width[2], 2, "the editor is as wide as before Site was hidden");
  }

  /// The Site shortcut closes and reopens the pane without going through the stripe's toggle.
  @Test
  void closingAndReopeningSiteGivesTheEditorItsWidthBack() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      frame.setSize(1440, 900);
      layoutTree(frame);
    });
    settle();
    int[] width = new int[2];
    SwingUtilities.invokeAndWait(() -> {
      width[0] = pane("editor").getWidth();
      host.closePane("site");
      layoutTree(frame);
    });
    settle();
    SwingUtilities.invokeAndWait(() -> {
      layoutTree(frame);
      host.showPane("site");
      layoutTree(frame);
    });
    settle();
    SwingUtilities.invokeAndWait(() -> {
      layoutTree(frame);
      width[1] = pane("editor").getWidth();
    });
    assertTrue(pane("site").isShowing(), "Site is back");
    assertEquals(width[0], width[1], 2, "the editor is as wide as before Site was closed");
  }

  @Test
  void narrowLayoutStacksTheCentreWithoutRearrangingTheSelectedTool() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      host.showPane("review");
      frame.setSize(960, 640);
      layoutTree(frame);
    });
    settle();
    SwingUtilities.invokeAndWait(() -> {
      assertDefaultCenter();
      assertTrue(pane("review").isShowing());
      frame.setSize(1440, 900);
      layoutTree(frame);
    });
    settle();
    SwingUtilities.invokeAndWait(() -> {
      assertDefaultCenter();
      assertTrue(pane("review").isShowing());
      host.movePane("view3d", PaneRegion.LEFT);
      assertTabs(pane("view3d"), List.of("Site", "3D view"), 1);
      host.floatPane("view3d");
      assertTrue(host.isFloating("view3d"));
    });
  }

  /// The preview draws its own header, so the dock hides its tab row. Moving the preview into the
  /// review layout and back docks it into new tab groups, and nothing of the hidden row may cover
  /// the mode tabs at the right column's width.
  @Test
  void previewModeTabsStayWholeIntoAndOutOfTheReviewLayout() throws Exception {
    var preview = new org.assemblyengine.studio.view3d.View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      host.dispose();
      frame.dispose();
      var panes = DockAreaTest.registry(new ToolWindow("site", "Site", "folder"));
      var old = panes.find("view3d");
      panes.remove("view3d");
      preview[0] =
          new org.assemblyengine.studio.view3d.View3dPane(
              new org.assemblyengine.studio.view3d.TestScene(), text -> {});
      panes.register(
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
      open(panes);
      int right = DockOverlay.px("dock-properties-width");
      frame.setSize(
          (PaneLayout.stackWidth(right, false) + PaneLayout.stackWidth(right, true)) / 2, 900);
    });
    settle();
    try {
      for (boolean review : List.of(false, true, false)) {
        SwingUtilities.invokeAndWait(() -> {
          host.selectedShape(review);
          layoutTree(frame);
        });
        settle();
        SwingUtilities.invokeAndWait(() -> {
          layoutTree(frame);
          assertDefaultCenter(review);
          var modes = preview[0].headerDragArea();
          assertEquals(4, modes.getComponentCount());
          for (var tab : modes.getComponents()) DockAreaTest.assertUncovered(tab, host);
        });
      }
    } finally {
      SwingUtilities.invokeAndWait(preview[0]::close);
    }
  }

  private DockingSplitPanelNode savedEastSplit() {
    return (DockingSplitPanelNode)
        Docking.getSingleInstance().getDockingState().getWindowLayout(frame).getRootNode();
  }

  @Test
  void previewRevealRestoresMaximizedFindingsAndReopensClosedPreview() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(host.toggleBottom());
      assertTrue(host.bottomExpanded());
      host.revealPreview();
      assertFalse(host.bottomExpanded());
      host.closePane("view3d");
      assertFalse(host.isOpen("view3d"));
      host.revealPreview();
      layoutTree(frame);
    });
    settle();
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(host.isOpen("view3d"));
      assertTrue(pane("view3d").isShowing());
      assertDefaultCenter();
    });
  }

  @Test
  void namesSurviveExtensionTabsMovesFloatingMaximizeRemovalAndReset() throws Exception {
    var extension =
        new PaneSpec(
            "extension.test",
            "Extension test",
            "tree",
            PaneRegion.CENTER,
            10,
            true,
            true,
            null,
            new JPanel());
    SwingUtilities.invokeAndWait(() -> registry.register(extension));
    settle();
    SwingUtilities.invokeAndWait(() -> {
      assertTabs(pane("editor"), List.of("Editor", "Extension test"), 1);
      host.movePane(extension.id(), PaneRegion.RIGHT);
    });
    settle();
    SwingUtilities.invokeAndWait(() -> {
      assertTabs(
          extension.component(),
          List.of("Inspector", "Review", "Agent", "Annotations", "Extension test"),
          4);
      host.floatPane(extension.id());
    });
    settle();
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(host.isFloating(extension.id()));
      host.dockPane(extension.id());
      host.maximizePane(extension.id());
      assertEquals(extension.id(), host.maximizedPane());
      registry.remove(extension.id());
      assertNull(host.maximizedPane());
      assertNull(extension.component().getParent());
      host.resetLayout();
    });
    settle();
    SwingUtilities.invokeAndWait(() -> {
      assertDefaultCenter();
      assertTabs(pane("inspector"), List.of("Inspector", "Review", "Agent", "Annotations"), 0);
    });
  }

  @Test
  void restoreRejectsOldGenerationAndRestoresCurrentTabNamesAndSelection() throws Exception {
    var current =
        new LayoutStore(
            directory.resolve("layouts").resolve(LayoutStore.GENERATION).resolve("site.xml"));
    assertThrows(
        IOException.class, () -> new LayoutStore(directory.resolve("layouts/v3/site.xml")).read());
    var captured = new java.util.concurrent.atomic.AtomicReference<LayoutStore.Layout>();
    SwingUtilities.invokeAndWait(() -> {
      try {
        host.showPane("agent");
        captured.set(host.captureLayout());
        host.resetLayout();
      } catch (IOException failure) {
        throw new java.io.UncheckedIOException(failure);
      }
    });
    current.save(captured.get()).get(5, java.util.concurrent.TimeUnit.SECONDS);
    var restored = current.read();
    SwingUtilities.invokeAndWait(() -> {
      try {
        host.applyLayout(restored);
      } catch (IOException failure) {
        throw new java.io.UncheckedIOException(failure);
      }
    });
    settle();
    SwingUtilities.invokeAndWait(() -> {
      assertDefaultCenter();
      assertTabs(pane("inspector"), List.of("Inspector", "Review", "Agent", "Annotations"), 2);
    });
  }

  private Component pane(String id) {
    return registry.find(id).component();
  }

  private void assertDefaultCenter() {
    assertDefaultCenter(false);
  }

  private void assertDefaultCenter(boolean selectedShape) {
    var preview = pane("view3d");
    var editor = pane("editor");
    boolean stacked =
        PaneLayout.stacked(host.getWidth(), DockOverlay.px("dock-properties-width"), selectedShape);
    var pair =
        ancestorSplit(preview, stacked ? JSplitPane.VERTICAL_SPLIT : JSplitPane.HORIZONTAL_SPLIT);
    assertTrue(SwingUtilities.isDescendingFrom(editor, pair.getLeftComponent()));
    assertTrue(SwingUtilities.isDescendingFrom(preview, pair.getRightComponent()));
    assertFalse(SwingUtilities.isDescendingFrom(pane("inspector"), pair));
    var inspectorGroup =
        SwingUtilities.getAncestorOfClass(DockedTabbedPanel.class, pane("inspector"));
    var previewGroup = SwingUtilities.getAncestorOfClass(DockedTabbedPanel.class, preview);
    assertNotNull(inspectorGroup);
    assertNotNull(previewGroup);
    assertTrue(
        inspectorGroup.getHeight() >= previewGroup.getHeight() - StudioTheme.px("control-height"),
        "Inspector group height "
            + inspectorGroup.getHeight()
            + ", preview group height "
            + previewGroup.getHeight());
  }

  private static JSplitPane ancestorSplit(Component component, int orientation) {
    for (var parent = component.getParent(); parent != null; parent = parent.getParent()) {
      if (parent instanceof JSplitPane split && split.getOrientation() == orientation) return split;
    }
    throw new AssertionError("Missing split");
  }

  private static void assertTabs(Component component, List<String> titles, int selected) {
    var tabs = (JTabbedPane) SwingUtilities.getAncestorOfClass(JTabbedPane.class, component);
    assertNotNull(tabs);
    assertEquals(
        titles,
        java.util.stream.IntStream.range(0, tabs.getTabCount())
            .mapToObj(tabs::getTitleAt)
            .toList());
    assertEquals(selected, tabs.getSelectedIndex());
    DockAreaTest.assertTabNames(tabs);
  }

  private static void assertSplitGaps(Component component) {
    if (component instanceof JSplitPane split) {
      // The docking library owns these splits, so the divider is as wide as its grip.
      assertEquals(UIScale.scale(StudioTheme.px("pane-grab")), split.getDividerSize());
      assertEquals(StudioTheme.color("surface-base"), split.getBackground());
      assertEquals(0, split.getInsets().top);
    }
    if (component instanceof Container container) {
      for (var child : container.getComponents()) assertSplitGaps(child);
    }
  }

  private static void layoutTree(Component component) {
    component.doLayout();
    if (component instanceof Container container) {
      for (var child : container.getComponents()) layoutTree(child);
    }
  }

  private static void settle() throws Exception {
    SwingUtilities.invokeAndWait(() -> {});
    SwingUtilities.invokeAndWait(() -> {});
  }
}
