package org.assemblyengine.studio.workspace.drawing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.nio.file.Path;
import java.util.List;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.tools.ToolSession;
import org.junit.jupiter.api.Test;

/// The workspace-wide key dispatcher drives an open drawing from anywhere in the window, and the
/// panel removes it when it closes.
class WorkspaceDrawingKeysTest {
  @Test
  void escapeFromTheWorkspaceCancelsTheDrawingUntilThePanelCloses() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var focus = new Focus();
          var ui = new ToolPanelHarness(recordedTools())) {
        var workspace = new JPanel();
        workspace.add(ui.view);
        ui.panel.watchDrawingEscape(workspace);
        assertEquals(1, focus.dispatchers());

        ui.panel.startDrawing(draft());
        assertTrue(focus.press(ui.view, KeyEvent.VK_ESCAPE), "Escape is consumed");
        assertNull(ui.panel.session().hostDraft(), "the drawing was cancelled");

        ui.panel.startDrawing(draft());
        ui.panel.close();
        assertEquals(0, focus.dispatchers(), "closing removes the dispatcher");
        assertFalse(focus.press(ui.view, KeyEvent.VK_ESCAPE));
      }
    });
  }

  private static ToolSession.HostDraft draft() {
    return new ToolSession.HostDraft(
        "Draw outline", new ToolClient.Sequence(1, 4, false), List.of(), (points, done) -> {});
  }

  private static RecordedServe recordedTools() {
    return new RecordedServe(
        Path.of(System.getProperty("studio.root", ".."))
            .resolve("fixtures/test-extension/recordings"));
  }

  private static final class Focus extends DefaultKeyboardFocusManager implements AutoCloseable {
    private final KeyboardFocusManager previous = getCurrentKeyboardFocusManager();

    Focus() {
      setCurrentKeyboardFocusManager(this);
    }

    int dispatchers() {
      var all = getKeyEventDispatchers();
      return all == null ? 0 : all.size();
    }

    boolean press(JComponent source, int code) {
      setGlobalFocusOwner(source);
      var event = new KeyEvent(source, KeyEvent.KEY_PRESSED, 0, 0, code, KeyEvent.CHAR_UNDEFINED);
      var all = getKeyEventDispatchers();
      return all != null && all.stream().anyMatch(dispatcher -> dispatcher.dispatchKeyEvent(event));
    }

    @Override
    public void close() {
      setGlobalFocusOwner(null);
      setCurrentKeyboardFocusManager(previous);
    }
  }
}
