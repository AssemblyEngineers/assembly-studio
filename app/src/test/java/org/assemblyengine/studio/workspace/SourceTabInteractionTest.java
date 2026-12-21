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
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleRole;
import javax.accessibility.AccessibleState;
import javax.swing.JLabel;
import javax.swing.JTabbedPane;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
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
    var fixture =
        StandaloneEditorFixture.open(root, SITE, new SessionOperations(), withError(SITE));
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
        var firstPage = page(tabs, 0);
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
          var viewport = tabViewport(tabs);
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
  void overflowingDuplicateTabsKeepTheirFileIdentityWhenLabelsShorten() throws Exception {
    var finding = Path.of("line_07", "sector_15", "piers.ae");
    var draft = Path.of("line_07", "western_retaining_wall_sector_14", "piers.ae");
    var closed = Path.of("line_06", "sector_15", "piers.ae");
    var checkedText = SOURCE + "# North approach\n";
    var savedDraft = SOURCE + "# Retaining wall\n";
    var closedText = SOURCE + "# South approach\n";
    var edit = "# Move the next pier\n";
    write(SITE);
    write(finding, checkedText);
    write(draft, savedDraft);
    write(closed, closedText);
    var fixture =
        StandaloneEditorFixture.open(root, finding, new SessionOperations(), withError(finding));
    var panel = fixture.panel();
    try {
      open(panel, draft);
      open(panel, closed);
      var tabs = onEdt(() -> (JTabbedPane) panel.paneHeader());
      onEdt(() -> {
        panel.setSize(320, 519);
        panel.addNotify();
        layout(panel);
        var viewport = tabViewport(tabs);
        assertTrue(viewport.getViewSize().width > viewport.getWidth());
        assertTab(tabs, 0, finding, "line_07/sector_15/piers.ae", "Has errors");
        assertTab(tabs, 2, closed, "line_06/sector_15/piers.ae", null);
        assertEquals(closedText, panel.selectedEditor().area().getText());

        selectPreviousTab(tabs);
        assertEquals(draft, panel.currentFile());
        assertEquals(savedDraft, panel.selectedEditor().area().getText());
        panel.selectedEditor().area().append(edit);
        assertTab(tabs, 1, draft, "western_retaining_wall_sector_14/piers.ae", "Unsaved");
        var accessible = page(tabs, 1);
        panel.current().saving(true);
        assertEquals("Saving design file", accessible.getAccessibleDescription());
        panel.current().saving(false);
        assertTrue(panel.goBack());
        assertEquals(closed, panel.currentFile());
        assertTrue(panel.closeCurrent());
        return null;
      });

      // Closing queues the caption update on the event thread before the next layout.
      onEdt(() -> {
        layout(panel);
        assertEquals(2, tabs.getTabCount());
        assertTab(tabs, 0, finding, "sector_15/piers.ae", "Has errors");
        assertTab(tabs, 1, draft, "western_retaining_wall_sector_14/piers.ae", "Unsaved");
        assertTrue(errorMark(tabs, 0).isVisible());
        assertFalse(errorMark(tabs, 1).isVisible());
        assertFalse(named((Container) tabs.getTabComponentAt(0), "unsavedDesignFile").isVisible());
        assertTrue(named((Container) tabs.getTabComponentAt(1), "unsavedDesignFile").isVisible());

        var draftPage = page(tabs, 1);
        assertTrue(draftPage.getAccessibleStateSet().contains(AccessibleState.SELECTED));
        var viewport = tabViewport(tabs);
        assertFalse(tabFullyVisible(tabs, viewport, 0), "the inactive finding tab starts clipped");
        selectPreviousTab(tabs);
        assertEquals(finding, panel.currentFile());
        return null;
      });
      onEdt(() -> {
        assertTrue(
            tabFullyVisible(tabs, tabViewport(tabs), 0), "selection reveals the finding tab");
        assertEquals(checkedText, panel.selectedEditor().area().getText());
        assertFalse(page(tabs, 1).getAccessibleStateSet().contains(AccessibleState.SELECTED));
        assertTrue(page(tabs, 0).getAccessibleStateSet().contains(AccessibleState.SELECTED));
        assertTrue(panel.goBack());
        assertEquals(draft, panel.currentFile());
        assertEquals(savedDraft + edit, panel.selectedEditor().area().getText());
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        if (panel.isDisplayable()) panel.removeNotify();
      });
      fixture.close();
    }
  }

  private static void assertTab(
      JTabbedPane tabs, int index, Path file, String caption, String status) {
    assertEquals(caption, name(tabs, index).getText());
    assertEquals(file.toString(), tabs.getToolTipTextAt(index));
    var accessible = page(tabs, index);
    assertEquals(AccessibleRole.PAGE_TAB, accessible.getAccessibleRole());
    assertEquals(SitePath.slashed(file), accessible.getAccessibleName());
    // Swing uses the path tooltip as the accessible description of a clean tab.
    assertEquals(status == null ? file.toString() : status, accessible.getAccessibleDescription());
  }

  private static AccessibleContext page(JTabbedPane tabs, int index) {
    return tabs.getAccessibleContext().getAccessibleChild(index).getAccessibleContext();
  }

  private static JViewport tabViewport(JTabbedPane tabs) {
    return (JViewport)
        SwingUtilities.getAncestorOfClass(JViewport.class, tabs.getTabComponentAt(0));
  }

  private static boolean tabFullyVisible(JTabbedPane tabs, JViewport viewport, int index) {
    var bounds = tabs.getBoundsAt(index);
    return SwingUtilities.convertRectangle(viewport.getParent(), viewport.getBounds(), tabs)
        .contains(bounds);
  }

  private static void selectPreviousTab(JTabbedPane tabs) {
    var left = KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, 0);
    var action = tabs.getActionMap().get(tabs.getInputMap().get(left));
    var key =
        new KeyEvent(tabs, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_LEFT, KeyEvent.CHAR_UNDEFINED);
    assertTrue(SwingUtilities.notifyAction(action, left, key, tabs, 0));
  }

  private static Component errorMark(JTabbedPane tabs, int index) {
    return Arrays.stream(((Container) tabs.getTabComponentAt(index)).getComponents())
        .filter(child -> child instanceof JLabel label && label.getIcon() != null)
        .findFirst()
        .orElseThrow();
  }

  private static void checkHeaderParts(EditorPanel panel, JTabbedPane tabs) {
    var header = (Container) tabs.getTabComponentAt(0);
    var mark = named(header, "unsavedDesignFile");
    var spinner = named(header, "savingDesignFile");
    var error = errorMark(tabs, 0);
    // A right click opens the tab's menu, whose commands act on the selected tab, so it selects
    // the clicked file first.
    click(tabs, center(name(tabs, 0), tabs), MouseEvent.BUTTON3);
    assertEquals(SITE, panel.currentFile());
    click(tabs, center(name(tabs, 1), tabs), MouseEvent.BUTTON1);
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

  private static JLabel name(JTabbedPane tabs, int index) {
    return (JLabel) named((Container) tabs.getTabComponentAt(index), "tabTitleName");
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
    write(file, SOURCE);
  }

  private void write(Path file, String text) throws Exception {
    var path = root.resolve(file);
    Files.createDirectories(path.getParent());
    Files.writeString(path, text);
  }

  private static LanguageServer withError(Path file) {
    var offline = new UnavailableLanguageServer();
    var diagnostics =
        List.of(new Diagnostic(file.toString(), 0, 0, 1, 1, "AE1000", "", "", "Check the design."));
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
