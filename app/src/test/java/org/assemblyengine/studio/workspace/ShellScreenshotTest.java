package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.formdev.flatlaf.FlatClientProperties;
import io.github.andrewauclair.moderndocking.Dockable;
import io.github.andrewauclair.moderndocking.app.Docking;
import io.github.andrewauclair.moderndocking.app.RootDockingPanel;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.GraphicsEnvironment;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.JFrame;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.Screens;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Paints the real ModernDocking shell of the demo site into `shell-<scene>-<theme>.png`.
///
/// The `shellScreenshots` task runs this with a display, since the docking library cannot register
/// a pane headless. The frame is packed and never shown, and no layout is saved or restored,
/// because divider proportions are not right until a window is realized. The headless `test` task
/// excludes this class; `check` runs it through `shellScreenshots`.
class ShellScreenshotTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final Path OUT =
      Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
  private static final Path DEMO_SITE = ROOT.resolve("demo/sites/neotrains-east");
  private static final Dimension SIZE = new Dimension(1440, 900);
  private static final List<String> PANES =
      List.of(
          "site", "editor", "run", "inspector", "agent", "view3d", "review", "plan", "annotations");

  @ParameterizedTest
  @EnumSource(Theme.class)
  void shell(Theme theme) throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless());
    var frame = new JFrame[1];
    var view = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      view[0] = new Screens(ROOT).workspaceView(DEMO_SITE);
      frame[0] = new JFrame("Shell");
      frame[0].setContentPane(view[0]);
      view[0].setPreferredSize(SIZE);
      frame[0].pack();
    });
    WorkspaceTestSupport.awaitLoaded(view[0]);
    var worldReady = new java.util.concurrent.CountDownLatch(1);
    edt(() -> {
      var slice =
          WorkspaceTestSupport.component(
              view[0], org.assemblyengine.studio.schematic.SchematicView.class);
      slice.addPropertyChangeListener(
          "worldPatches",
          event -> {
            if (!((List<?>) event.getNewValue()).isEmpty()) worldReady.countDown();
          });
      view[0].run("scene.mode-plan");
    });
    assertTrue(
        worldReady.await(60, java.util.concurrent.TimeUnit.SECONDS),
        "demo world slice did not load");
    try {
      for (String scene : List.of("authoring", "conversation", "compact")) {
        edt(() -> {
          view[0].run(scene.equals("conversation") ? "view.agent" : "view.inspector");
          view[0].setPreferredSize(scene.equals("compact") ? new Dimension(960, 640) : SIZE);
          frame[0].pack();
          layout(frame[0].getRootPane());
        });
        var image = new BufferedImage[1];
        edt(() -> {
          var shell = view[0];
          layout(shell);
          assertTrue(hasRootPanel(shell));
          assertEquals(PANES, registeredPanes());
          assertFalse(Docking.isDocked(dockable("run")));
          var preview = (Component) dockable("view3d");
          var source = (Component) dockable("editor");
          assertNativeHeaderHidden(source);
          assertNativeHeaderHidden(preview);
          var bounds = DockAreaTest.boundsIn(preview, shell);
          var editorBounds = DockAreaTest.boundsIn(source, shell);
          // The pair stays side by side down to the single-surface width, 960 included.
          assertTrue(bounds.x >= editorBounds.getMaxX(), scene + " " + bounds);
          if (scene.equals("conversation")) {
            var transcript = (javax.swing.JTextArea) find(shell, "agentTranscript");
            assertTrue(transcript.getVisibleRect().height >= 200, "readable conversation");
          } else {
            var inspector = (Component) dockable("inspector");
            assertTrue(
                inspector.getHeight() > shell.getHeight() * 0.25,
                scene + " Inspector " + inspector.getSize());
          }
          assertTrue(bounds.height > shell.getHeight() * 0.39, scene + " preview " + bounds);
          var size = shell.getSize();
          image[0] = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_RGB);
          var graphics = image[0].createGraphics();
          try {
            shell.printAll(graphics);
          } finally {
            graphics.dispose();
          }
        });
        Files.createDirectories(OUT);
        ImageIO.write(
            image[0], "png", OUT.resolve("shell-" + scene + "-" + theme.id() + ".png").toFile());
      }
    } finally {
      edt(() -> {
        view[0].dispose();
        frame[0].dispose();
      });
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void focusedCanvasShowsItsRingInAWindow(Theme theme) throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless());
    var frame = new JFrame[1];
    var view = new WorkspaceView[1];
    edt(() -> {
      StudioTheme.install(theme);
      view[0] = new Screens(ROOT).workspaceView(DEMO_SITE);
      frame[0] = new JFrame("Canvas focus");
      frame[0].setContentPane(view[0]);
      frame[0].setSize(SIZE);
      frame[0].setVisible(true);
    });
    try {
      WorkspaceTestSupport.awaitLoaded(view[0]);
      edt(() -> {
        view[0].run("scene.mode-plan");
        frame[0].toFront();
        view[0].view3dPane().sliceView().requestFocusInWindow();
      });
      var focused = new boolean[1];
      long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
      while (!focused[0] && System.nanoTime() < deadline) {
        edt(() -> focused[0] = view[0].view3dPane().sliceView().isFocusOwner());
        if (!focused[0]) Thread.sleep(20);
      }
      assertTrue(focused[0], "The visible canvas owns native focus");
      var image = new BufferedImage[1];
      edt(() -> {
        var canvas = view[0].view3dPane().sliceView();
        int width = canvas.getWidth(), height = canvas.getHeight();
        assertTrue(width > 4 && height > 4);
        image[0] = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var graphics = image[0].createGraphics();
        try {
          canvas.printAll(graphics);
        } finally {
          graphics.dispose();
        }
        int ring = StudioTheme.color("focus-ring").getRGB();
        assertEquals(ring, image[0].getRGB(width / 2, 0));
        assertEquals(ring, image[0].getRGB(width / 2, height - 1));
        assertEquals(ring, image[0].getRGB(0, height / 2));
        assertEquals(ring, image[0].getRGB(width - 1, height / 2));
      });
      Files.createDirectories(OUT);
      ImageIO.write(
          image[0], "png", OUT.resolve("canvas-focus-window-" + theme.id() + ".png").toFile());
    } finally {
      edt(() -> {
        view[0].dispose();
        frame[0].dispose();
      });
    }
  }

  /// The review pane is one of the window's panes: registered with the docking library and docked
  /// as a tab of the right column.
  @org.junit.jupiter.api.Test
  void theReviewPaneIsDockedWithTheRightColumn() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless());
    var frame = new JFrame[1];
    var view = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view[0] = new Screens(ROOT).workspaceView(DEMO_SITE);
      frame[0] = new JFrame("Shell");
      frame[0].setContentPane(view[0]);
      view[0].setPreferredSize(SIZE);
      frame[0].pack();
    });
    WorkspaceTestSupport.awaitLoaded(view[0]);
    SwingUtilities.invokeAndWait(() -> {
      layout(frame[0].getRootPane());
      try {
        assertTrue(Docking.isDocked(dockable("review")), "the review pane is docked");
        assertTrue(Docking.isDocked(dockable("agent")), "and sits in the column of the agent");
        assertTrue(view[0].viewPaneActions().contains("view.review"));
      } finally {
        view[0].dispose();
        frame[0].dispose();
      }
    });
  }

  @ParameterizedTest
  @EnumSource(value = Theme.class, names = "DARK")
  void bottomIsClosedUntilRequested(Theme theme) throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless());
    var frame = new JFrame[1];
    var view = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      view[0] = new Screens(ROOT).workspaceView(DEMO_SITE);
      frame[0] = new JFrame("Shell");
      frame[0].setContentPane(view[0]);
      view[0].setPreferredSize(SIZE);
      frame[0].pack();
    });
    WorkspaceTestSupport.awaitLoaded(view[0]);
    SwingUtilities.invokeAndWait(() -> {
      layout(frame[0].getRootPane());
      layout(frame[0].getRootPane());
      try {
        assertFalse(view[0].dockHost().isOpen("run"));
        view[0].run("view.runs");
        assertTrue(view[0].dockHost().isOpen("run"));
      } finally {
        view[0].dispose();
        frame[0].dispose();
      }
    });
  }

  @ParameterizedTest
  @EnumSource(value = Theme.class, names = "DARK")
  void restoreFromMenuAndKeyWorksForRunAndEditor(Theme theme) throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless());
    var frame = new WorkspaceFrame[1];
    // As StudioMain sets it, before the menu bars exist. Other tests must not see it, so it is put
    // back below.
    var screenMenu = System.getProperty("apple.laf.useScreenMenuBar");
    System.setProperty("apple.laf.useScreenMenuBar", "true");
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      frame[0] = new WorkspaceFrame(DemoSite.open(DEMO_SITE));
      frame[0].setVisible(true);
    });
    var view = (WorkspaceView) frame[0].getContentPane();
    WorkspaceTestSupport.awaitLoaded(view);
    try {
      awaitFocus();
      edt(() -> assertFalse(restoreItem(frame[0]).isEnabled(), "nothing is maximized yet"));

      for (var how : List.of("menu", "key")) {
        edt(() -> view.run("view.runs"));
        awaitFocusIn("run");
        edt(() -> Docking.maximize(dockable("run")));
        awaitFocusIn("run");
        edt(() -> assertEquals("run", maximizedPane()));
        restore(frame[0], how);
        awaitFocusIn("run");
        // After the cycle every keyed action works, not only Restore: this one moves focus to the
        // editor, from wherever the app left it.
        pressActionKey(frame[0], view, "pane.focus.editor");
        awaitFocusIn("editor");
        edt(() -> {
          assertTrue(Docking.isDocked(dockable("editor")));
          assertTrue(Docking.isDocked(dockable("view3d")));
          assertFalse(restoreItem(frame[0]).isEnabled(), "restored, so nothing to restore");
        });

        // So does the editor, which cannot be closed.
        edt(() -> Docking.maximize(dockable("editor")));
        awaitFocusIn("editor");
        edt(() -> assertEquals("editor", maximizedPane()));
        restore(frame[0], how);
        awaitFocusIn("editor");
        edt(() -> {
          assertTrue(Docking.isDocked(dockable("run")));
          assertTrue(Docking.isDocked(dockable("view3d")));
        });
      }
    } finally {
      edt(() -> frame[0].dispose());
      if (screenMenu == null) System.clearProperty("apple.laf.useScreenMenuBar");
      else System.setProperty("apple.laf.useScreenMenuBar", screenMenu);
    }
  }

  /// Runs on the event thread, then lets what it queued run, such as the host telling the menus.
  private static void edt(Runnable action) throws Exception {
    SwingUtilities.invokeAndWait(action);
    SwingUtilities.invokeAndWait(() -> {});
    SwingUtilities.invokeAndWait(() -> {});
  }

  private static void awaitFocus() throws Exception {
    for (int i = 0; i < 100 && focusOwner() == null; i++) Thread.sleep(50);
    edt(() -> {});
  }

  /// Waits for focus to settle in a pane, which the focus system does after the event that moved
  /// it, and fails with where focus is when it does not.
  private static void awaitFocusIn(String paneId) throws Exception {
    var pane = new Component[1];
    SwingUtilities.invokeAndWait(() -> pane[0] = (Component) dockable(paneId));
    for (int i = 0; i < 100; i++) {
      var owner = focusOwner();
      if (owner != null && SwingUtilities.isDescendingFrom(owner, pane[0])) return;
      Thread.sleep(50);
    }
    var owner = focusOwner();
    throw new AssertionError(
        "focus should be in the "
            + paneId
            + " pane, but is "
            + (owner == null ? "nowhere" : owner));
  }

  private static Component focusOwner() {
    return java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
  }

  private static javax.swing.JMenuItem restoreItem(JFrame frame) {
    var bar = frame.getJMenuBar();
    for (int i = 0; i < bar.getMenuCount(); i++) {
      var menu = bar.getMenu(i);
      for (int j = 0; j < menu.getItemCount(); j++) {
        var item = menu.getItem(j);
        if (item != null && "pane.restore".equals(item.getClientProperty("studio.actionId"))) {
          return item;
        }
      }
    }
    throw new AssertionError("The View menu has no restore item.");
  }

  /// Restores the maximized pane from the window's own menu item or by pressing its key, and checks
  /// nothing is maximized afterwards.
  private static void restore(JFrame frame, String how) throws Exception {
    edt(() -> {
      var item = restoreItem(frame);
      assertTrue(item.isEnabled(), "Restore is offered: " + item.getToolTipText());
      if (how.equals("menu")) {
        item.doClick();
      } else {
        pressKey(
            frame,
            javax.swing.KeyStroke.getKeyStroke(
                java.awt.event.KeyEvent.VK_M,
                java.awt.event.InputEvent.CTRL_DOWN_MASK
                    | java.awt.event.InputEvent.ALT_DOWN_MASK
                    | java.awt.event.InputEvent.SHIFT_DOWN_MASK));
      }
    });
    edt(() -> assertNull(maximizedPane(), "Restore by " + how + " gives the panes back"));
  }

  /// Sends a key through the focus manager, which aims it at the focus owner, or at the window when
  /// there is none, exactly as it does for a key from the keyboard.
  private static void pressKey(JFrame frame, javax.swing.KeyStroke stroke) {
    for (int id :
        new int[] {java.awt.event.KeyEvent.KEY_PRESSED, java.awt.event.KeyEvent.KEY_RELEASED}) {
      java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager()
          .dispatchEvent(
              new java.awt.event.KeyEvent(
                  frame,
                  id,
                  System.currentTimeMillis(),
                  stroke.getModifiers(),
                  stroke.getKeyCode(),
                  java.awt.event.KeyEvent.CHAR_UNDEFINED));
    }
  }

  /// Presses the key of an action of the window, as the user would.
  private static void pressActionKey(JFrame frame, WorkspaceView view, String actionId)
      throws Exception {
    edt(() -> {
      var action =
          view.siteActions().actions().stream()
              .filter(a -> a.id().equals(actionId))
              .findFirst()
              .orElseThrow();
      assertNotNull(action.keyStroke(), actionId + " has a key");
      pressKey(frame, action.keyStroke());
    });
  }

  private static Dockable dockable(String id) {
    return Docking.getDockables().stream()
        .filter(d -> d.getPersistentID().equals(id))
        .findFirst()
        .orElseThrow();
  }

  private static String maximizedPane() {
    return Docking.getDockables().stream()
        .filter(d -> Docking.isDocked(d) && Docking.isMaximized(d))
        .map(Dockable::getPersistentID)
        .findFirst()
        .orElse(null);
  }

  private static Component find(Component component, String name) {
    if (name.equals(component.getName())) return component;
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        var match = find(child, name);
        if (match != null) return match;
      }
    }
    return null;
  }

  /// A second workspace in the same JVM gets the docking instance back and registers its panes
  /// once.
  @ParameterizedTest
  @EnumSource(value = Theme.class, names = "DARK")
  void secondWorkspaceReusesDocking(Theme theme) throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless());
    for (int round = 0; round < 2; round++) {
      var frame = new JFrame[1];
      var view = new WorkspaceView[1];
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        view[0] = new Screens(ROOT).workspaceView(DEMO_SITE);
        frame[0] = new JFrame("Shell");
        frame[0].setContentPane(view[0]);
        view[0].setPreferredSize(SIZE);
        frame[0].pack();
      });
      WorkspaceTestSupport.awaitLoaded(view[0]);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(hasRootPanel(view[0]), "the workspace is hosted by ModernDocking");
        assertEquals(PANES, registeredPanes());
        // Closing the window disposes it before its close event arrives, so the next
        // workspace is built while the old one still looks like the owner.
        frame[0].dispose();
      });
    }
    SwingUtilities.invokeAndWait(() -> {});
  }

  /// A closed dialog leaves no caret blinking.
  @org.junit.jupiter.api.Test
  void closedDialogLeavesNoCaretBlinking() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless());
    var field = new javax.swing.JTextField("12 64");
    var dialog = new javax.swing.JDialog[1];
    SwingUtilities.invokeAndWait(() -> {
      org.assemblyengine.studio.lifecycle.CaretBlink.install();
      dialog[0] = new javax.swing.JDialog((java.awt.Window) null, "Go to coordinates");
      dialog[0].add(field);
      dialog[0].pack();
      dialog[0].setVisible(true);
      field.requestFocusInWindow();
    });
    Thread.sleep(500);
    // Stands for the focus loss that closing a window does not always deliver.
    SwingUtilities.invokeAndWait(() -> field.getCaret().setVisible(true));
    SwingUtilities.invokeAndWait(() -> dialog[0].dispose());
    // The window's closed event is posted, then handled on the event thread.
    SwingUtilities.invokeAndWait(() -> {});
    SwingUtilities.invokeAndWait(() -> assertFalse(field.getCaret().isVisible()));
  }

  private static List<String> registeredPanes() {
    return PANES.stream()
        .filter(id -> Docking.getDockables().stream().anyMatch(d -> d.getPersistentID().equals(id)))
        .toList();
  }

  private static boolean hasRootPanel(Component component) {
    if (component instanceof RootDockingPanel) return true;
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        if (hasRootPanel(child)) return true;
      }
    }
    return false;
  }

  private static void assertNativeHeaderHidden(Component pane) {
    var tabs = (JTabbedPane) SwingUtilities.getAncestorOfClass(JTabbedPane.class, pane);
    assertNotNull(tabs);
    assertEquals(1, tabs.getTabCount());
    assertEquals(
        Boolean.TRUE,
        tabs.getClientProperty(FlatClientProperties.TABBED_PANE_HIDE_TAB_AREA_WITH_ONE_TAB));
    assertNull(tabs.getClientProperty(FlatClientProperties.TABBED_PANE_TRAILING_COMPONENT));
  }

  private static void layout(Component component) {
    component.invalidate();
    component.doLayout();
    if (component instanceof Container container) {
      for (var child : container.getComponents()) layout(child);
    }
  }
}
