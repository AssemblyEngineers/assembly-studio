package org.assemblyengine.studio.workspace.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.swing.JSplitPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.DockAreaTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkspaceLayoutTest {
  @TempDir Path temporary;

  @Test
  void aCompactPinRequestAndResetWinOverRepliesAlreadyOnTheEventQueue() throws Exception {
    var preferences = new StudioPreferences(temporary.resolve("config/preferences.properties"));
    var store = LayoutStore.forSite(preferences, temporary.resolve("site"), "Site");
    var oldSizes = new PaneLayout.Sizes(300, 395, .62, .39);
    store.saveSizes(oldSizes).get(5, TimeUnit.SECONDS);
    store.saveInspectorPin(false).get(5, TimeUnit.SECONDS);

    var host = new DockArea[1];
    var owner = new WorkspaceLayout[1];
    var afterReset = new PaneLayout.Sizes[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var panes = DockAreaTest.registry(new ToolWindow("site", "Site", "folder"));
      host[0] = new DockArea(panes, new NoActions());
      var pending = new ArrayDeque<Runnable>();
      owner[0] = new WorkspaceLayout(store, panes, host[0], new StatusBar(), pending::add);
      host[0].setSize(960, 640);
      host[0].doLayout();
      owner[0].restore();

      // Run both tiny fixture reads while still in this event, before either reply can apply.
      pending.forEach(Runnable::run);
      owner[0].reset();
      afterReset[0] = host[0].sizes();
      owner[0].pinInspector(true);
      assertFalse(owner[0].inspectorPinned());
    });
    try {
      SwingUtilities.invokeAndWait(() -> {
        assertNotEquals(oldSizes, host[0].sizes());
        assertEquals(afterReset[0], host[0].sizes());
        host[0].setSize(1440, 900);
      });
      SwingUtilities.invokeAndWait(() -> assertTrue(owner[0].inspectorPinned()));
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        owner[0].close();
        host[0].dispose();
      });
    }
    assertEquals(Boolean.TRUE, store.readInspectorPin());
    assertEquals(afterReset[0], store.readSizes());
  }

  private static final PaneLayout.Sizes REMEMBERED = new PaneLayout.Sizes(300, 395, .62, .39);

  /// The remembered sizes can arrive while a divider is held. Nothing moves until it is let go, and
  /// what was dragged stands over what was remembered.
  @Test
  void aReadDuringADragIsAppliedOnceTheDividerIsLetGo() throws Exception {
    for (var size : PaneLayout.Size.values())
      for (boolean readFirst : List.of(false, true)) {
        var opened = open(size + "-" + readFirst);
        var split = new JSplitPane[1];
        var start = new int[1];
        var dragged = new double[1];
        SwingUtilities.invokeAndWait(() -> {
          split[0] = DockAreaTest.divider(opened.area, size);
          start[0] = split[0].getDividerLocation();
          DockAreaTest.pointer(split[0], MouseEvent.MOUSE_PRESSED, 0);
          if (readFirst) opened.read();
        });
        SwingUtilities.invokeAndWait(() -> {
          // A window on screen is laid out again by itself.
          DockAreaTest.layoutTree(opened.area);
          assertEquals(start[0], split[0].getDividerLocation(), "under the pointer before a drag");
          DockAreaTest.pointer(split[0], MouseEvent.MOUSE_DRAGGED, toward(size));
          DockAreaTest.layoutTree(opened.area);
          start[0] = split[0].getDividerLocation();
          if (!readFirst) opened.read();
        });
        SwingUtilities.invokeAndWait(() -> {
          // A window on screen is laid out again by itself.
          DockAreaTest.layoutTree(opened.area);
          assertEquals(start[0], split[0].getDividerLocation(), "under the pointer");
          DockAreaTest.pointer(split[0], MouseEvent.MOUSE_RELEASED, 0);
          // The release can place the divider a pixel on from the drag.
          dragged[0] = DockAreaTest.givenBy(split[0], size);
        });
        var expected = with(REMEMBERED, size, dragged[0]);
        SwingUtilities.invokeAndWait(() -> {
          assertSizes(expected, opened.area.sizes(), size + " " + readFirst);
          opened.close();
        });
        assertSizes(expected, opened.store.readSizes(), "saved, " + size);
      }
  }

  @Test
  void closingWithADividerHeldKeepsWhereItWasDragged() throws Exception {
    for (var size : PaneLayout.Size.values()) {
      var opened = open("held-" + size);
      var dragged = new double[1];
      SwingUtilities.invokeAndWait(() -> {
        var split = DockAreaTest.divider(opened.area, size);
        DockAreaTest.pointer(split, MouseEvent.MOUSE_PRESSED, 0);
        DockAreaTest.pointer(split, MouseEvent.MOUSE_DRAGGED, toward(size));
        dragged[0] = DockAreaTest.givenBy(split, size);
        opened.close();
      });
      assertSizes(with(REMEMBERED, size, dragged[0]), opened.store.readSizes(), "saved, " + size);
    }
  }

  /// Escape takes back the choice a drag made during the mode, so the remembered size still
  /// applies.
  @Test
  void escapeLeavesADragDuringAKeyboardResizeUnchosen() throws Exception {
    for (boolean readDuring : new boolean[] {false, true})
      for (var size : PaneLayout.Size.values()) {
        var opened = open("escape-" + readDuring + "-" + size);
        SwingUtilities.invokeAndWait(() -> {
          opened.owner.resizeWithKeyboard();
          var split = DockAreaTest.divider(opened.area, size);
          DockAreaTest.dragDivider(split, toward(size), true);
          DockAreaTest.layoutTree(opened.area);
          if (readDuring) opened.read();
        });
        SwingUtilities.invokeAndWait(() -> {
          key(opened.area, KeyEvent.VK_ESCAPE);
          if (!readDuring) opened.read();
        });
        SwingUtilities.invokeAndWait(() -> {
          assertSizes(REMEMBERED, opened.area.sizes(), size + " " + readDuring);
          opened.close();
        });
        assertSizes(REMEMBERED, opened.store.readSizes(), "saved, " + size);
      }
  }

  @Test
  void aReadDuringAKeyboardResizeIsAppliedWhenItEnds() throws Exception {
    for (int end : List.of(KeyEvent.VK_ENTER, KeyEvent.VK_ESCAPE))
      for (var size : PaneLayout.Size.values()) {
        var opened = open("keys-" + end + "-" + size);
        var split = new JSplitPane[1];
        var given = new double[1];
        var at = new int[1];
        SwingUtilities.invokeAndWait(() -> {
          opened.owner.resizeWithKeyboard();
          split[0] = DockAreaTest.divider(opened.area, size);
          var dividers = PaneResize.dividers(opened.area);
          for (int i = 0; i < dividers.size(); i++)
            if (dividers.get(DockAreaTest.resizing(opened.status) - 1) != split[0])
              key(opened.area, KeyEvent.VK_TAB);
          int before = split[0].getDividerLocation();
          for (int i = 0; i < 3; i++)
            key(
                opened.area,
                split[0].getOrientation() == JSplitPane.HORIZONTAL_SPLIT
                    ? KeyEvent.VK_LEFT
                    : KeyEvent.VK_UP);
          assertNotEquals(before, split[0].getDividerLocation(), "stepped " + size);
          given[0] = DockAreaTest.givenBy(split[0], size);
          at[0] = split[0].getDividerLocation();
          opened.read();
        });
        SwingUtilities.invokeAndWait(() -> {
          // A window on screen is laid out again by itself.
          DockAreaTest.layoutTree(opened.area);
          assertEquals(at[0], split[0].getDividerLocation(), "the mode keeps its dividers");
          key(opened.area, end);
        });
        var expected = end == KeyEvent.VK_ENTER ? with(REMEMBERED, size, given[0]) : REMEMBERED;
        SwingUtilities.invokeAndWait(() -> {
          assertSizes(expected, opened.area.sizes(), size + " with key " + end);
          opened.close();
        });
        assertSizes(expected, opened.store.readSizes(), "saved, " + size);
      }
  }

  /// A window with every region shown, whose remembered sizes wait to be read.
  private Opened open(String name) throws Exception {
    var store =
        new LayoutStore(
            temporary.resolve(name).resolve(LayoutStore.GENERATION).resolve("site.xml"));
    store.saveSizes(REMEMBERED).get(5, TimeUnit.SECONDS);
    var opened = new Opened[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var panes = DockAreaTest.registry(new ToolWindow("site", "Site", "folder"));
      var area = new DockArea(panes, new NoActions());
      var reads = new ArrayDeque<Runnable>();
      var status = new StatusBar();
      var owner = new WorkspaceLayout(store, panes, area, status, reads::add);
      area.setSize(1900, 900);
      DockAreaTest.layoutTree(area);
      owner.restore();
      area.showPane("run");
      DockAreaTest.layoutTree(area);
      opened[0] = new Opened(store, area, owner, status, reads);
    });
    return opened[0];
  }

  private record Opened(
      LayoutStore store,
      DockArea area,
      WorkspaceLayout owner,
      StatusBar status,
      ArrayDeque<Runnable> reads) {
    /// Runs the reads, whose replies then wait on the event queue.
    void read() {
      reads.forEach(Runnable::run);
      reads.clear();
    }

    void close() {
      owner.close();
      area.dispose();
    }
  }

  private static int toward(PaneLayout.Size size) {
    return size == PaneLayout.Size.LEFT ? 60 : -60;
  }

  private static void key(DockArea area, int code) {
    KeyboardFocusManager.getCurrentKeyboardFocusManager()
        .dispatchEvent(
            new KeyEvent(area, KeyEvent.KEY_PRESSED, 0, 0, code, KeyEvent.CHAR_UNDEFINED));
    DockAreaTest.layoutTree(area);
  }

  private static PaneLayout.Sizes with(PaneLayout.Sizes sizes, PaneLayout.Size size, double value) {
    return new PaneLayout.Sizes(
        size == PaneLayout.Size.LEFT ? (int) value : sizes.left(),
        size == PaneLayout.Size.RIGHT ? (int) value : sizes.right(),
        size == PaneLayout.Size.EDITOR ? value : sizes.editor(),
        size == PaneLayout.Size.BOTTOM ? value : sizes.bottom());
  }

  private static void assertSizes(PaneLayout.Sizes expected, PaneLayout.Sizes actual, String what) {
    for (var size : PaneLayout.Size.values())
      assertEquals(
          DockAreaTest.sizeOf(expected, size),
          DockAreaTest.sizeOf(actual, size),
          .002,
          size + " after " + what);
  }

  private static final class NoActions implements ActionContext {
    @Override
    public void run(String id) {}

    @Override
    public String commandLine(String id) {
      return null;
    }

    @Override
    public void status(String text) {}
  }
}
