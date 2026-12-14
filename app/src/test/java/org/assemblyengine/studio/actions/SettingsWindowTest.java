package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.Dialog;
import java.awt.GraphicsEnvironment;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// Settings is a window of its own with a title, not a sheet that has none and stays out of the
/// window list; a window left over from another owner never comes back over a different one.
class SettingsWindowTest {
  private static JFrame owner(String name) {
    var frame = new JFrame(name);
    frame.setSize(600, 400);
    frame.setVisible(true);
    return frame;
  }

  private static void waitForShowing(java.util.function.Supplier<Boolean> showing)
      throws Exception {
    long deadline = System.nanoTime() + 5_000_000_000L;
    while (!showing.get()) {
      if (System.nanoTime() > deadline) throw new AssertionError("The window never showed.");
      Thread.sleep(10);
    }
  }

  @Test
  void settingsIsATitledWindowAndNeverASheet() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "needs a display");
    var frames = new JFrame[2];
    try {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        frames[0] = owner("First window");
        SettingsDialog.show(frames[0], new Context(), EngineChoice.none(), () -> null, null);
      });
      waitForShowing(() -> SettingsDialog.window() != null && SettingsDialog.window().isShowing());
      var first = SettingsDialog.window();
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("Settings", first.getTitle());
        assertFalse(first.isUndecorated());
        assertEquals(Dialog.ModalityType.MODELESS, first.getModalityType());
        assertNull(first.getRootPane().getClientProperty("apple.awt.documentModalSheet"));
        assertSame(frames[0], first.getOwner());
        // Asking again from the same window brings the same window forward.
        SettingsDialog.show(frames[0], new Context(), EngineChoice.none(), () -> null, null);
        assertSame(first, SettingsDialog.window());
      });

      // A window for another owner replaces it: the old one does not linger to be shown later.
      SwingUtilities.invokeAndWait(() -> {
        frames[1] = owner("Second window");
        SettingsDialog.show(frames[1], new Context(), EngineChoice.none(), () -> null, null);
        assertNotSame(first, SettingsDialog.window());
        assertSame(frames[1], SettingsDialog.window().getOwner());
        assertFalse(first.isDisplayable());
      });
      waitForShowing(() -> SettingsDialog.window().isShowing());
      assertTrue(SettingsDialog.window().isShowing());
      assertNotNull(SettingsDialog.window().getTitle());
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        if (SettingsDialog.window() != null) SettingsDialog.window().dispose();
        for (var frame : frames) if (frame != null) frame.dispose();
      });
    }
  }

  private static final class Context implements ActionContext {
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
