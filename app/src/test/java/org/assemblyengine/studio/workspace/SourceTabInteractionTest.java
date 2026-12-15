package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.accessibility.AccessibleRole;
import javax.accessibility.AccessibleState;
import javax.swing.JLabel;
import javax.swing.JTabbedPane;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SourceTabInteractionTest {
  private static final Path SITE = Path.of("site.ae");
  private static final Path GRADE = Path.of("grade.ae");
  private static final String SOURCE = "site example {\n  language = 1\n}\n";

  @TempDir Path root;

  // These are the normal editor width and the narrower source area beside the compact inspector.
  @ParameterizedTest
  @CsvSource({"976, 652, 0", "556, 519, 0", "976, 652, 10", "556, 519, 7"})
  void theWholeInactiveHeaderSelectsItsFile(int width, int height, int extraFiles)
      throws Exception {
    write(SITE);
    write(GRADE);
    var fixture = StandaloneEditorFixture.open(root, SITE, new SessionOperations(), withError());
    var panel = fixture.panel();
    try {
      open(panel, GRADE);
      for (int index = 0; index < extraFiles; index++) {
        var file = Path.of("extra-design-file-" + index + ".ae");
        write(file);
        open(panel, file);
      }
      onEdt(() -> {
        var tabs = (JTabbedPane) panel.paneHeader();
        tabs.setSelectedIndex(0);
        var firstPage = tabs.getAccessibleContext().getAccessibleChild(0).getAccessibleContext();
        assertEquals("Has errors", firstPage.getAccessibleDescription());
        fixture.source().append("\n# unsaved\n");
        assertEquals("Unsaved, has errors", firstPage.getAccessibleDescription());
        fixture.source().setCaretPosition(4);
        panel.current().saving(true);
        tabs.setSelectedIndex(1);
        panel.setSize(width, height);
        panel.addNotify();
        try {
          layout(panel);
          var viewport =
              (JViewport)
                  SwingUtilities.getAncestorOfClass(JViewport.class, tabs.getTabComponentAt(0));
          assertEquals(extraFiles > 0, viewport.getViewSize().width > viewport.getWidth());
          checkHeaderParts(panel, tabs);
          if (extraFiles > 0) checkDragAfterAutoScroll(panel, tabs, viewport);
        } finally {
          panel.removeNotify();
        }
        return null;
      });
    } finally {
      fixture.close();
    }
  }

  @Test
  void duplicateFileLabelsKeepTheirPathsAndAccessibleStatus() throws Exception {
    var first = Path.of("sections", "north", "grade.ae");
    var second = Path.of("sections", "south", "grade.ae");
    write(SITE);
    write(first);
    write(second);
    var fixture =
        StandaloneEditorFixture.open(
            root, first, new SessionOperations(), new UnavailableLanguageServer());
    var panel = fixture.panel();
    try {
      open(panel, second);
      onEdt(() -> {
        var tabs = (JTabbedPane) panel.paneHeader();
        assertEquals("north/grade.ae", ((JLabel) name(tabs, 0)).getText());
        assertEquals("south/grade.ae", ((JLabel) name(tabs, 1)).getText());
        assertEquals(first.toString(), tabs.getToolTipTextAt(0));
        assertEquals(second.toString(), tabs.getToolTipTextAt(1));

        var accessible = tabs.getAccessibleContext().getAccessibleChild(1).getAccessibleContext();
        assertEquals(AccessibleRole.PAGE_TAB, accessible.getAccessibleRole());
        assertEquals("sections/south/grade.ae", accessible.getAccessibleName());
        assertTrue(accessible.getAccessibleStateSet().contains(AccessibleState.SELECTED));
        panel.selectedEditor().area().append("\n# unsaved\n");
        assertEquals("Unsaved", accessible.getAccessibleDescription());
        panel.current().saving(true);
        assertEquals("Saving design file", accessible.getAccessibleDescription());
        panel.current().saving(false);
        assertEquals("Unsaved", accessible.getAccessibleDescription());

        var left = KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, 0);
        var action = tabs.getActionMap().get(tabs.getInputMap().get(left));
        var key =
            new KeyEvent(
                tabs, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_LEFT, KeyEvent.CHAR_UNDEFINED);
        assertTrue(SwingUtilities.notifyAction(action, left, key, tabs, 0));
        assertEquals(first, panel.currentFile());
        assertFalse(accessible.getAccessibleStateSet().contains(AccessibleState.SELECTED));
        assertTrue(panel.goBack());
        assertEquals(second, panel.currentFile());
        return null;
      });
    } finally {
      fixture.close();
    }
  }

  private static void checkHeaderParts(EditorPanel panel, JTabbedPane tabs) {
    var header = (Container) tabs.getTabComponentAt(0);
    var mark = named(header, "unsavedDesignFile");
    var spinner = named(header, "savingDesignFile");
    var error =
        Arrays.stream(header.getComponents())
            .filter(child -> child instanceof JLabel label && label.getIcon() != null)
            .findFirst()
            .orElseThrow();
    click(tabs, center(name(tabs, 0), tabs), MouseEvent.BUTTON2);
    click(tabs, center(name(tabs, 0), tabs), MouseEvent.BUTTON3);
    assertEquals(GRADE, panel.currentFile());
    for (var part : List.of(name(tabs, 0), mark, error, spinner)) {
      var point = center(part, tabs);
      assertSame(part, SwingUtilities.getDeepestComponentAt(tabs, point.x, point.y));
      checkSwitch(panel, tabs, point);
    }
    var bounds = tabs.getBoundsAt(0);
    var gutter = new Point(bounds.x + 1, bounds.y + bounds.height / 2);
    assertFalse(
        SwingUtilities.convertRectangle(header.getParent(), header.getBounds(), tabs)
            .contains(gutter));
    checkSwitch(panel, tabs, gutter);
  }

  private static void checkSwitch(EditorPanel panel, JTabbedPane tabs, Point point) {
    assertEquals(0, tabs.indexAtLocation(point.x, point.y));
    click(tabs, point, MouseEvent.BUTTON1);
    assertEquals(SITE, panel.currentFile(), () -> "Inactive tab did not select at " + point);
    var hover =
        new MouseEvent(
            tabs,
            MouseEvent.MOUSE_MOVED,
            0,
            0,
            point.x,
            point.y,
            0,
            0,
            0,
            false,
            MouseEvent.NOBUTTON);
    assertEquals(SITE.toString(), tabs.getToolTipText(hover));
    assertEquals(4, panel.selectedEditor().area().getCaretPosition());
    click(tabs, center(name(tabs, 1), tabs), MouseEvent.BUTTON1);
    assertEquals(GRADE, panel.currentFile());
  }

  private static void checkDragAfterAutoScroll(
      EditorPanel panel, JTabbedPane tabs, JViewport viewport) {
    viewport.setViewPosition(new Point(tabs.getBoundsAt(0).width / 4, 0));
    assertTrue(viewport.getViewPosition().x > 0, "the leftmost tab starts clipped");
    var header = (Container) tabs.getTabComponentAt(0);
    var point = center(named(header, "savingDesignFile"), tabs);
    assertEquals(0, tabs.indexAtLocation(point.x, point.y));
    var target = mouseTarget(tabs, point);
    dispatch(tabs, point, target, MouseEvent.MOUSE_PRESSED, MouseEvent.BUTTON1);
    assertEquals(SITE, panel.currentFile());
    assertEquals(0, viewport.getViewPosition().x, "selection reveals the clipped tab");
    var other = center(name(tabs, 1), tabs);
    dispatch(tabs, other, target, MouseEvent.MOUSE_DRAGGED, MouseEvent.BUTTON1);
    dispatch(tabs, other, target, MouseEvent.MOUSE_RELEASED, MouseEvent.BUTTON1);
    assertEquals(SITE, panel.currentFile(), "drag and release keep the press selection");
  }

  private static void click(JTabbedPane tabs, Point point, int button) {
    var target = mouseTarget(tabs, point);
    dispatch(tabs, point, target, MouseEvent.MOUSE_PRESSED, button);
    dispatch(tabs, point, target, MouseEvent.MOUSE_RELEASED, button);
  }

  private static Component mouseTarget(JTabbedPane tabs, Point point) {
    // In this tab strip, AWT skips the painted children with no mouse interest. A tooltip
    // listener on a label makes that label the press target instead of the tabbed pane.
    var hit = SwingUtilities.getDeepestComponentAt(tabs, point.x, point.y);
    for (var target = hit; target != null; target = target.getParent()) {
      if (target.getMouseListeners().length > 0
          || target.getMouseMotionListeners().length > 0
          || target.getMouseWheelListeners().length > 0) return target;
    }
    throw new AssertionError("No mouse target at " + point);
  }

  private static void dispatch(
      JTabbedPane tabs, Point point, Component target, int id, int button) {
    var local = SwingUtilities.convertPoint(tabs, point, target);
    boolean down = id == MouseEvent.MOUSE_PRESSED || id == MouseEvent.MOUSE_DRAGGED;
    target.dispatchEvent(
        new MouseEvent(
            target,
            id,
            0,
            down ? InputEvent.getMaskForButton(button) : 0,
            local.x,
            local.y,
            0,
            0,
            1,
            button == MouseEvent.BUTTON3,
            id == MouseEvent.MOUSE_DRAGGED ? MouseEvent.NOBUTTON : button));
  }

  private static Point center(Component component, JTabbedPane tabs) {
    assertTrue(component.isVisible());
    return SwingUtilities.convertPoint(
        component, component.getWidth() / 2, component.getHeight() / 2, tabs);
  }

  private static Component name(JTabbedPane tabs, int index) {
    return named((Container) tabs.getTabComponentAt(index), "tabTitleName");
  }

  private static Component named(Container header, String name) {
    return Arrays.stream(header.getComponents())
        .filter(child -> name.equals(child.getName()))
        .findFirst()
        .orElseThrow();
  }

  private static void layout(Container parent) {
    parent.doLayout();
    for (var child : parent.getComponents()) {
      if (child instanceof Container container) layout(container);
    }
  }

  private static void open(EditorPanel panel, Path file) throws Exception {
    var opened = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      panel.onStateChanged(() -> {
        if (file.equals(panel.currentFile()) && !panel.isBusy()) opened.countDown();
      });
      panel.open(file);
    });
    assertTrue(opened.await(5, TimeUnit.SECONDS), () -> "Editor did not open " + file);
  }

  private void write(Path file) throws Exception {
    var path = root.resolve(file);
    Files.createDirectories(path.getParent());
    Files.writeString(path, SOURCE);
  }

  private static LanguageServer withError() {
    var offline = new UnavailableLanguageServer();
    var diagnostics =
        List.of(new Diagnostic("site.ae", 0, 0, 1, 1, "AE1000", "", "", "Check the design."));
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, arguments) ->
                method.getName().equals("diagnostics")
                    ? diagnostics
                    : method.invoke(offline, arguments));
  }
}
