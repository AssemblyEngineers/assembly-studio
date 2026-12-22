package org.assemblyengine.studio.workspace.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JComponent;
import javax.swing.JSplitPane;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.BasicSplitPaneUI;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.DockAreaTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PaneResizeTest {
  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @Test
  void tabChoosesADividerArrowsMoveItAndEscapePutsEverySizeBack() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new DockAreaTest.FakeContext();
      var area =
          new DockArea(DockAreaTest.registry(new ToolWindow("site", "Site", "folder")), context);
      try {
        area.setSize(1440, 900);
        area.showPane("run");
        layout(area);
        var said = new ArrayList<String>();
        var ended = new boolean[1];
        var mode = PaneResize.start(area, said::add, () -> ended[0] = true);
        assertNotNull(mode);
        var dividers = PaneResize.dividers(area);
        assertTrue(dividers.size() >= 3, "site, preview and drawer dividers: " + dividers.size());
        var before = locations(dividers);
        assertTrue(said.getLast().startsWith("Resizing panes, divider "), said.getLast());

        var first = mode.current();
        press(mode, area, KeyEvent.VK_TAB, 0);
        assertNotSame(first, mode.current(), "Tab moves to another divider");
        press(mode, area, KeyEvent.VK_TAB, InputEvent.SHIFT_DOWN_MASK);
        assertEquals(first, mode.current(), "Shift+Tab comes back");

        var split = mode.current();
        boolean horizontal = split.getOrientation() == JSplitPane.HORIZONTAL_SPLIT;
        int forward = horizontal ? KeyEvent.VK_RIGHT : KeyEvent.VK_DOWN;
        int start = split.getDividerLocation();
        press(mode, area, forward, 0);
        assertEquals(start + StudioTheme.px("divider-key-step"), split.getDividerLocation());
        press(mode, area, forward, InputEvent.SHIFT_DOWN_MASK);
        assertEquals(start + StudioTheme.px("divider-key-step") + 1, split.getDividerLocation());

        press(mode, area, KeyEvent.VK_ESCAPE, 0);
        assertFalse(mode.active());
        assertTrue(ended[0]);
        assertEquals(before, locations(dividers), "Escape restores the entry sizes");
        assertEquals("Pane sizes put back.", said.getLast());
      } finally {
        area.dispose();
        context.siteActions().close();
      }
    });
  }

  @Test
  void returnKeepsTheSizesAndAnotherKeyEndsTheModeWithoutBeingTaken() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new DockAreaTest.FakeContext();
      var area =
          new DockArea(DockAreaTest.registry(new ToolWindow("site", "Site", "folder")), context);
      try {
        area.setSize(1440, 900);
        layout(area);
        var said = new ArrayList<String>();
        var mode = PaneResize.start(area, said::add, () -> {});
        assertNotNull(mode);
        var split = mode.current();
        boolean horizontal = split.getOrientation() == JSplitPane.HORIZONTAL_SPLIT;
        int back = horizontal ? KeyEvent.VK_LEFT : KeyEvent.VK_UP;
        int across = horizontal ? KeyEvent.VK_UP : KeyEvent.VK_LEFT;
        int start = split.getDividerLocation();
        press(mode, area, across, 0);
        assertEquals(start, split.getDividerLocation(), "an arrow across the divider is refused");
        press(mode, area, back, 0);
        int moved = split.getDividerLocation();
        assertEquals(start - StudioTheme.px("divider-key-step"), moved);
        press(mode, area, KeyEvent.VK_ENTER, 0);
        assertFalse(mode.active());
        assertEquals(moved, split.getDividerLocation());
        assertEquals("Pane sizes kept.", said.getLast());

        var again = PaneResize.start(area, said::add, () -> {});
        var letter = new KeyEvent(area, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_A, 'a');
        assertFalse(again.dispatchKeyEvent(letter), "typing goes on to the window");
        assertFalse(again.active());
      } finally {
        area.dispose();
        context.siteActions().close();
      }
    });
  }

  /// The split-pane host records a divider as it moves, so a keyboard step waits to be kept, and
  /// putting it back must not record where a limited divider stands.
  @Test
  void onlyAKeptStepChangesTheShareOfALimitedDivider() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new DockAreaTest.FakeContext();
      var panes = DockAreaTest.registry(new ToolWindow("site", "Site", "folder"));
      var area = new DockArea(panes, context);
      var editor = panes.find("editor").component();
      try {
        area.sizes(
            new PaneLayout.Sizes(
                DockOverlay.px("layout-site-width"),
                DockOverlay.px("dock-properties-width"),
                .7,
                PaneLayout.BOTTOM_SHARE));
        area.setSize(1300, 900);
        layout(area);
        var none = PaneResize.start(area, text -> {}, () -> {});
        press(none, area, KeyEvent.VK_ENTER, 0);
        assertEquals(.7, area.sizes().editor(), "Return with no step");

        var back = PaneResize.start(area, text -> {}, () -> {});
        var pair = choose(back, area, editor);
        int limited = pair.getDividerLocation();
        assertTrue(limited < .65 * (pair.getWidth() - pair.getDividerSize()), "limited");
        press(back, area, KeyEvent.VK_LEFT, 0);
        assertEquals(.7, area.sizes().editor(), "not yet kept");
        press(back, area, KeyEvent.VK_ESCAPE, 0);
        assertEquals(limited, pair.getDividerLocation());
        assertEquals(.7, area.sizes().editor(), "Escape after a step");

        var kept = PaneResize.start(area, text -> {}, () -> {});
        choose(kept, area, editor);
        press(kept, area, KeyEvent.VK_LEFT, 0);
        press(kept, area, KeyEvent.VK_ENTER, 0);
        assertEquals(
            pair.getDividerLocation() / (double) (pair.getWidth() - pair.getDividerSize()),
            area.sizes().editor(),
            1e-9,
            "Return after a step");
      } finally {
        area.dispose();
        context.siteActions().close();
      }
    });
  }

  /// The split-pane host records a mouse drag as it happens, so Escape gives back the saved sizes
  /// with the positions.
  @Test
  void escapeUndoesAMouseDragMadeDuringTheMode() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new DockAreaTest.FakeContext();
      var panes = DockAreaTest.registry(new ToolWindow("site", "Site", "folder"));
      var area = new DockArea(panes, context);
      var editor = panes.find("editor").component();
      try {
        area.setSize(1300, 900);
        area.sizes(
            new PaneLayout.Sizes(
                DockOverlay.px("layout-site-width"),
                DockOverlay.px("dock-properties-width"),
                .7,
                PaneLayout.BOTTOM_SHARE));
        layout(area);
        var saved = area.sizes();
        var mode = PaneResize.start(area, text -> {}, () -> {});
        var pair = choose(mode, area, editor);
        int at = pair.getDividerLocation();
        var divider = ((BasicSplitPaneUI) pair.getUI()).getDivider();
        mouse(divider, MouseEvent.MOUSE_PRESSED, 3);
        mouse(divider, MouseEvent.MOUSE_DRAGGED, -97);
        layout(area);
        mouse(divider, MouseEvent.MOUSE_RELEASED, 3);
        assertNotEquals(saved, area.sizes(), "the drag was recorded");
        press(mode, area, KeyEvent.VK_ESCAPE, 0);
        assertEquals(saved, area.sizes());
        assertEquals(at, pair.getDividerLocation());
      } finally {
        area.dispose();
        context.siteActions().close();
      }
    });
  }

  /// A host reads a new size revision as an edit, and drops the remembered sizes it is still
  /// reading, so an Escape with nothing to undo gives nothing back.
  @Test
  void escapeWithNothingMovedByHandIsNotASizeEdit() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new DockAreaTest.FakeContext();
      var area =
          new DockArea(DockAreaTest.registry(new ToolWindow("site", "Site", "folder")), context);
      try {
        area.setSize(1440, 900);
        layout(area);
        long revision = area.paneSizeRevision();
        var mode = PaneResize.start(area, text -> {}, () -> {});
        press(mode, area, KeyEvent.VK_ESCAPE, 0);
        assertEquals(revision, area.paneSizeRevision());
      } finally {
        area.dispose();
        context.siteActions().close();
      }
    });
  }

  @Test
  void aDividerMovedAfterTheModeEndedIsRecordedAgain() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new DockAreaTest.FakeContext();
      var panes = DockAreaTest.registry(new ToolWindow("site", "Site", "folder"));
      var area = new DockArea(panes, context);
      var editor = panes.find("editor").component();
      try {
        area.setSize(1900, 900);
        layout(area);
        for (int key : List.of(KeyEvent.VK_ENTER, KeyEvent.VK_ESCAPE)) {
          var mode = PaneResize.start(area, text -> {}, () -> {});
          var pair = choose(mode, area, editor);
          press(mode, area, KeyEvent.VK_LEFT, 0);
          press(mode, area, key, 0);
          pair.setDividerLocation(pair.getDividerLocation() - 30);
          assertEquals(
              pair.getDividerLocation() / (double) (pair.getWidth() - pair.getDividerSize()),
              area.sizes().editor(),
              1e-9);
        }
      } finally {
        area.dispose();
        context.siteActions().close();
      }
    });
  }

  private static void mouse(Component divider, int id, int x) {
    divider.dispatchEvent(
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

  /// Tabs to the divider whose first side is the slot holding `pane`.
  private static JSplitPane choose(PaneResize mode, DockArea area, JComponent pane) {
    for (int i = 0; i < PaneResize.dividers(area).size(); i++) {
      if (mode.current().getLeftComponent() == pane.getParent()) return mode.current();
      press(mode, area, KeyEvent.VK_TAB, 0);
    }
    throw new AssertionError("Missing the divider");
  }

  private static void press(PaneResize mode, JComponent source, int code, int modifiers) {
    assertTrue(
        mode.dispatchKeyEvent(
            new KeyEvent(
                source, KeyEvent.KEY_PRESSED, 0, modifiers, code, KeyEvent.CHAR_UNDEFINED)));
    layout(source);
  }

  private static List<Integer> locations(List<JSplitPane> splits) {
    return splits.stream().map(JSplitPane::getDividerLocation).toList();
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }
}
