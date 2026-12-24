package org.assemblyengine.studio.workspace.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.BasicSplitPaneUI;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.StatusBar;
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

  /// A window tiler or a zoom takes the pair from stacked to side by side in one resize, where
  /// docking the preview again handed the library a share with no limits to apply later.
  @Test
  void oneResizeFromStackedToSideBySideKeepsThePreviewItsMinimum() throws Exception {
    openSaved(980, .7);
    SwingUtilities.invokeAndWait(
        () -> assertEquals(JSplitPane.VERTICAL_SPLIT, pair().getOrientation()));
    resize(1100);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(JSplitPane.HORIZONTAL_SPLIT, pair().getOrientation());
      assertPlaced(.7);
    });
    assertWideningBringsBack(.7);
  }

  @Test
  void aClickOnTheDividerKeepsTheChosenShare() throws Exception {
    openSaved(1300, .7);
    SwingUtilities.invokeAndWait(() -> {
      assertLimited(.7);
      mouse(MouseEvent.MOUSE_PRESSED, 0);
      mouse(MouseEvent.MOUSE_RELEASED, 0);
      assertEquals(.7, host.sizes().editor(), "a click");
      dragAndBack();
      assertEquals(.7, host.sizes().editor(), "a drag taken back");
    });
    assertWideningBringsBack(.7);
  }

  @Test
  void aResizeThatIsPutBackKeepsTheChosenShare() throws Exception {
    openSaved(1300, .7);
    SwingUtilities.invokeAndWait(() -> {
      assertLimited(.7);
      var mode = PaneResize.start(host, text -> {}, () -> {});
      resizeKey(mode, KeyEvent.VK_ESCAPE);
      assertEquals(.7, host.sizes().editor(), "Escape with no step");

      mode = PaneResize.start(host, text -> {}, () -> {});
      choosePair(mode);
      resizeKey(mode, KeyEvent.VK_LEFT);
      resizeKey(mode, KeyEvent.VK_ESCAPE);
      assertEquals(.7, host.sizes().editor(), "Escape after a step");
      assertPlaced(.7);

      mode = PaneResize.start(host, text -> {}, () -> {});
      resizeKey(mode, KeyEvent.VK_ENTER);
      assertEquals(.7, host.sizes().editor(), "Return with no step");
    });
    assertWideningBringsBack(.7);
  }

  @Test
  void aSavedArrangementKeepsTheChosenShare() throws Exception {
    openSaved(1300, .7);
    var captured = new AtomicReference<LayoutStore.Layout>();
    SwingUtilities.invokeAndWait(() -> {
      assertLimited(.7);
      captured.set(capture());
      apply(captured.get());
    });
    drain();
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(.7, host.sizes().editor());
      assertPlaced(.7);
    });
    assertWideningBringsBack(.7);
    // Saved while limited and applied with room, the arrangement places the share that was chosen.
    // The arrangement sizes the window too, and the library goes on placing dividers over later
    // turns with what it reads first, so the host is laid out at that size before it returns.
    SwingUtilities.invokeAndWait(() -> {
      apply(captured.get());
      var insets = frame.getInsets();
      assertEquals(1300 - insets.left - insets.right, host.getWidth());
      assertPlaced(.7);
    });
    resize(1300);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(.7, host.sizes().editor());
      assertPlaced(.7);
    });
  }

  @Test
  void hidingThePlanPaneAfterTheWindowNarrowedKeepsThePreviewItsMinimum() throws Exception {
    openSaved(1200, .7, panesWithPlan());
    SwingUtilities.invokeAndWait(() -> {
      host.showPane("plan");
      frame.validate();
    });
    drain();
    resize(996);
    // The Site tab takes the Plan pane's place, and then the task slot closes.
    for (Runnable hide : List.<Runnable>of(() -> host.showPane("site"), host::hideTaskSlot)) {
      SwingUtilities.invokeAndWait(() -> {
        hide.run();
        frame.validate();
      });
      drain();
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(.7, host.sizes().editor());
        assertPlaced(.7);
      });
    }
    assertWideningBringsBack(.7);
  }

  @Test
  void aDragWhileTheShareIsLimitedChoosesWhereTheDividerWasLeft() throws Exception {
    openSaved(1300, .7);
    var left = new double[1];
    SwingUtilities.invokeAndWait(() -> {
      assertLimited(.7);
      mouse(MouseEvent.MOUSE_PRESSED, 0);
      mouse(MouseEvent.MOUSE_DRAGGED, -20);
      mouse(MouseEvent.MOUSE_RELEASED, -20);
      left[0] = pair().getDividerLocation() / (double) extent();
      assertEquals(left[0], host.sizes().editor(), 1e-9);
    });
    assertWideningBringsBack(left[0]);
  }

  @Test
  void aKeyboardStepChoosesAShareOnlyWhenItIsKept() throws Exception {
    openSaved(1300, .7);
    var left = new double[1];
    SwingUtilities.invokeAndWait(() -> {
      var mode = PaneResize.start(host, text -> {}, () -> {});
      choosePair(mode);
      resizeKey(mode, KeyEvent.VK_LEFT);
      assertEquals(.7, host.sizes().editor(), "not yet kept");
      resizeKey(mode, KeyEvent.VK_ENTER);
      left[0] = pair().getDividerLocation() / (double) extent();
      assertEquals(left[0], host.sizes().editor(), 1e-9);
    });
    assertWideningBringsBack(left[0]);
  }

  /// A step the window has since been resized under is gone, and keeping it would choose the share
  /// that happens to fit the new width.
  @Test
  void aWindowResizedDuringAKeyboardResizeKeepsTheChosenShare() throws Exception {
    for (int key : List.of(KeyEvent.VK_ENTER, KeyEvent.VK_ESCAPE)) {
      openSaved(1900, .7);
      var mode = new PaneResize[1];
      SwingUtilities.invokeAndWait(() -> {
        mode[0] = PaneResize.start(host, text -> {}, () -> {});
        choosePair(mode[0]);
        resizeKey(mode[0], KeyEvent.VK_LEFT);
      });
      resize(1300);
      SwingUtilities.invokeAndWait(() -> {
        resizeKey(mode[0], key);
        assertEquals(.7, host.sizes().editor());
        assertPlaced(.7);
      });
      assertWideningBringsBack(.7);
    }
  }

  /// The release has already recorded a drag made while the mode runs, so Escape gives back the
  /// saved sizes with the positions.
  @Test
  void escapeUndoesAMouseDragMadeWhileResizingPanes() throws Exception {
    for (double share : List.of(.5, .7)) {
      openSaved(1300, share);
      var at = new int[1];
      SwingUtilities.invokeAndWait(() -> {
        at[0] = pair().getDividerLocation();
        var mode = PaneResize.start(host, text -> {}, () -> {});
        drag(-100);
        assertNotEquals(share, host.sizes().editor(), "the drag was recorded");
        resizeKey(mode, KeyEvent.VK_ESCAPE);
        assertEquals(share, host.sizes().editor(), "the chosen share");
        assertEquals(at[0], pair().getDividerLocation(), UIScale.scale(2));
      });
      drain();
      SwingUtilities.invokeAndWait(() -> assertPlaced(share));
    }
  }

  @Test
  void aQueuedFitLeavesAHeldDividerWhereThePointerHasIt() throws Exception {
    openSaved(1300, .7);
    var held = new int[1];
    SwingUtilities.invokeAndWait(() -> {
      host.sizes(host.sizes()); // queues a fit
      mouse(MouseEvent.MOUSE_PRESSED, 0);
      mouse(MouseEvent.MOUSE_DRAGGED, -200);
      held[0] = pair().getDividerLocation();
    });
    drain();
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(held[0], pair().getDividerLocation(), "where the pointer has it");
      mouse(MouseEvent.MOUSE_RELEASED, 0);
      assertEquals(held[0] / (double) extent(), host.sizes().editor(), 1e-9);
    });
  }

  @Test
  void aFitSkippedUnderAHeldDividerRunsOnceItIsReleased() throws Exception {
    openSaved(1300, .7);
    SwingUtilities.invokeAndWait(() -> {
      queueAFitOverARawPosition();
      mouse(MouseEvent.MOUSE_PRESSED, 0);
    });
    drain();
    SwingUtilities.invokeAndWait(() -> mouse(MouseEvent.MOUSE_RELEASED, 0));
    drain();
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(.7, host.sizes().editor());
      assertPlaced(.7);
    });
  }

  /// AWT drops the release of a divider that was removed while held, so these send none.
  @Test
  void aDividerReplacedUnderThePointerIsNoLongerHeld() throws Exception {
    openSaved(980, .7);
    SwingUtilities.invokeAndWait(() -> mouse(MouseEvent.MOUSE_PRESSED, 0));
    resize(1300); // side by side, which docks the preview again in a new split
    SwingUtilities.invokeAndWait(this::queueAFitOverARawPosition);
    drain();
    SwingUtilities.invokeAndWait(() -> assertPlaced(.7));
  }

  @Test
  void aFitWaitingOnADividerThatIsReplacedStillRuns() throws Exception {
    openSaved(1300, .7);
    SwingUtilities.invokeAndWait(() -> {
      queueAFitOverARawPosition();
      mouse(MouseEvent.MOUSE_PRESSED, 0);
    });
    drain();
    // A theme switch gives the split a new divider and queues no fit of its own.
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.switchTo(Theme.LIGHT);
      frame.validate();
    });
    drain();
    SwingUtilities.invokeAndWait(() -> assertPlaced(.7));
  }

  @Test
  void replacingAnotherDividerDoesNotEndTheHold() throws Exception {
    openSaved(1300, .7);
    var held = new JSplitPane[1];
    var raw = new int[1];
    SwingUtilities.invokeAndWait(() -> {
      held[0] =
          PaneResize.dividers(host).stream()
              .filter(split -> split != pair())
              .findFirst()
              .orElseThrow();
      mouse(held[0], MouseEvent.MOUSE_PRESSED, 0);
      pair().updateUI();
      frame.validate();
      raw[0] = queueAFitOverARawPosition();
    });
    drain();
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(raw[0], pair().getDividerLocation(), "the fit still waits");
      mouse(held[0], MouseEvent.MOUSE_RELEASED, 0);
    });
    drain();
    SwingUtilities.invokeAndWait(() -> assertPlaced(.7));
  }

  /// The split's own release handler puts its divider back where it was pressed, so the fit has to
  /// follow as well as the share having to stay.
  @Test
  void aWindowResizeUnderAHeldDividerChoosesNothing() throws Exception {
    for (int width : List.of(1200, 1900)) {
      openSaved(1300, .7);
      var pressed = new int[1];
      SwingUtilities.invokeAndWait(() -> {
        // An earlier drag does not make the next click one.
        dragAndBack();
        pressed[0] = dividerX();
        mouse(MouseEvent.MOUSE_PRESSED, 0);
      });
      resize(width);
      // The pointer has not moved, so it is over another point of the divider now.
      SwingUtilities.invokeAndWait(() -> mouse(MouseEvent.MOUSE_RELEASED, pressed[0] - dividerX()));
      drain();
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(.7, host.sizes().editor(), "at " + width);
        assertPlaced(.7);
      });
    }
  }

  /// Hiding a column changes the pair's extent and not the window's, and the fit that follows has
  /// thrown the step away.
  @Test
  void aStepThrownAwayByHidingAColumnIsNeitherKeptNorPutBack() throws Exception {
    for (int key : List.of(KeyEvent.VK_ENTER, KeyEvent.VK_ESCAPE)) {
      openSaved(1300, .7);
      var mode = new PaneResize[1];
      SwingUtilities.invokeAndWait(() -> {
        mode[0] = PaneResize.start(host, text -> {}, () -> {});
        choosePair(mode[0]);
        resizeKey(mode[0], KeyEvent.VK_LEFT);
      });
      SwingUtilities.invokeAndWait(() -> {
        host.hideTaskSlot();
        frame.validate();
      });
      drain();
      SwingUtilities.invokeAndWait(() -> {
        resizeKey(mode[0], key);
        assertEquals(.7, host.sizes().editor());
        assertPlaced(.7);
      });
    }
  }

  @Test
  void aStepTakenBackKeepsTheChosenShare() throws Exception {
    openSaved(1300, .7);
    SwingUtilities.invokeAndWait(() -> {
      var mode = PaneResize.start(host, text -> {}, () -> {});
      choosePair(mode);
      resizeKey(mode, KeyEvent.VK_LEFT);
      resizeKey(mode, KeyEvent.VK_RIGHT);
      resizeKey(mode, KeyEvent.VK_ENTER);
      assertEquals(.7, host.sizes().editor());
    });
    assertWideningBringsBack(.7);
  }

  @Test
  void aStepTakenAfterAWindowResizeCounts() throws Exception {
    for (int key : List.of(KeyEvent.VK_ENTER, KeyEvent.VK_ESCAPE)) {
      openSaved(1900, .7);
      var mode = new PaneResize[1];
      SwingUtilities.invokeAndWait(() -> {
        mode[0] = PaneResize.start(host, text -> {}, () -> {});
        choosePair(mode[0]);
        resizeKey(mode[0], KeyEvent.VK_LEFT);
      });
      resize(1300);
      SwingUtilities.invokeAndWait(() -> {
        int placed = pair().getDividerLocation();
        resizeKey(mode[0], KeyEvent.VK_LEFT);
        assertTrue(pair().getDividerLocation() < placed);
        resizeKey(mode[0], key);
        if (key == KeyEvent.VK_ENTER) {
          assertEquals(
              pair().getDividerLocation() / (double) extent(), host.sizes().editor(), 1e-9);
        } else {
          assertEquals(placed, pair().getDividerLocation(), "before the later step");
          assertEquals(.7, host.sizes().editor());
        }
      });
    }
  }

  /// Where a divider stands that nobody moved is not a choice.
  @Test
  void aClickOnAnotherDividerSavesNothing() throws Exception {
    openSaved(1900, .5);
    SwingUtilities.invokeAndWait(() -> {
      host.showPane("run");
      frame.validate();
    });
    drain();
    SwingUtilities.invokeAndWait(() -> {
      var others = PaneResize.dividers(host).stream().filter(split -> split != pair()).toList();
      assertEquals(3, others.size(), "the Site, right column and drawer dividers");
      for (var split : others) {
        split.setDividerLocation(split.getDividerLocation() - UIScale.scale(20));
        split.validate();
        var saved = host.sizes();
        mouse(split, MouseEvent.MOUSE_PRESSED, 0);
        mouse(split, MouseEvent.MOUSE_RELEASED, 0);
        assertEquals(saved, host.sizes());
      }
    });
  }

  /// Docking a closed Plan pane again queues a fit, which must not move the split back from under
  /// the pane it then opens beside.
  @Test
  void aReopenedPlanStaysBesideTheWholePreview() throws Exception {
    openSaved(1200, .7, panesWithPlan());
    SwingUtilities.invokeAndWait(() -> {
      host.closePane("plan");
      frame.validate();
    });
    drain();
    SwingUtilities.invokeAndWait(() -> {
      host.showPane("plan");
      frame.validate();
    });
    drain();
    SwingUtilities.invokeAndWait(() -> {
      var drawer = DockAreaTest.boundsIn(DockAreaTest.findNamed(host, "dockOverlay"), host);
      var preview = DockAreaTest.boundsIn(pane("view3d"), host);
      // The preview starts where the plan ends, with all the room the editor gave up.
      assertTrue(preview.x - drawer.getMaxX() <= DockOverlay.px("pane-gap") + 8, "beside");
      assertFalse(drawer.intersects(preview), "the plan never covers the preview");
      assertEquals(.7, host.sizes().editor());
    });
  }

  /// Each of these docks the preview again or changes the room beside it, where the library applies
  /// the proportion it was given after the panes have their sizes.
  @Test
  void everyWayThePairIsBuiltAgainFitsTheChosenShare() throws Exception {
    openSaved(1300, .7);
    rebuilds("preview closed", () -> host.closePane("view3d"), false);
    rebuilds("preview reopened", () -> host.showPane("view3d"), true);
    rebuilds("preview moved away", () -> host.movePane("view3d", PaneRegion.LEFT), false);
    rebuilds("preview docked back", () -> host.dockPane("view3d"), true);
    rebuilds("preview floated", () -> host.floatPane("view3d"), false);
    rebuilds("floating preview docked", () -> host.dockPane("view3d"), true);
    rebuilds("drawer shown", () -> host.showPane("run"), true);
    rebuilds("drawer hidden", host::hideDrawer, true);
    rebuilds("Site hidden", host::toggleLeft, true);
    rebuilds("Site shown", host::toggleLeft, true);
    assertWideningBringsBack(.7);
  }

  private void rebuilds(String name, Runnable step, boolean paired) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      step.run();
      frame.validate();
    });
    drain();
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(.7, host.sizes().editor(), name);
      if (paired) assertPlaced(.7);
    });
  }

  /// Restoring also gives the window back the size it was maximized at.
  @Test
  void aPaneRestoredAfterTheWindowWasResizedFitsTheChosenShare() throws Exception {
    for (var maximized : List.of("editor", "view3d", "inspector")) {
      for (var widths : List.of(List.of(1900, 1100), List.of(1100, 1900), List.of(980, 1300))) {
        openSaved(widths.get(0), .7);
        SwingUtilities.invokeAndWait(() -> host.maximizePane(maximized));
        drain();
        resize(widths.get(1));
        SwingUtilities.invokeAndWait(() -> {
          host.restorePane(maximized);
        });
        // As for an arrangement, the host takes the restored size before the library goes on.
        SwingUtilities.invokeAndWait(() -> {
          var insets = frame.getInsets();
          assertEquals(widths.get(0) - insets.left - insets.right, host.getWidth());
        });
        resize(widths.get(0));
        SwingUtilities.invokeAndWait(() -> {
          assertEquals(.7, host.sizes().editor());
          assertPlaced(.7);
        });
        assertWideningBringsBack(.7);
      }
    }
  }

  @Test
  void anArrangementSavedWhileMaximizedKeepsTheChosenShare() throws Exception {
    openSaved(1300, .7);
    var captured = new AtomicReference<LayoutStore.Layout>();
    SwingUtilities.invokeAndWait(() -> host.maximizePane("editor"));
    drain();
    SwingUtilities.invokeAndWait(() -> {
      captured.set(capture());
      host.restorePane("editor");
    });
    drain();
    openSaved(1900, .4);
    SwingUtilities.invokeAndWait(() -> apply(captured.get()));
    drain();
    SwingUtilities.invokeAndWait(() -> {
      host.restorePane("editor");
      frame.validate();
    });
    drain();
    SwingUtilities.invokeAndWait(() -> assertEquals(.7, host.sizes().editor()));
    assertWideningBringsBack(.7);
  }

  /// With every other pane closed, the split being saved is the whole window's tree.
  @Test
  void anArrangementOfOnlyTheEditorAndPreviewKeepsTheChosenShare() throws Exception {
    openSaved(900, .7);
    var captured = new AtomicReference<LayoutStore.Layout>();
    SwingUtilities.invokeAndWait(() -> {
      for (var id : List.of("site", "inspector", "review", "agent", "annotations"))
        host.closePane(id);
      frame.validate();
    });
    drain();
    SwingUtilities.invokeAndWait(() -> {
      assertLimited(.7);
      captured.set(capture());
      apply(captured.get());
    });
    drain();
    SwingUtilities.invokeAndWait(() -> assertEquals(.7, host.sizes().editor()));
    assertWideningBringsBack(.7);
  }

  /// The share is chosen in a wide window and the arrangement applied in a narrow one, and back.
  @Test
  void anArrangementAppliedAtAnotherWidthFitsTheShareItKept() throws Exception {
    openSaved(1900, .7);
    var captured = new AtomicReference<LayoutStore.Layout>();
    SwingUtilities.invokeAndWait(() -> captured.set(capture()));
    for (int width : List.of(1100, 980)) {
      openSaved(width, .4);
      SwingUtilities.invokeAndWait(() -> apply(captured.get()));
      drain();
      SwingUtilities.invokeAndWait(() -> assertEquals(.7, host.sizes().editor()));
      resize(1100);
      SwingUtilities.invokeAndWait(() -> assertPlaced(.7));
    }
  }

  /// A site's remembered sizes are read after its window is up.
  @Test
  void sizesReadAfterTheWindowOpenedAreFitted() throws Exception {
    for (int width : List.of(960, 1100, 1300)) {
      openSaved(width, Double.NaN);
      SwingUtilities.invokeAndWait(() -> {
        host.sizes(
            new PaneLayout.Sizes(
                DockOverlay.px("layout-site-width"),
                DockOverlay.px("dock-properties-width"),
                .7,
                PaneLayout.BOTTOM_SHARE));
        frame.validate();
      });
      drain();
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(.7, host.sizes().editor());
        assertPlaced(.7);
      });
      assertWideningBringsBack(.7);
    }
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

  /// Each look, and each move of a split, gives it a new divider.
  @Test
  void aDividerIsRecordedOnceAfterThemeSwitches() throws Exception {
    openSaved(1900, .5);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.switchTo(Theme.LIGHT);
      StudioTheme.switchTo(Theme.DARK);
      frame.validate();
    });
    drain();
    SwingUtilities.invokeAndWait(() -> assertEachDragIsRecordedOnce(pair()));
    SwingUtilities.invokeAndWait(() -> {
      var site = splitAround("site");
      int chosen = host.sizes().left();
      drag(site, 40);
      assertEquals(site.getDividerLocation(), host.sizes().left(), "the Site divider");
      assertNotEquals(chosen, host.sizes().left(), "the Site divider");
    });
  }

  @Test
  void aDividerIsRecordedOnceAfterTheSitePaneIsHidden() throws Exception {
    openSaved(1900, .5);
    SwingUtilities.invokeAndWait(() -> {
      host.hideTaskSlot();
      frame.validate();
    });
    drain();
    SwingUtilities.invokeAndWait(() -> assertEachDragIsRecordedOnce(pair()));
  }

  private void assertEachDragIsRecordedOnce(JSplitPane split) {
    var saves = new int[1];
    var record = (Runnable) split.getClientProperty(PaneResize.SAVE);
    assertNotNull(record);
    split.putClientProperty(
        PaneResize.SAVE,
        (Runnable)
            () -> {
              saves[0]++;
              record.run();
            });
    for (int dx : List.of(-60, 30)) {
      drag(split, dx);
      assertEquals(
          split.getDividerLocation() / (double) extent(), host.sizes().editor(), 1e-9, "recorded");
    }
    assertEquals(2, saves[0], "once for each move");
  }

  /// The library records a maximized window's tree before the dividers of the restored one have
  /// their places.
  @Test
  void anArrangementSavedWhileMaximizedSizesTheSideColumnsWhereItIsApplied() throws Exception {
    openSaved(1300, .7);
    var captured = new AtomicReference<LayoutStore.Layout>();
    var widths = new int[2];
    SwingUtilities.invokeAndWait(() -> {
      widths[0] = group("site").getWidth();
      widths[1] = group("inspector").getWidth();
      host.maximizePane("editor");
    });
    drain();
    SwingUtilities.invokeAndWait(() -> {
      captured.set(capture());
      host.restorePane("editor");
    });
    drain();
    SwingUtilities.invokeAndWait(() -> apply(captured.get()));
    drain();
    SwingUtilities.invokeAndWait(() -> host.restorePane("editor"));
    drain();
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(widths[0], group("site").getWidth(), UIScale.scale(2), "Site column");
      assertEquals(widths[1], group("inspector").getWidth(), UIScale.scale(2), "right column");
      assertPlaced(.7);
    });
  }

  @Test
  void aResizeKeepsThePlanBesideTheWholePreview() throws Exception {
    openSaved(1200, .7, panesWithPlan());
    SwingUtilities.invokeAndWait(() -> {
      host.showPane("plan");
      frame.validate();
    });
    drain();
    for (int width : List.of(1240, 1100, 1200)) {
      resize(width);
      SwingUtilities.invokeAndWait(() -> {
        var drawer = DockAreaTest.boundsIn(DockAreaTest.findNamed(host, "dockOverlay"), host);
        var preview = DockAreaTest.boundsIn(pane("view3d"), host);
        assertFalse(drawer.intersects(preview), "the plan covers the preview at " + width);
        assertTrue(preview.x - drawer.getMaxX() <= DockOverlay.px("pane-gap") + 8, "at " + width);
        assertEquals(.7, host.sizes().editor());
      });
    }
    SwingUtilities.invokeAndWait(() -> {
      host.showPane("site");
      frame.validate();
    });
    drain();
    SwingUtilities.invokeAndWait(() -> assertPlaced(.7));
  }

  /// The remembered sizes are read off the event thread, and here only when the test runs them. The
  /// pointer holds the divider while they load, or has let go of it before.
  @Test
  void aPressBeforeTheRememberedSizesLoadKeepsThem() throws Exception {
    var remembered = new PaneLayout.Sizes(300, 395, .62, .39);
    for (boolean held : List.of(false, true)) {
      var store = storeWithSizes(remembered);
      var reads = new java.util.ArrayDeque<Runnable>();
      var owner = new WorkspaceLayout[1];
      openSaved(1900, Double.NaN);
      SwingUtilities.invokeAndWait(() -> {
        owner[0] = new WorkspaceLayout(store, registry, host, new StatusBar(), reads::add);
        owner[0].restore();
        mouse(MouseEvent.MOUSE_PRESSED, 0);
        if (!held) mouse(MouseEvent.MOUSE_RELEASED, 0);
        reads.forEach(Runnable::run);
      });
      drain();
      if (held) SwingUtilities.invokeAndWait(() -> mouse(MouseEvent.MOUSE_RELEASED, 0));
      drain();
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(remembered, host.sizes(), "held " + held);
        assertPlaced(.62);
        owner[0].close();
      });
      assertEquals(remembered, store.readSizes(), "held " + held);
    }
  }

  @Test
  void aDragBeforeTheRememberedSizesLoadKeepsTheOtherSizes() throws Exception {
    var store = storeWithSizes(new PaneLayout.Sizes(300, 395, .62, .39));
    var reads = new java.util.ArrayDeque<Runnable>();
    var owner = new WorkspaceLayout[1];
    var chosen = new double[1];
    openSaved(1900, Double.NaN);
    SwingUtilities.invokeAndWait(() -> {
      owner[0] = new WorkspaceLayout(store, registry, host, new StatusBar(), reads::add);
      owner[0].restore();
      drag(pair(), -60);
      chosen[0] = host.sizes().editor();
      reads.forEach(Runnable::run);
    });
    drain();
    var expected = new PaneLayout.Sizes(300, 395, chosen[0], .39);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(expected, host.sizes());
      owner[0].close();
    });
    assertEquals(expected, store.readSizes());
  }

  @Test
  void closingBeforeTheRememberedSizesLoadKeepsTheUnchosenOnes() throws Exception {
    var store = storeWithSizes(new PaneLayout.Sizes(300, 395, .62, .39));
    var chosen = new double[1];
    openSaved(1900, Double.NaN);
    SwingUtilities.invokeAndWait(() -> {
      var owner = new WorkspaceLayout(store, registry, host, new StatusBar(), read -> {});
      owner.restore();
      drag(pair(), -60);
      chosen[0] = host.sizes().editor();
      owner.close();
    });
    assertEquals(new PaneLayout.Sizes(300, 395, chosen[0], .39), store.readSizes());
  }

  private LayoutStore storeWithSizes(PaneLayout.Sizes sizes) throws Exception {
    var store =
        new LayoutStore(
            directory.resolve("layouts").resolve(LayoutStore.GENERATION).resolve("site.xml"));
    store.saveSizes(sizes).get(5, java.util.concurrent.TimeUnit.SECONDS);
    return store;
  }

  /// A fitted share is not a choice, so an arrangement saved with one opens with the fit of the
  /// window it is applied in.
  @Test
  void anArrangementSavedWithNoChosenShareOpensWithTheFreshFit() throws Exception {
    openSaved(1900, Double.NaN);
    var fresh = new int[1];
    SwingUtilities.invokeAndWait(() -> fresh[0] = pane("editor").getWidth());
    openSaved(1300, Double.NaN);
    var captured = new AtomicReference<LayoutStore.Layout>();
    SwingUtilities.invokeAndWait(() -> captured.set(capture()));
    for (double before : new double[] {Double.NaN, .7}) {
      openSaved(1900, before);
      SwingUtilities.invokeAndWait(() -> apply(captured.get()));
      drain();
      resize(1900);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(Double.NaN, host.sizes().editor(), "over " + before);
        assertEquals(fresh[0], pane("editor").getWidth(), UIScale.scale(2), "over " + before);
      });
    }
  }

  /// An arrangement from before the file could say that nobody chose keeps meaning what it did.
  @Test
  void anOlderArrangementStillChoosesTheShareItHolds() throws Exception {
    openSaved(1300, Double.NaN);
    var captured = new AtomicReference<LayoutStore.Layout>();
    var held = new double[1];
    SwingUtilities.invokeAndWait(() -> {
      held[0] = pair().getDividerLocation() / (double) extent();
      captured.set(capture());
    });
    var older =
        new String(captured.get().input().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
            .replaceFirst("<app-layout[^>]*>", "<app-layout>");
    openSaved(1900, .4);
    SwingUtilities.invokeAndWait(() ->
        apply(new LayoutStore.Layout(older.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
    drain();
    SwingUtilities.invokeAndWait(() -> assertEquals(held[0], host.sizes().editor(), .002));
  }

  /// The Site column takes room from the editor and preview, which are fitted to what it leaves.
  @Test
  void movingTheSiteDividerFitsThePairAtOnce() throws Exception {
    openSaved(1300, .7);
    for (int dx : List.of(30, -60)) {
      SwingUtilities.invokeAndWait(() -> drag(splitAround("site"), dx));
      drain();
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(splitAround("site").getDividerLocation(), host.sizes().left());
        assertPlaced(.7);
      });
    }
    var mode = new PaneResize[1];
    SwingUtilities.invokeAndWait(() -> {
      mode[0] = PaneResize.start(host, text -> {}, () -> {});
      for (int i = 0; i < 8 && mode[0].current() != splitAround("site"); i++)
        resizeKey(mode[0], KeyEvent.VK_TAB);
      assertEquals(splitAround("site"), mode[0].current());
      resizeKey(mode[0], KeyEvent.VK_RIGHT);
      resizeKey(mode[0], KeyEvent.VK_RIGHT);
    });
    drain();
    SwingUtilities.invokeAndWait(() -> {
      assertPlaced(.7);
      resizeKey(mode[0], KeyEvent.VK_ESCAPE);
    });
    drain();
    SwingUtilities.invokeAndWait(() -> assertPlaced(.7));
    assertWideningBringsBack(.7);
  }

  /// The pair is limited here, so the room another divider gives it would move the held one.
  @Test
  void aDividerUnderThePointerIsNotPlacedWhenAnotherMoves() throws Exception {
    openSaved(1300, .7);
    var held = new double[1];
    SwingUtilities.invokeAndWait(() -> {
      held[0] = proportion(pair());
      mouse(pair(), MouseEvent.MOUSE_PRESSED, 0);
      var site = splitAround("site");
      site.setDividerLocation(site.getDividerLocation() - 100);
    });
    drain();
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(held[0], proportion(pair()), .01, "held");
      mouse(pair(), MouseEvent.MOUSE_RELEASED, 0);
    });
    drain();
    SwingUtilities.invokeAndWait(() -> assertPlaced(.7));
  }

  private static double proportion(JSplitPane split) {
    return split.getDividerLocation() / (double) (split.getWidth() - split.getDividerSize());
  }

  /// The library places a restored window's dividers one a turn, from what it read on the first.
  @Test
  void aResizeRightAfterAnArrangementKeepsThePreviewItsMinimum() throws Exception {
    // With the drawer open the pair lies under one more split, and is placed a turn later.
    for (int turns = 0; turns < 10; turns++) {
      int after = turns % 5;
      openSaved(1900, .7);
      if (turns >= 5) SwingUtilities.invokeAndWait(() -> host.showPane("run"));
      drain();
      var captured = new AtomicReference<LayoutStore.Layout>();
      SwingUtilities.invokeAndWait(() -> captured.set(capture()));
      SwingUtilities.invokeAndWait(() -> {
        apply(captured.get());
        narrowAfter(after);
      });
      drain();
      SwingUtilities.invokeAndWait(() -> assertPlaced(.7));
      assertWideningBringsBack(.7);
    }
  }

  @Test
  void aResizeRightAfterAPaneIsRestoredKeepsThePreviewItsMinimum() throws Exception {
    for (int turns = 0; turns < 5; turns++) {
      int after = turns;
      openSaved(1900, .7);
      SwingUtilities.invokeAndWait(() -> host.maximizePane("editor"));
      drain();
      SwingUtilities.invokeAndWait(() -> {
        host.restorePane("editor");
        // After the host's own turn, which lays the restored window out.
        SwingUtilities.invokeLater(() -> narrowAfter(after));
      });
      drain();
      SwingUtilities.invokeAndWait(() -> assertPlaced(.7));
      assertWideningBringsBack(.7);
    }
  }

  /// Narrows the window `turns` turns of the event queue from now.
  private void narrowAfter(int turns) {
    if (turns > 0) {
      SwingUtilities.invokeLater(() -> narrowAfter(turns - 1));
      return;
    }
    frame.setSize(1100, 700);
    frame.validate();
  }

  private JSplitPane splitAround(String id) {
    return (JSplitPane) SwingUtilities.getAncestorOfClass(JSplitPane.class, pane(id));
  }

  private Component group(String id) {
    return SwingUtilities.getAncestorOfClass(DockedTabbedPanel.class, pane(id));
  }

  /// A drag of `split`'s divider by `dx` pixels.
  private static void drag(JSplitPane split, int dx) {
    mouse(split, MouseEvent.MOUSE_PRESSED, 0);
    mouse(split, MouseEvent.MOUSE_DRAGGED, dx);
    split.validate();
    mouse(split, MouseEvent.MOUSE_RELEASED, 0);
  }

  private void openSaved(int width, double share) throws Exception {
    openSaved(width, share, DockAreaTest.registry(new ToolWindow("site", "Site", "folder")));
  }

  /// Opens a host anew with a saved editor share, as a site opens with the sizes it remembers.
  private void openSaved(int width, double share, PaneRegistry panes) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      host.dispose();
      frame.dispose();
      create(panes);
      host.sizes(
          new PaneLayout.Sizes(
              DockOverlay.px("layout-site-width"),
              DockOverlay.px("dock-properties-width"),
              share,
              PaneLayout.BOTTOM_SHARE));
      show(width, 700);
    });
    drain();
  }

  private static PaneRegistry panesWithPlan() {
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
    return panes;
  }

  /// Sizes the window and waits until it holds. The window system confirms a size later, and a late
  /// confirmation of an earlier one, which restoring a layout asks for, can undo this one.
  private void resize(int width) throws Exception {
    var held = new int[1];
    for (int attempt = 0; attempt < 40 && held[0] < 2; attempt++) {
      SwingUtilities.invokeAndWait(() -> {
        if (frame.getWidth() != width) held[0] = 0;
        frame.setSize(width, 700);
        frame.validate();
      });
      drain();
      Thread.sleep(50);
      drain();
      SwingUtilities.invokeAndWait(() -> held[0] = frame.getWidth() == width ? held[0] + 1 : 0);
    }
    assertEquals(2, held[0], "the window took the width " + width);
  }

  /// The library places its dividers over several turns of the event queue.
  private static void drain() throws Exception {
    for (int i = 0; i < 4; i++) settle();
  }

  private JSplitPane pair() {
    for (var parent = pane("view3d").getParent(); parent != null; parent = parent.getParent())
      if (parent instanceof JSplitPane split
          && SwingUtilities.isDescendingFrom(pane("editor"), split)) return split;
    throw new AssertionError("Missing the editor and preview split");
  }

  private int extent() {
    var split = pair();
    return (split.getOrientation() == JSplitPane.VERTICAL_SPLIT
            ? split.getHeight()
            : split.getWidth())
        - split.getDividerSize();
  }

  /// The divider stands where `share` fits at this size, so a preview beside the editor has its
  /// minimum wherever there is room for both.
  private void assertPlaced(double share) {
    int extent = extent();
    boolean stacked = pair().getOrientation() == JSplitPane.VERTICAL_SPLIT;
    int preview = extent - pair().getDividerLocation();
    assertTrue(
        stacked || preview >= PaneLayout.minimumPreview(false),
        "preview " + preview + " of " + extent);
    assertEquals(
        PaneLayout.editorShare(share, extent, stacked, false) * extent,
        pair().getDividerLocation(),
        UIScale.scale(2),
        "editor of " + extent);
  }

  private void assertLimited(double share) {
    assertTrue(
        PaneLayout.editorShare(share, extent(), false, false) < share - .05,
        "the share is limited in " + extent());
    assertPlaced(share);
  }

  private void assertWideningBringsBack(double share) throws Exception {
    resize(1900);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(share, host.sizes().editor(), "the chosen share");
      assertEquals(share * extent(), pair().getDividerLocation(), UIScale.scale(2));
    });
  }

  /// Queues a fit, with the pair's divider where the library can leave one for it to correct.
  ///
  /// @return that location
  private int queueAFitOverARawPosition() {
    host.sizes(host.sizes());
    pair().setDividerLocation(pair().getDividerLocation() - 100);
    pair().validate();
    return pair().getDividerLocation();
  }

  /// A drag of the pair's divider. The divider follows the pointer, so the release is over the same
  /// point of it as the press.
  private void drag(int dx) {
    mouse(MouseEvent.MOUSE_PRESSED, 0);
    mouse(MouseEvent.MOUSE_DRAGGED, dx);
    pair().validate();
    mouse(MouseEvent.MOUSE_RELEASED, 0);
  }

  private void dragAndBack() {
    mouse(MouseEvent.MOUSE_PRESSED, 0);
    mouse(MouseEvent.MOUSE_DRAGGED, -20);
    pair().validate();
    // The divider is 20 back now, so this puts the pointer over where the press was.
    mouse(MouseEvent.MOUSE_DRAGGED, 20);
    pair().validate();
    mouse(MouseEvent.MOUSE_RELEASED, 0);
  }

  /// Where the pair's divider starts, from the split's left edge.
  private int dividerX() {
    return ((BasicSplitPaneUI) pair().getUI()).getDivider().getX();
  }

  /// A mouse event on the pair's divider, `dx` pixels right of where a drag began.
  private void mouse(int id, int dx) {
    mouse(pair(), id, dx);
  }

  private static void mouse(JSplitPane split, int id, int dx) {
    var divider = ((BasicSplitPaneUI) split.getUI()).getDivider();
    divider.dispatchEvent(
        new MouseEvent(
            divider,
            id,
            System.currentTimeMillis(),
            InputEvent.BUTTON1_DOWN_MASK,
            3 + dx,
            50,
            1,
            false,
            MouseEvent.BUTTON1));
  }

  private void choosePair(PaneResize mode) {
    for (int i = 0; i < 8 && mode.current() != pair(); i++) resizeKey(mode, KeyEvent.VK_TAB);
    assertEquals(pair(), mode.current());
  }

  private void resizeKey(PaneResize mode, int code) {
    mode.dispatchKeyEvent(
        new KeyEvent(host, KeyEvent.KEY_PRESSED, 0, 0, code, KeyEvent.CHAR_UNDEFINED));
    frame.validate();
  }

  private LayoutStore.Layout capture() {
    try {
      return host.captureLayout();
    } catch (IOException failure) {
      throw new java.io.UncheckedIOException(failure);
    }
  }

  private void apply(LayoutStore.Layout layout) {
    try {
      host.applyLayout(layout);
    } catch (IOException failure) {
      throw new java.io.UncheckedIOException(failure);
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
