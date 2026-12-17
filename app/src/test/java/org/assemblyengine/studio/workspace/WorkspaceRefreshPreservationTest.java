package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;

class WorkspaceRefreshPreservationTest {
  @Test
  void registeredThemeAndRecordedServerRefreshesPreserveDirtyEditorState() throws Exception {
    var root = Path.of(System.getProperty("studio.root", "."));
    var site = DemoSite.open(root.resolve("demo/sites/neotrains-east"));
    var viewRef = new AtomicReference<WorkspaceView>();
    var panelRef = new AtomicReference<EditorPanel>();
    var opened = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new WorkspaceView(site);
      viewRef.set(view);
      panelRef.set(find(view, EditorPanel.class));
      view.onStateChanged(() -> {
        var panel = panelRef.get();
        if (!panel.isBusy() && panel.currentFile() != null) opened.countDown();
      });
      var panel = panelRef.get();
      if (!panel.isBusy() && panel.currentFile() != null) opened.countDown();
    });

    var view = viewRef.get();
    var panel = panelRef.get();
    try {
      assertTrue(opened.await(5, TimeUnit.SECONDS), "The initial editor tab should load");
      var expected = new AtomicReference<String>();
      var saved = new AtomicReference<String>();
      var caret = new AtomicInteger();
      SwingUtilities.invokeAndWait(() -> {
        var area = currentArea(panel);
        var original = area.getText();
        saved.set(original);
        area.append("\nlocal unsaved edit");
        area.setCaretPosition(Math.min(9, area.getDocument().getLength()));
        caret.set(area.getCaretPosition());
        expected.set(area.getText());
        assertTrue(panel.currentDirty());
        assertTrue(area.canUndo());
        assertFalse(original.equals(expected.get()));
      });

      for (var theme : new Theme[] {Theme.LIGHT, Theme.HIGH_CONTRAST, Theme.DARK}) {
        SwingUtilities.invokeAndWait(() -> {
          view.run(themeAction(theme));
          assertEquals(theme, StudioTheme.current());
          assertPreserved(panel, expected.get(), caret.get());
        });
      }

      for (var state :
          new LanguageServer.State[] {
            LanguageServer.State.READY,
            LanguageServer.State.PAUSED,
            LanguageServer.State.RELOADING,
            LanguageServer.State.STOPPED
          }) {
        SwingUtilities.invokeAndWait(() -> {
          view.serverState(state);
          assertEquals(state, site.lsp().state());
          assertPreserved(panel, expected.get(), caret.get());
        });
      }

      SwingUtilities.invokeAndWait(() -> {
        view.run("edit.undo");
        assertEquals(saved.get(), panel.currentText());
        assertFalse(panel.currentDirty());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static String themeAction(Theme theme) {
    return switch (theme) {
      case DARK -> "view.theme-dark";
      case LIGHT -> "view.theme-light";
      case HIGH_CONTRAST -> "view.theme-hc";
    };
  }

  private static void assertPreserved(EditorPanel panel, String expectedText, int expectedCaret) {
    var area = currentArea(panel);
    assertEquals(expectedText, area.getText());
    assertTrue(panel.currentDirty(), "Refresh must not mark unsaved text clean");
    assertTrue(area.canUndo(), "Refresh must retain the user's undo history");
    assertEquals(expectedCaret, area.getCaretPosition(), "Refresh must preserve the caret");
  }

  private static RSyntaxTextArea currentArea(EditorPanel panel) {
    var tabs = find(panel, JTabbedPane.class);
    var selected = (Container) tabs.getSelectedComponent();
    var area = find(selected, RSyntaxTextArea.class);
    if (area == null) throw new AssertionError("Current tab has no text area");
    return area;
  }

  private static <T extends Component> T find(Container root, Class<T> type) {
    for (var child : root.getComponents()) {
      if (type.isInstance(child)) return type.cast(child);
      if (child instanceof Container container) {
        var found = find(container, type);
        if (found != null) return found;
      }
    }
    return null;
  }
}
