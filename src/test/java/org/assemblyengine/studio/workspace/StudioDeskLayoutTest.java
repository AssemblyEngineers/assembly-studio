package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.theme.StudioTheme.px;
import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.await;
import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.onEdt;
import static org.assemblyengine.studio.workspace.StudioDeskTest.assertPaneWidth;
import static org.assemblyengine.studio.workspace.StudioDeskTest.assertRailWidth;
import static org.assemblyengine.studio.workspace.StudioDeskTest.workWidth;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.event.ActionEvent;
import java.awt.event.ComponentEvent;
import java.awt.event.FocusEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.accessibility.AccessibleRole;
import javax.accessibility.AccessibleState;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.Action;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JRootPane;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTree;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.BasicSplitPaneUI;
import javax.swing.text.JTextComponent;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.dock.DockActions;
import org.assemblyengine.studio.workspace.dock.PaneLayout;
import org.assemblyengine.studio.workspace.dock.PaneResize;
import org.assemblyengine.studio.workspace.findings.FindingsTestHooks;
import org.assemblyengine.studio.workspace.inspector.FindingCopy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class StudioDeskLayoutTest {
  private WorkspaceView owner;

  @AfterEach
  void dispose() throws Exception {
    if (owner != null) SwingUtilities.invokeAndWait(owner::dispose);
  }

  @Test
  void planKeepsItsTaskSlotWhenResizeMovesTheInspector() throws Exception {
    var root = mountDesk();
    await("saved plan catalog", () -> owner.unavailableReason("go.newest-plan") == null);
    SwingUtilities.invokeAndWait(() -> {
      resize(root, 960, 900);
      owner.run("go.newest-plan");
    });
    await("saved plan is displayed", () -> owner.previewData().displayedPlan() != null);
    SwingUtilities.invokeAndWait(() -> owner.run("studio.review-plan"));

    assertPlanFit(root, 960, false, 0);
    assertPlanFit(root, 1920, false, px("dock-properties-width"));
    SwingUtilities.invokeAndWait(() -> owner.run("view.workspace-labels"));
    assertPlanFit(root, 1920, true, px("dock-properties-width"));
    assertPlanFit(root, 960, true, 0);
  }

  private void assertPlanFit(JRootPane root, int width, boolean labeled, int inspector)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> resize(root, width, 900));
    SwingUtilities.invokeAndWait(() -> {
      layout(root);
      var dock = owner.dockHost();
      int rail = assertRailWidth(owner, labeled);
      int plan = px("layout-plan-width");
      int gap = px("pane-gap");
      // The last gap is the one the cards keep from the window's right edge.
      int expectedWorkWidth =
          width - rail - plan - gap - (inspector > 0 ? inspector + gap : 0) - gap;
      assertEquals("plan", dock.selectedTaskPane());
      assertEquals(plan, owner.planPane().getWidth());
      assertPaneWidth(owner, "inspector", inspector);
      assertFalse(dock.isOpen("editor"));
      assertTrue(dock.isOpen("view3d"));
      assertEquals(expectedWorkWidth, workWidth(owner.view3dPane()), "Work area at " + width);
      assertEquals(expectedWorkWidth, owner.view3dPane().getWidth(), "Preview at " + width);
    });
  }

  @Test
  void comparisonUsesTheRemainingCenterAndRecoversItsSavedShare() throws Exception {
    var root = mountDesk();
    await("demo site is loaded", () -> !owner.loading());
    SwingUtilities.invokeAndWait(() -> {
      resize(root, 960, 640);
      owner.run("view.review");
      owner.run("view.editor");
      // Supply a local file comparison through the editor's review entry point.
      owner.editorPanel().reviewDiff(new DiffView("plots/east.ae", "before\n", "after\n"));
      assertTrue(owner.editorPanel().comparing());
      layout(root);
      assertComparisonFits(root, false);
      owner.run("view.workspace-labels");
      layout(root);
      assertComparisonFits(root, true);
    });
  }

  private void assertComparisonFits(JRootPane root, boolean labeled) {
    int gap = px("pane-gap");
    // The second gap is the one the cards keep from the window's right edge.
    int frameWidth = assertRailWidth(owner, labeled) + px("layout-task-width") + 2 * gap;
    int sourceMinimum = px("dock-editor-min-width");
    int previewMinimum = px("layout-preview-compact-min-width");
    // The comparison switches one pixel below the room needed for both minima and their line.
    assertReviewFit(root, frameWidth, sourceMinimum + px("pane-line") + previewMinimum - 1, 0);
    assertReviewFit(root, frameWidth, sourceMinimum, previewMinimum);
    assertReviewFit(root, frameWidth, 308, 320);
    assertReviewFit(root, frameWidth, 363, 321);

    var dock = owner.dockHost();
    var defaults = dock.sizes();
    var saved = new PaneLayout.Sizes(defaults.left(), defaults.right(), .60, defaults.bottom());
    dock.sizes(saved);
    assertReviewFit(root, frameWidth, 364, 320);
    assertReviewFit(root, frameWidth, 608, 406);
    assertEquals(saved, dock.sizes());
    dock.sizes(defaults);
  }

  private void assertReviewFit(JRootPane root, int frameWidth, int source, int preview) {
    // Source and preview share the work region, so a hairline parts them.
    int expectedWorkWidth = source + preview + (preview > 0 ? px("pane-line") : 0);
    int width = frameWidth + expectedWorkWidth;
    resize(root, width, 640);
    var dock = owner.dockHost();
    assertEquals("review", dock.selectedTaskPane());
    assertPaneWidth(owner, "review", px("layout-task-width"));
    assertTrue(dock.isOpen("editor"));
    assertEquals(expectedWorkWidth, workWidth(owner.editorPanel()), "Work area at " + width);
    assertEquals(source, owner.editorPanel().getWidth(), "Source at " + width);
    assertEquals(preview > 0, dock.isOpen("view3d"), "Preview at " + width);
    if (preview > 0) assertEquals(preview, owner.view3dPane().getWidth(), "Preview at " + width);
  }

  @Test
  void onlyAKeptKeyboardStepChangesTheShareOfALimitedSplit() throws Exception {
    var root = mountDesk();
    await("demo site is loaded", () -> !owner.loading());
    SwingUtilities.invokeAndWait(() -> {
      var dock = owner.dockHost();
      var defaults = dock.sizes();
      var chosen = new PaneLayout.Sizes(defaults.left(), defaults.right(), .9, defaults.bottom());
      dock.sizes(chosen);
      resize(root, 1440, 900);

      var back = PaneResize.start(dock, text -> {}, () -> {});
      resizeKey(back, KeyEvent.VK_ESCAPE);
      assertEquals(chosen, dock.sizes(), "Escape with no step");

      var none = PaneResize.start(dock, text -> {}, () -> {});
      resizeKey(none, KeyEvent.VK_ENTER);
      assertEquals(chosen, dock.sizes(), "Return with no step");

      var kept = PaneResize.start(dock, text -> {}, () -> {});
      var pair = choosePair(kept);
      int limited = pair.getDividerLocation();
      resizeKey(kept, KeyEvent.VK_LEFT);
      assertEquals(chosen, dock.sizes(), "not yet kept");
      resizeKey(kept, KeyEvent.VK_ENTER);
      assertTrue(pair.getDividerLocation() < limited);
      assertEquals(
          pair.getDividerLocation() / (double) (pair.getWidth() - pair.getDividerSize()),
          dock.sizes().editor(),
          1e-9);
    });
  }

  /// A step on one divider changes the room of those inside it, which keeps the share or width each
  /// was given.
  @Test
  void keyboardStepsOnEveryDividerAreAllKeptOrAllPutBack() throws Exception {
    var root = mountDesk();
    await("demo site is loaded", () -> !owner.loading());
    SwingUtilities.invokeAndWait(() -> {
      var dock = owner.dockHost();
      resize(root, 1600, 900);
      owner.run("view.pin-inspector");
      dock.showPane("run");
      layout(root);
      var splits = PaneResize.dividers(owner);
      assertEquals(4, splits.size(), "the task slot, pair, right column and drawer dividers");
      var before = dock.sizes();
      // Swing shares out new room by a split's weight only once the split has painted.
      var image = new BufferedImage(1600, 900, BufferedImage.TYPE_INT_ARGB);
      var graphics = image.createGraphics();
      root.paint(graphics);
      graphics.dispose();
      layout(root);
      for (int end : List.of(KeyEvent.VK_ESCAPE, KeyEvent.VK_ENTER)) {
        var at = splits.stream().map(JSplitPane::getDividerLocation).toList();
        var mode = PaneResize.start(dock, text -> {}, () -> {});
        var given = new LinkedHashMap<JSplitPane, Double>();
        // The pair first, so that every later step changes its room.
        var pair = choosePair(mode);
        given.put(pair, step(mode, pair));
        for (int i = 0; i < splits.size(); i++) {
          resizeKey(mode, KeyEvent.VK_TAB);
          var split = mode.current();
          if (split != pair) given.put(split, step(mode, split));
        }
        given.forEach((split, value) ->
            assertEquals(value, shown(split), split == pair ? .01 : 1, "stays where stepped"));
        resizeKey(mode, end);
        layout(root);
        if (end == KeyEvent.VK_ESCAPE) {
          assertEquals(before, dock.sizes());
          assertEquals(
              at, splits.stream().map(JSplitPane::getDividerLocation).toList(), "put back");
        } else {
          given.forEach((split, value) -> {
            assertNotEquals(sizeGiven(before, split), value, "stepped");
            assertEquals(value, sizeGiven(dock.sizes(), split), 1e-9, "kept");
          });
        }
      }
    });
  }

  private double step(PaneResize mode, JSplitPane split) {
    int key =
        split.getOrientation() == JSplitPane.VERTICAL_SPLIT
            ? KeyEvent.VK_UP
            : isTaskSlot(split) ? KeyEvent.VK_RIGHT : KeyEvent.VK_LEFT;
    int before = split.getDividerLocation();
    for (int i = 0; i < 3; i++) {
      resizeKey(mode, key);
      // A window lays out what is inside a moved divider, and nothing above it.
      layout(split);
    }
    assertNotEquals(before, split.getDividerLocation(), "moved");
    return shown(split);
  }

  private double shown(JSplitPane split) {
    int extent =
        (split.getOrientation() == JSplitPane.HORIZONTAL_SPLIT
                ? split.getWidth()
                : split.getHeight())
            - split.getDividerSize();
    int location = split.getDividerLocation();
    if (split.getOrientation() == JSplitPane.VERTICAL_SPLIT) return 1 - location / (double) extent;
    if (isPair(split)) return location / (double) extent;
    return isTaskSlot(split) ? location : extent - location;
  }

  private double sizeGiven(PaneLayout.Sizes sizes, JSplitPane split) {
    if (split.getOrientation() == JSplitPane.VERTICAL_SPLIT) return sizes.bottom();
    if (isPair(split)) return sizes.editor();
    return isTaskSlot(split) ? sizes.left() : sizes.right();
  }

  private boolean isPair(JSplitPane split) {
    return split.getOrientation() == JSplitPane.HORIZONTAL_SPLIT
        && SwingUtilities.isDescendingFrom(owner.editorPanel(), split.getLeftComponent())
        && SwingUtilities.isDescendingFrom(owner.view3dPane(), split.getRightComponent())
        && !SwingUtilities.isDescendingFrom(owner.view3dPane(), split.getLeftComponent());
  }

  private boolean isTaskSlot(JSplitPane split) {
    return SwingUtilities.isDescendingFrom(owner.editorPanel(), split.getRightComponent());
  }

  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void aDragDuringAKeyboardResizeStandsOverTheStep() throws Exception {
    var frame =
        onEdt(() -> {
          owner = open(Theme.DARK);
          var window = new JFrame("Pane drag and step test");
          window.setAutoRequestFocus(false);
          window.setContentPane(owner);
          window.setSize(1440, 900);
          window.setVisible(true);
          return window;
        });
    try {
      await("demo site is loaded", () -> !owner.loading());
      var mode = new PaneResize[1];
      var pair = new JSplitPane[1];
      var dragged = new double[1];
      SwingUtilities.invokeAndWait(() -> {
        frame.validate();
        mode[0] = PaneResize.start(owner.dockHost(), text -> {}, () -> {});
        pair[0] = choosePair(mode[0]);
        resizeKey(mode[0], KeyEvent.VK_LEFT);
      });
      SwingUtilities.invokeAndWait(() -> {
        pair[0].validate();
        var divider = ((BasicSplitPaneUI) pair[0].getUI()).getDivider();
        post(divider, MouseEvent.MOUSE_PRESSED, 3);
        post(divider, MouseEvent.MOUSE_DRAGGED, -97);
      });
      SwingUtilities.invokeAndWait(() -> {
        pair[0].validate();
        post(((BasicSplitPaneUI) pair[0].getUI()).getDivider(), MouseEvent.MOUSE_RELEASED, 3);
      });
      SwingUtilities.invokeAndWait(() -> {
        dragged[0] = owner.dockHost().sizes().editor();
        resizeKey(mode[0], KeyEvent.VK_ENTER);
        assertEquals(dragged[0], owner.dockHost().sizes().editor());
      });
    } finally {
      SwingUtilities.invokeAndWait(frame::dispose);
    }
  }

  /// The desk records a drag only while the pointer's own event is being dispatched, so the drag
  /// goes through the event queue of a shown window.
  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void escapeUndoesAMouseDragMadeWhileResizingPanes() throws Exception {
    var frame =
        onEdt(() -> {
          owner = open(Theme.DARK);
          var window = new JFrame("Pane resize test");
          window.setAutoRequestFocus(false);
          window.setContentPane(owner);
          window.setSize(1440, 900);
          window.setVisible(true);
          return window;
        });
    try {
      await("demo site is loaded", () -> !owner.loading());
      var mode = new PaneResize[1];
      var pair = new JSplitPane[1];
      var at = new int[1];
      var saved = new PaneLayout.Sizes[1];
      SwingUtilities.invokeAndWait(() -> {
        var dock = owner.dockHost();
        var defaults = dock.sizes();
        dock.sizes(new PaneLayout.Sizes(defaults.left(), defaults.right(), .5, defaults.bottom()));
      });
      SwingUtilities.invokeAndWait(() -> {
        frame.validate();
        saved[0] = owner.dockHost().sizes();
        mode[0] = PaneResize.start(owner.dockHost(), text -> {}, () -> {});
        pair[0] = choosePair(mode[0]);
        at[0] = pair[0].getDividerLocation();
        var divider = ((BasicSplitPaneUI) pair[0].getUI()).getDivider();
        post(divider, MouseEvent.MOUSE_PRESSED, 3);
        post(divider, MouseEvent.MOUSE_DRAGGED, -97);
      });
      SwingUtilities.invokeAndWait(() -> {
        // The release is read against where the divider now is. The split is its own validate
        // root, so validating the window would not lay it out.
        pair[0].validate();
        post(((BasicSplitPaneUI) pair[0].getUI()).getDivider(), MouseEvent.MOUSE_RELEASED, 3);
      });
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(pair[0].getDividerLocation() < at[0], "dragged");
        assertNotEquals(saved[0], owner.dockHost().sizes(), "the drag was recorded");
        resizeKey(mode[0], KeyEvent.VK_ESCAPE);
        assertEquals(saved[0], owner.dockHost().sizes());
      });
      SwingUtilities.invokeAndWait(() -> {
        pair[0].validate();
        assertEquals(at[0], pair[0].getDividerLocation());
      });
    } finally {
      SwingUtilities.invokeAndWait(frame::dispose);
    }
  }

  /// Swing puts a released divider back at the pixel the pointer left it, which after a window
  /// resize is another share. A press and release chooses nothing.
  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void aClickThatSpansAWindowResizeChoosesNothing() throws Exception {
    var frame =
        onEdt(() -> {
          owner = open(Theme.DARK);
          var window = new JFrame("Pane click test");
          window.setAutoRequestFocus(false);
          window.setContentPane(owner);
          window.setSize(1440, 900);
          window.setVisible(true);
          return window;
        });
    try {
      await("demo site is loaded", () -> !owner.loading());
      var pair = new JSplitPane[1];
      var saved = new PaneLayout.Sizes[1];
      SwingUtilities.invokeAndWait(() -> {
        var dock = owner.dockHost();
        var defaults = dock.sizes();
        dock.sizes(new PaneLayout.Sizes(defaults.left(), defaults.right(), .5, defaults.bottom()));
        frame.validate();
        var mode = PaneResize.start(dock, text -> {}, () -> {});
        pair[0] = choosePair(mode);
        mode.finish(false);
        saved[0] = dock.sizes();
        post(((BasicSplitPaneUI) pair[0].getUI()).getDivider(), MouseEvent.MOUSE_PRESSED, 3);
      });
      SwingUtilities.invokeAndWait(() -> {
        frame.setSize(1700, 900);
        frame.validate();
      });
      await("the window is resized", () -> owner.dockHost().component().getWidth() > 1600);
      SwingUtilities.invokeAndWait(() -> {
        frame.validate();
        post(((BasicSplitPaneUI) pair[0].getUI()).getDivider(), MouseEvent.MOUSE_RELEASED, 3);
      });
      // The release asks for layout, and the test leaves it to the event queue as the app does.
      SwingUtilities.invokeAndWait(() -> {});
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(saved[0], owner.dockHost().sizes());
        int extent = pair[0].getWidth() - pair[0].getDividerSize();
        assertEquals(.5 * extent, pair[0].getDividerLocation(), 1, "back where the share puts it");
      });
    } finally {
      SwingUtilities.invokeAndWait(frame::dispose);
    }
  }

  private static void post(Component divider, int id, int x) {
    Toolkit.getDefaultToolkit()
        .getSystemEventQueue()
        .postEvent(
            new MouseEvent(
                divider,
                id,
                System.currentTimeMillis(),
                InputEvent.BUTTON1_DOWN_MASK,
                x,
                50,
                1,
                false,
                MouseEvent.BUTTON1));
  }

  /// Tabs to the divider between the editor and the preview.
  private JSplitPane choosePair(PaneResize mode) {
    for (int i = 0; i < PaneResize.dividers(owner).size(); i++) {
      var split = mode.current();
      if (split.getOrientation() == JSplitPane.HORIZONTAL_SPLIT
          && SwingUtilities.isDescendingFrom(owner.editorPanel(), split.getLeftComponent())
          && SwingUtilities.isDescendingFrom(owner.view3dPane(), split.getRightComponent())
          && !SwingUtilities.isDescendingFrom(owner.view3dPane(), split.getLeftComponent()))
        return split;
      resizeKey(mode, KeyEvent.VK_TAB);
    }
    throw new AssertionError("Missing the editor and preview divider");
  }

  private void resizeKey(PaneResize mode, int code) {
    mode.dispatchKeyEvent(
        new KeyEvent(owner, KeyEvent.KEY_PRESSED, 0, 0, code, KeyEvent.CHAR_UNDEFINED));
  }

  private JRootPane mountDesk() throws Exception {
    return onEdt(() -> {
      owner = open(Theme.DARK);
      var root = new JRootPane();
      root.setContentPane(owner);
      return root;
    });
  }

  @Test
  void inspectorPinButtonDescribesAndPerformsItsCurrentActionFromTheKeyboard() throws Exception {
    SwingUtilities.invokeAndWait(() -> owner = open(Theme.DARK));
    SwingUtilities.invokeAndWait(() -> {
      resize(owner, 1440, 900);
      owner.run("view.inspector");
      pressEnter(pinButton("Pin", "Pin Inspector on the right"));
      assertTrue(owner.inspectorPinned());
      pinButton("Unpin", "Unpin Inspector");

      resize(owner, 960, 640);
      notifyDeskResized();
      owner.run("view.inspector");
      // The narrow window moved the pane, but the choice still stands, so the button takes it back.
      assertFalse(owner.inspectorPinned());
      pressEnter(pinButton("Unpin", "Unpin Inspector"));
    });
    // The pane did not move, so its button changes with the next refresh of the commands.
    SwingUtilities.invokeAndWait(() -> {
      pressEnter(pinButton("Pin", "Pin Inspector on the right"));
      assertFalse(owner.inspectorPinned());
      assertEquals("inspector", owner.dockHost().selectedTaskPane());
      assertEquals(
          "The Inspector goes on the right when the window is wider.",
          find(owner, JLabel.class, "statusMessage").getText());

      resize(owner, 1440, 900);
      notifyDeskResized();
      assertTrue(owner.inspectorPinned());
      pressEnter(pinButton("Unpin", "Unpin Inspector"));
      assertFalse(owner.inspectorPinned());
    });
  }

  /// The rail sits on the same base surface as the gaps between the cards. A line down its side
  /// runs past the rounded corner of the card beside it, and the gap at the window's right edge is
  /// the desk itself showing through.
  @Test
  void theBaseSurfaceSurroundsTheCardsInEveryTheme() throws Exception {
    inEveryTheme(theme -> {
      var rail = SwingUtilities.getAncestorOfClass(JScrollPane.class, button("view.site"));
      assertNotNull(rail);
      assertBase(theme + " rail edge", rail, rail.getWidth() - 1, 1);
      var desk = owner.dockHost().component();
      int gap = px("pane-gap");
      assertBase(theme + " right edge", desk, desk.getWidth() - gap, gap);
    });
  }

  @Test
  void selectedButtonsOnTheBaseUseTheFillMadeForIt() throws Exception {
    inEveryTheme(theme -> {
      for (var id : List.of("view.site", "view.inspector")) {
        var button = button(id);
        button.setSelected(true);
        // Just inside the left edge at mid height, clear of the icon and the rounded corners.
        assertEquals(
            StudioTheme.color("surface-selected-base").getRGB(),
            strip(button, 1, 1).getRGB(0, button.getHeight() / 2),
            theme + " " + id);
      }
    });
  }

  private void inEveryTheme(Consumer<Theme> check) throws Exception {
    var root = mountDesk();
    SwingUtilities.invokeAndWait(() -> {
      resize(root, 1920, 983);
      try {
        for (var theme : Theme.values()) {
          StudioTheme.install(theme);
          StudioTheme.refreshTree(root);
          layout(root);
          check.accept(theme);
        }
      } finally {
        StudioTheme.install(Theme.DARK);
      }
    });
  }

  private AbstractButton button(String id) {
    var buttons = new ArrayList<AbstractButton>();
    collect(owner, id, buttons);
    return buttons.getFirst();
  }

  private static void assertBase(String place, Component component, int x, int width) {
    var image = strip(component, x, width);
    int base = StudioTheme.color("surface-base").getRGB();
    for (int y = 0; y < image.getHeight(); y++)
      for (int column = 0; column < width; column++)
        assertEquals(base, image.getRGB(column, y), place + " at " + (x + column) + ", " + y);
  }

  /// The columns of a component from `x`, as it paints them.
  private static BufferedImage strip(Component component, int x, int width) {
    var image = new BufferedImage(width, component.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    graphics.translate(-x, 0);
    component.paint(graphics);
    graphics.dispose();
    return image;
  }

  /// The rail switches the task slot, while the Inspector is a pane that shows or hides beside the
  /// work, so its only button is in the toolbar and a press on it toggles the pane.
  @Test
  void theInspectorIsToggledFromTheToolbarAndNotTheRail() throws Exception {
    SwingUtilities.invokeAndWait(() -> owner = open(Theme.DARK));
    SwingUtilities.invokeAndWait(() -> {
      resize(owner, 1440, 900);
      notifyDeskResized();
      var buttons = new ArrayList<AbstractButton>();
      collect(owner, "view.inspector", buttons);
      assertEquals(1, buttons.size(), "one Inspector button");
      var toggle = buttons.getFirst();
      assertTrue(SwingUtilities.isDescendingFrom(toggle, owner.workspaceToolbar()));
      assertEquals("", toggle.getText());
      assertEquals("Inspector", toggle.getAccessibleContext().getAccessibleName());

      owner.run("view.inspector");
      assertTrue(owner.dockHost().isOpen("inspector"));
      assertTrue(toggle.isSelected());

      toggle.doClick(0);
      assertFalse(owner.dockHost().isOpen("inspector"));
      assertFalse(toggle.isSelected());

      toggle.doClick(0);
      assertTrue(owner.dockHost().isOpen("inspector"));
      assertTrue(toggle.isSelected());
    });
  }

  private static void collect(Container root, String name, List<AbstractButton> found) {
    if (root instanceof AbstractButton button && name.equals(button.getName())) found.add(button);
    for (var child : root.getComponents())
      if (child instanceof Container nested) collect(nested, name, found);
  }

  /// A narrow window keeps the Inspector in the task slot. The button must still show the choice
  /// and take it back, or a held Inspector would offer no way out beside it.
  @Test
  void aPinWaitingForAWiderWindowCanBeTakenBackFromItsButton() throws Exception {
    SwingUtilities.invokeAndWait(() -> owner = open(Theme.DARK));
    SwingUtilities.invokeAndWait(() -> {
      resize(owner, 960, 640);
      owner.run("view.inspector");
      pressEnter(pinButton("Pin", "Pin Inspector on the right"));
    });
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(owner.inspectorPinned(), "there is no room on the right");
      assertTrue(owner.isActionSelected("view.pin-inspector"));
      pressEnter(pinButton("Unpin", "Unpin Inspector"));
    });
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(owner.isActionSelected("view.pin-inspector"));
      pinButton("Pin", "Pin Inspector on the right");
    });
  }

  @Test
  void theFollowToggleShowsOnlyWhilePinnedAndShowsTheStateTheMenuChecks() throws Exception {
    SwingUtilities.invokeAndWait(() -> owner = open(Theme.DARK));
    SwingUtilities.invokeAndWait(() -> {
      resize(owner, 1440, 900);
      owner.run("view.inspector");
      assertNull(
          StudioDeskTest.find(owner, AbstractButton.class, "view.inspector-follow"),
          "not pinned yet");
      pressEnter(pinButton("Pin", "Pin Inspector on the right"));
    });
    SwingUtilities.invokeAndWait(() -> {
      var follow = find(owner, AbstractButton.class, "view.inspector-follow");
      var context = follow.getAccessibleContext();
      assertEquals("Inspector follows selection", context.getAccessibleName());
      assertEquals(AccessibleRole.TOGGLE_BUTTON, context.getAccessibleRole());
      assertFalse(follow.isSelected(), "pinning holds the element");
      pressEnter(follow);
      assertTrue(owner.isActionSelected("view.inspector-follow"));
    });
    SwingUtilities.invokeAndWait(() -> {
      var follow = find(owner, AbstractButton.class, "view.inspector-follow");
      assertTrue(follow.isSelected());
      assertTrue(
          follow.getAccessibleContext().getAccessibleStateSet().contains(AccessibleState.CHECKED));
      pressEnter(pinButton("Unpin", "Unpin Inspector"));
    });
    SwingUtilities.invokeAndWait(() ->
        assertNull(
            StudioDeskTest.find(owner, AbstractButton.class, "view.inspector-follow"), "unpinned"));
  }

  @Test
  void choosingTheFindingsTabAgainReturnsToWhereThePersonWas() throws Exception {
    SwingUtilities.invokeAndWait(() -> owner = open(Theme.DARK));
    try (var focus = new GrantingFocus()) {
      SwingUtilities.invokeAndWait(() -> {
        resize(owner, 1440, 900);
        var findings = owner.allFindings();
        owner.dockHost().focusPane("findings");
        assertEquals(FindingsTestHooks.listFocusTarget(findings), focus.granted);
        // The person moves to the filter, looks at Run, then chooses Findings again.
        var control = comboIn(FindingsTestHooks.surface(findings));
        for (var listener : control.getFocusListeners())
          listener.focusGained(new FocusEvent(control, FocusEvent.FOCUS_GAINED));
        owner.dockHost().focusPane("run");
        owner.dockHost().focusPane("findings");
        assertEquals(control, focus.granted);
      });
    }
  }

  private static Component comboIn(Component root) {
    if (root instanceof JComboBox<?>) return root;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = comboIn(child);
        if (found != null) return found;
      }
    return null;
  }

  private static final class GrantingFocus extends DefaultKeyboardFocusManager
      implements FocusReturn.Grants, AutoCloseable {
    private final KeyboardFocusManager previous = getCurrentKeyboardFocusManager();
    private Component granted;

    GrantingFocus() {
      setCurrentKeyboardFocusManager(this);
    }

    @Override
    public void grant(Component target) {
      granted = target;
    }

    @Override
    public void close() {
      setCurrentKeyboardFocusManager(previous);
    }
  }

  private AbstractButton pinButton(String label, String help) {
    var button = find(owner, AbstractButton.class, "view.pin-inspector");
    assertTrue(button.isFocusable());
    assertTrue(Buttons.acts(button));
    assertEquals(label, button.getText());
    assertEquals(label, button.getAccessibleContext().getAccessibleName());
    assertEquals(help, button.getToolTipText());
    assertEquals(help, button.getAccessibleContext().getAccessibleDescription());
    return button;
  }

  private static void pressEnter(AbstractButton button) {
    for (var stroke :
        List.of(
            KeyStroke.getKeyStroke("pressed ENTER"), KeyStroke.getKeyStroke("released ENTER"))) {
      Object key = button.getInputMap(JComponent.WHEN_FOCUSED).get(stroke);
      Action action = button.getActionMap().get(key);
      assertNotNull(action);
      action.actionPerformed(new ActionEvent(button, 0, key.toString()));
    }
  }

  private void notifyDeskResized() {
    var desk = owner.dockHost().component();
    var resized = new ComponentEvent(desk, ComponentEvent.COMPONENT_RESIZED);
    for (var listener : desk.getComponentListeners()) listener.componentResized(resized);
    layout(owner);
  }

  @Test
  void selectingAnotherElementLeavesBothWorkSurfacesInPlace() throws Exception {
    openProfile(Theme.DARK);
    SwingUtilities.invokeAndWait(() -> {
      var before = workBounds(owner);
      for (String element : new String[] {null, "platform_deck"}) {
        owner.selectElementForTest(element);
        layout(owner);
        assertEquals(element, owner.selectedElementForTest());
        assertEquals(before, workBounds(owner));
      }
    });
  }

  private static List<Rectangle> workBounds(WorkspaceView owner) {
    return List.of(boundsIn(owner.editorPanel(), owner), boundsIn(owner.view3dPane(), owner));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void switcherFitsOnTheFirstLayoutInBothDirections(Theme theme) throws Exception {
    openProfile(theme);
    SwingUtilities.invokeAndWait(() -> {
      var desk = (StudioDesk) owner.dockHost();
      var sizes = new PaneLayout.Sizes(desk.sizes().left(), desk.sizes().right(), .51, .3);
      desk.sizes(sizes);
      resize(owner, 1440, 900);
      int originalEditorWidth = owner.editorPanel().getWidth();
      int originalTop = topOfWork(owner);
      assertTrue(desk.isOpen("view3d"));
      paint(owner, "desk-wide-" + theme.id());
      for (var width : List.of(960, 1000)) {
        resize(owner, width, width == 960 ? 640 : 680);
        assertSwitcher(owner, false);
        assertTrue(topOfWork(owner) > originalTop);
        assertEquals("inspector", desk.selectedTaskPane());
        assertFalse(desk.isOpen("view3d"));
        paint(owner, "desk-compact-" + width + "-" + theme.id());

        find(owner, AbstractButton.class, DockActions.focusId("view3d")).doClick(0);
        layout(owner);
        assertSwitcher(owner, true);
        assertFalse(desk.isOpen("editor"));
        assertEquals(ViewMode.PROFILE, owner.view3dPane().mode());
        assertTrue(owner.view3dPane().getWidth() > originalEditorWidth);
        find(owner, AbstractButton.class, "view.editor").doClick(0);
        layout(owner);
        assertSwitcher(owner, false);

        resize(owner, 1280, 800);
        assertTrue(desk.isOpen("view3d"));
        assertTrue(desk.isOpen("editor"));
        assertEquals(originalTop, topOfWork(owner));
        assertEquals(sizes, desk.sizes());
        paint(owner, "desk-return-" + width + "-" + theme.id());
        resize(owner, 1440, 900);
        assertEquals(originalEditorWidth, owner.editorPanel().getWidth());
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void compactFindingsDetailCanScrollToBothActions(Theme theme) throws Exception {
    openProfile(theme);
    SwingUtilities.invokeAndWait(() -> {
      owner.run("view.findings");
      assertEquals(
          List.of("2 errors", "1 warning"), FindingsTestHooks.countChips(owner.allFindings()));
      var pane = FindingsTestHooks.surface(owner.allFindings());
      find(pane, JList.class, null).setSelectedIndex(0);
      for (var width : List.of(960, 1024)) {
        resize(owner, width, width == 960 ? 640 : 680);
        assertFindingActions(pane);
        paint(owner, "desk-findings-" + width + "-" + theme.id());
      }
    });
  }

  @Test
  void drawerFitReversesAtTheSameHeightAndClearsWhenClosed() throws Exception {
    openProfile(Theme.DARK);
    SwingUtilities.invokeAndWait(() -> {
      var desk = (StudioDesk) owner.dockHost();
      owner.run("view.runs");
      resize(owner, 960, 640);
      var resizeDrawer = drawerResizeItem();
      assertTrue(Buttons.acts(resizeDrawer));
      resizeDrawer.doClick(0);
      assertTrue(desk.bottomExpanded());
      assertEquals("Expand or restore drawer", resizeDrawer.getText());
      resizeDrawer.doClick(0);
      assertFalse(desk.bottomExpanded());
      var body = find(desk, JSplitPane.class, null);
      // The drawer shares the work region, so a hairline parts it from the work above.
      int minSplitHeight =
          640
              - body.getHeight()
              + StudioTheme.px("layout-preview-min-height")
              + StudioTheme.px("drawer-min-height")
              + StudioTheme.px("pane-line");
      for (int i = 0; i < 2; i++) {
        resize(owner, 960, minSplitHeight - 1);
        assertTrue(desk.bottomExpanded());
        assertEquals("run", desk.selectedDrawerPane());
        assertFalse(desk.isOpen("editor"));
        var unavailable = drawerResizeItem();
        assertFalse(Buttons.acts(unavailable));
        assertEquals("Make the window taller to split the drawer.", unavailable.getToolTipText());
        resize(owner, 960, minSplitHeight);
        assertFalse(desk.bottomExpanded());
        assertEquals("run", desk.selectedDrawerPane());
        assertSwitcher(owner, false);
      }
      resize(owner, 960, minSplitHeight - 1);
      owner.run("studio.close-drawer");
      assertFalse(desk.bottomExpanded());
      assertNull(desk.selectedDrawerPane());
      assertTrue(desk.isOpen("editor"));
      owner.run("view.runs");
      assertTrue(desk.bottomExpanded());
      var escape = KeyStroke.getKeyStroke("ESCAPE");
      var binding = desk.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(escape);
      assertEquals("studio.restore-work", binding);
      var restore = desk.getActionMap().get(binding);
      assertTrue(restore.isEnabled());
      restore.actionPerformed(new ActionEvent(desk, ActionEvent.ACTION_PERFORMED, "Escape"));
      assertFalse(desk.bottomExpanded());
      assertNull(desk.selectedDrawerPane());
      assertTrue(desk.isOpen("editor"));
    });
  }

  private JMenuItem drawerResizeItem() {
    String id = "studio.expand-drawer";
    var command = owner.siteActions().find(id).orElseThrow();
    assertEquals("Expand or restore drawer", owner.paletteActionName(command));
    var item = CellEditorWorkspaceTest.find(MenuBars.build(owner), JMenuItem.class, id);
    assertNotNull(item);
    assertEquals(owner.paletteActionName(command), item.getText());
    return item;
  }

  private static void assertFindingActions(Container pane) {
    var source = find(pane, AbstractButton.class, "designMessageAction");
    var show = find(pane, AbstractButton.class, "designMessageSecondary");
    var details = find(pane, AbstractButton.class, "designMessageDetails");
    assertEquals("Go to source", source.getText());
    assertEquals("Show in view", show.getText());
    var viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, source);
    assertNotNull(viewport);
    var scroll = (JScrollPane) viewport.getParent();
    var controls =
        boundsIn(source, viewport.getView())
            .union(boundsIn(show, viewport.getView()))
            .union(boundsIn(details, viewport.getView()));
    assertTrue(source.isFocusable() && show.isFocusable() && details.isFocusable());
    assertTrue(viewport.getHeight() >= controls.height);
    assertEquals(0, viewport.getViewPosition().y);
    assertTrue(
        viewport.getViewRect().contains(controls), () -> viewport.getViewRect() + " " + controls);
    scroll.getVerticalScrollBar().setValue(scroll.getVerticalScrollBar().getMaximum());
    assertTrue(viewport.getViewPosition().y > 0);
    var copy = find(pane, AbstractButton.class, "designMessageCopy");
    assertTrue(copy.isFocusable());
    assertEquals("Copy details", copy.getAccessibleContext().getAccessibleName());
    assertTrue(viewport.getViewRect().contains(boundsIn(copy, viewport.getView())));
    var row = FindingsTestHooks.row(find(pane, JList.class, null).getSelectedValue());
    var raw = find(pane, JTextComponent.class, "designMessageRaw");
    assertEquals(FindingCopy.details(row.finding()), raw.getText());
    for (var listener : details.getFocusListeners())
      listener.focusGained(new FocusEvent(details, FocusEvent.FOCUS_GAINED));
    assertTrue(viewport.getViewRect().contains(boundsIn(details, viewport.getView())));
    scroll.getVerticalScrollBar().setValue(0);
  }

  private static void assertSwitcher(WorkspaceView owner, boolean previewSelected) {
    var source = find(owner, AbstractButton.class, "view.editor");
    var preview = find(owner, AbstractButton.class, DockActions.focusId("view3d"));
    for (var chip : List.of(source, preview)) {
      var bounds = boundsIn(chip, owner);
      assertTrue(bounds.width > 0 && bounds.height > 0, bounds::toString);
      assertTrue(bounds.y + bounds.height <= topOfWork(owner), bounds::toString);
      for (Container parent = chip.getParent(); parent != owner; parent = parent.getParent())
        assertTrue(
            parent.getBounds().contains(boundsIn(chip, parent.getParent())), bounds::toString);
    }
    assertEquals("Source", source.getAccessibleContext().getAccessibleName());
    assertEquals("Preview", preview.getAccessibleContext().getAccessibleName());
    assertEquals(!previewSelected, source.isSelected());
    assertEquals(previewSelected, preview.isSelected());
  }

  private static int topOfWork(WorkspaceView owner) {
    return boundsIn(owner.extensionPanes().find("inspector").component(), owner).y;
  }

  private static Rectangle boundsIn(Component component, Component ancestor) {
    return SwingUtilities.convertRectangle(component.getParent(), component.getBounds(), ancestor);
  }

  private static void prepareProfile(WorkspaceView owner) {
    resize(owner, 1440, 900);
    var tree = find(owner, JTree.class, null);
    var root = (DefaultMutableTreeNode) tree.getModel().getRoot();
    var nodes = root.breadthFirstEnumeration();
    while (nodes.hasMoreElements()) {
      var row = (DefaultMutableTreeNode) nodes.nextElement();
      if (!"platform_deck".equals(row.toString())) continue;
      var path = new TreePath(row.getPath());
      tree.expandPath(path.getParentPath());
      tree.setSelectionPath(path);
      break;
    }
    assertEquals("platform_deck", owner.selectedElementForTest());
    for (var id :
        List.of(
            "view.inspector",
            "scene.mode-3d",
            "scene.mode-plan",
            "scene.mode-elevation",
            "scene.mode-profile")) owner.run(id);
    assertEquals(ViewMode.PROFILE, owner.view3dPane().mode());
    // The preview has no native showing state in this test, so mode commands also reveal it.
    owner.run("view.editor");
    layout(owner);
  }

  private static void paint(WorkspaceView owner, String name) {
    var image = new BufferedImage(owner.getWidth(), owner.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      owner.printAll(graphics);
    } finally {
      graphics.dispose();
    }
    try {
      var folder = Files.createDirectories(Path.of("app/build/screenshots/workspace"));
      ImageIO.write(image, "png", folder.resolve(name + ".png").toFile());
    } catch (IOException failure) {
      throw new AssertionError(failure);
    }
  }

  private void openProfile(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> owner = open(theme));
    // Select the tree row after the demo's initial open, so the pending file change cannot
    // replace the selection during setup.
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (true) {
      var ready = new FutureTask<>(() -> owner.editorPanel().currentFile());
      SwingUtilities.invokeAndWait(ready);
      var file = ready.get();
      if (Path.of("plots/east.ae").equals(file)) break;
      assertTrue(System.nanoTime() < deadline, "The demo source did not open: " + file);
      Thread.sleep(10);
    }
    SwingUtilities.invokeAndWait(() -> prepareProfile(owner));
  }

  private static WorkspaceView open(Theme theme) {
    StudioTheme.install(theme);
    var previous = WorkspaceView.hostFactory;
    StudioDesk.install();
    try {
      return new WorkspaceView(
          DemoSite.open(Path.of("demo/sites/neotrains-east").toAbsolutePath()));
    } finally {
      WorkspaceView.hostFactory = previous;
    }
  }

  private static void resize(Container panel, int width, int height) {
    panel.setSize(width, height);
    layout(panel);
  }

  private static void layout(Container panel) {
    panel.doLayout();
    for (var child : panel.getComponents())
      if (child.isVisible() && child instanceof Container container) layout(container);
  }

  private static <T extends Container> T find(Container root, Class<T> type, String name) {
    return Objects.requireNonNull(
        StudioDeskTest.find(root, type, name), type.getSimpleName() + " " + name);
  }
}
