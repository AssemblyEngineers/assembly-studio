package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.event.ActionEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.swing.JComponent;
import javax.swing.JMenuItem;
import javax.swing.JTabbedPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EditorActionsTest {
  @TempDir Path temporaryDirectory;

  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @Test
  void undoAndRedoActOnTheSelectedFileAndTrackDirtyText() throws Exception {
    var site = createSite();
    var panel = createPanel(site);
    try {
      openAndWait(panel, Path.of("site.ae"));
      edit(panel, " first");
      openAndWait(panel, Path.of("other.ae"));
      edit(panel, " second");

      SwingUtilities.invokeAndWait(() -> {
        assertTrue(panel.selectPath(Path.of("site.ae")));
        assertTrue(panel.textCommands().undo());
        assertEquals("site\n", currentText(panel));
        assertTrue(panel.dirty());
        assertTrue(panel.textCommands().redo());
        assertEquals("site\n first", currentText(panel));
        assertTrue(panel.dirty());
        assertTrue(panel.textCommands().nextTab());
        assertEquals(Path.of("other.ae"), panel.currentFile());
        assertEquals("other\n second", currentText(panel));
      });
    } finally {
      dispose(panel);
    }
  }

  @Test
  void commentToggleUsesAeLineMarkerAndCanBeUndone() throws Exception {
    var site = createSite();
    var panel = createPanel(site);
    try {
      openAndWait(panel, Path.of("site.ae"));
      SwingUtilities.invokeAndWait(() -> {
        var area = currentArea(panel);
        area.setCaretPosition(0);
        area.select(0, 3);
        assertTrue(panel.textCommands().toggleComment());
        assertEquals("# site\n", area.getText());
        assertTrue(panel.dirty());
        assertTrue(panel.textCommands().undo());
        assertEquals("site\n", area.getText());
        area.setEditable(false);
        assertFalse(panel.textCommands().toggleComment());
        assertEquals("site\n", area.getText());
      });
    } finally {
      dispose(panel);
    }
  }

  @Test
  void unavailableEditorActionsHaveNoEffect() throws Exception {
    var site = createSite();
    var panel = createPanel(site);
    try {
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(panel.textCommands().undo());
        assertFalse(panel.textCommands().redo());
        assertFalse(panel.textCommands().canUndo());
        assertFalse(panel.textCommands().canRedo());
        assertFalse(panel.textCommands().canToggleComment());
        assertFalse(panel.textCommands().nextTab());
        assertFalse(panel.textCommands().canNextTab());
        assertFalse(panel.textCommands().toggleComment());
      });
      openAndWait(panel, Path.of("site.ae"));
      SwingUtilities.invokeAndWait(() -> {
        var area = currentArea(panel);
        assertFalse(panel.textCommands().nextTab());
        assertTrue(panel.textCommands().canToggleComment());
        panel.reloadCurrent(ignored -> {});
        assertFalse(panel.textCommands().canToggleComment());
        assertFalse(panel.textCommands().toggleComment());
        assertEquals("site\n", area.getText());
      });
    } finally {
      dispose(panel);
    }
  }

  @Test
  void contextMenuGroupsRegisteredActionsAndTargetsTheClickedLine() throws Exception {
    var panel = createPanel(createSite());
    var opens = new java.util.concurrent.atomic.AtomicInteger();
    try {
      openAndWait(panel, Path.of("site.ae"));
      SwingUtilities.invokeAndWait(() -> {
        panel.bindActions(
            new ActionContext() {
              public void run(String id) {
                switch (id) {
                  case "finding.open-line" -> panel.openFindingAtAction();
                  case "edit.select-all" -> panel.textCommands().clipboardAction(id);
                  default -> throw new AssertionError(id);
                }
              }

              public String unavailableReason(String id) {
                return switch (id) {
                  case "go.definition", "go.references", "go.hover", "edit.format-document" ->
                      "Connect the engine to use this action.";
                  case "edit.undo", "edit.redo" -> "There is no edit.";
                  case "finding.open-line" ->
                      panel.hasFindingAtAction() ? null : "No finding here.";
                  default -> null;
                };
              }

              public String commandLine(String id) {
                return null;
              }

              public void status(String text) {}
            });
        var editor = panel.selectedEditor();
        var area = editor.area();
        area.setCaretPosition(area.getDocument().getLength());
        editor.findingMarks(
            Map.of(
                0, new AeEditor.FindingMark("Warning", "Warning", null, opens::incrementAndGet)));
        var menu = panel.contextMenuAt(editor, 1, new Point());
        var items =
            Arrays.stream(menu.getComponents())
                .filter(JMenuItem.class::isInstance)
                .map(JMenuItem.class::cast)
                .toList();
        var ids =
            items.stream().map(item -> (String) item.getClientProperty("studio.actionId")).toList();
        assertEquals(
            List.of(
                "edit.undo",
                "edit.redo",
                "edit.cut",
                "edit.copy",
                "edit.paste",
                "edit.select-all",
                "go.definition",
                "go.references",
                "go.hover",
                "edit.toggle-comment",
                "edit.format-document",
                "finding.open-line",
                "go.next-finding",
                "go.prev-finding"),
            ids);
        assertEquals(4, menu.getComponentCount() - items.size());
        var definition = items.get(ids.indexOf("go.definition"));
        assertFalse(definition.isEnabled());
        assertNotNull(definition.getToolTipText());
        assertEquals(Actions.get("go.definition").keyStroke(), definition.getAccelerator());
        items.get(ids.indexOf("finding.open-line")).doClick();
        assertEquals(1, opens.get());
        assertEquals(area.getDocument().getLength(), area.getCaretPosition());
        items.get(ids.indexOf("edit.select-all")).doClick();
        assertEquals(area.getText(), area.getSelectedText());
      });
    } finally {
      dispose(panel);
    }
  }

  @Test
  void inlineMarkerUsesShortCopyButExposesTheFullFinding() throws Exception {
    var panel = createPanel(createSite());
    var opens = new java.util.concurrent.atomic.AtomicInteger();
    try {
      openAndWait(panel, Path.of("site.ae"));
      SwingUtilities.invokeAndWait(() -> {
        String detail = "The design or the ground changed since the last solve";
        var editor = panel.selectedEditor();
        var area = editor.area();
        area.setSize(800, 100);
        editor.findingMarks(
            Map.of(
                0, new AeEditor.FindingMark("Needs solve", detail, null, opens::incrementAndGet)));
        var context = area.getAccessibleContext();
        var marker = (javax.swing.JLabel) context.getAccessibleChild(0);
        assertEquals("Needs solve", marker.getText());
        assertEquals(detail, marker.getAccessibleContext().getAccessibleName());
        var caret =
            org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> area.modelToView2D(4));
        int x =
            (int) caret.getX()
                + com.formdev.flatlaf.util.UIScale.scale(StudioTheme.px("space-12"))
                + 2;
        int y = (int) caret.getCenterY();
        var mouse =
            new java.awt.event.MouseEvent(
                area,
                java.awt.event.MouseEvent.MOUSE_CLICKED,
                0,
                0,
                x,
                y,
                1,
                false,
                java.awt.event.MouseEvent.BUTTON1);
        assertEquals("<html>" + detail + "</html>", area.getToolTipText(mouse));
        area.dispatchEvent(mouse);
        assertEquals(1, opens.get());
      });
    } finally {
      dispose(panel);
    }
  }

  @Test
  void longSourceLinesScrollUntilWrappingIsEnabled() throws Exception {
    var panel = createPanel(createSite());
    try {
      openAndWait(panel, Path.of("site.ae"));
      SwingUtilities.invokeAndWait(() -> {
        var editor = panel.selectedEditor();
        var area = editor.area();
        var scroll = editor.component();
        area.append("veryLongWord ".repeat(40));
        String source = area.getText();
        scroll.setSize(200, 160);
        scroll.doLayout();
        assertFalse(area.getLineWrap());
        assertTrue(scroll.getHorizontalScrollBar().isVisible());
        scroll.getHorizontalScrollBar().setValue(60);
        assertTrue(scroll.getViewport().getViewPosition().x > 0);
        panel.setSoftWrap(true);
        scroll.doLayout();
        assertTrue(area.getLineWrap());
        assertFalse(scroll.getHorizontalScrollBar().isVisible());
        assertEquals(source, area.getText());
      });
    } finally {
      dispose(panel);
    }
  }

  @Test
  void registeredNextTabShortcutRoutesThroughActionContext() throws Exception {
    var site = createSite();
    var panel = createPanel(site);
    try {
      openAndWait(panel, Path.of("site.ae"));
      openAndWait(panel, Path.of("other.ae"));
      var ran = new java.util.concurrent.atomic.AtomicReference<String>();
      ActionContext context =
          new ActionContext() {
            public void run(String id) {
              ran.set(id);
              if (id.equals("file.next-tab")) panel.textCommands().nextTab();
            }

            public String commandLine(String id) {
              return null;
            }

            public void status(String text) {}
          };
      SwingUtilities.invokeAndWait(() -> {
        panel.bindActions(context);
        var area = currentArea(panel);
        var key = Actions.get("file.next-tab").keyStroke();
        var actionId = area.getInputMap(JComponent.WHEN_FOCUSED).get(key);
        assertEquals("file.next-tab", actionId);
        assertFalse(
            area.getFocusTraversalKeys(java.awt.KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS)
                .contains(KeyStroke.getKeyStroke("ctrl TAB")));
        area.getActionMap().get(actionId).actionPerformed(new ActionEvent(area, 0, ""));
        assertEquals("file.next-tab", ran.get());
        assertEquals(Path.of("site.ae"), panel.currentFile());
      });
    } finally {
      dispose(panel);
    }
  }

  @Test
  void recoverySnapshotsTrackOnlyDirtyTabsAndAreReadableOffTheEventThread() throws Exception {
    var panel = createPanel(createSite());
    try {
      openAndWait(panel, Path.of("site.ae"));
      assertTrue(panel.recoverySnapshots().isEmpty());
      edit(panel, " unsaved");
      var snapshot = panel.recoverySnapshots().getFirst();
      assertEquals(temporaryDirectory.resolve("site.ae").toRealPath(), snapshot.file());
      assertEquals("site\n unsaved", snapshot.text());
      var saved = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> panel.saveCurrent(outcome -> saved.countDown()));
      assertTrue(saved.await(5, TimeUnit.SECONDS));
      assertTrue(panel.recoverySnapshots().isEmpty());
      edit(panel, " newer");
      assertEquals(
          "site\n unsaved", snapshot.text(), "Previously captured buffers must be immutable");
      SwingUtilities.invokeAndWait(panel::discardCurrent);
      assertTrue(panel.recoverySnapshots().isEmpty());
    } finally {
      dispose(panel);
    }
    assertTrue(panel.recoverySnapshots().isEmpty());
  }

  private DemoSite createSite() throws Exception {
    Files.writeString(temporaryDirectory.resolve("site.ae"), "site\n");
    Files.writeString(temporaryDirectory.resolve("other.ae"), "other\n");
    return DemoSite.openLocal(temporaryDirectory);
  }

  private static EditorPanel createPanel(DemoSite site) throws Exception {
    var panel = new java.util.concurrent.atomic.AtomicReference<EditorPanel>();
    SwingUtilities.invokeAndWait(
        () -> panel.set(new EditorPanel(site, ignored -> {}, ignored -> null)));
    return panel.get();
  }

  private static void openAndWait(EditorPanel panel, Path file) throws Exception {
    var opened = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      panel.onStateChanged(() -> {
        if (file.equals(panel.currentFile())) opened.countDown();
      });
      panel.open(file);
    });
    assertTrue(opened.await(5, TimeUnit.SECONDS), "editor did not open " + file);
  }

  private static void edit(EditorPanel panel, String suffix) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = currentArea(panel);
      area.setCaretPosition(area.getDocument().getLength());
      area.replaceSelection(suffix);
    });
  }

  private static RSyntaxTextArea currentArea(EditorPanel panel) {
    var tabs = find(panel, JTabbedPane.class);
    return find(tabs.getSelectedComponent(), RSyntaxTextArea.class);
  }

  private static String currentText(EditorPanel panel) {
    return currentArea(panel).getText();
  }

  private static void dispose(EditorPanel panel) throws Exception {
    SwingUtilities.invokeAndWait(panel::dispose);
  }

  private static <T extends Component> T find(Component component, Class<T> type) {
    if (type.isInstance(component)) return type.cast(component);
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        var found = find(child, type);
        if (found != null) return found;
      }
    }
    return null;
  }
}
