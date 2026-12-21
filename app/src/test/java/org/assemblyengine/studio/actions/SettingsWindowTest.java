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
import java.awt.event.ActionEvent;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.junit.jupiter.api.Test;

/// Settings is a window of its own with a title, not a sheet that has none and stays out of the
/// window list; a window left over from another owner never comes back over a different one. Where
/// the screen can show a see-through window it is drawn as the rounded card a sheet is.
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
        assertEquals("Settings", first.getAccessibleContext().getAccessibleName());
        // A card where the screen allows one, and the ordinary titled window elsewhere.
        var scaffold = DialogScaffold.contentOf(first);
        assertEquals(scaffold.drawsCard(), first.isUndecorated());
        assertEquals("Settings", scaffold.headingText());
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

  /// The card opens centred over its window, Escape closes it, and focus goes back to the control
  /// that had it before.
  @Test
  void escapeClosesTheCardAndFocusReturnsToTheWindow() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "needs a display");
    var frame = new JFrame[1];
    var field = new JTextField[1];
    try {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        frame[0] = owner("Window");
        frame[0].setBounds(160, 120, 1000, 700);
        field[0] = new JTextField("design");
        frame[0].add(field[0]);
        frame[0].validate();
        field[0].requestFocusInWindow();
      });
      waitForShowing(() -> field[0].isFocusOwner());
      SwingUtilities.invokeAndWait(() ->
          SettingsDialog.show(frame[0], new Context(), EngineChoice.none(), () -> null, null));
      waitForShowing(() -> SettingsDialog.window() != null && SettingsDialog.window().isShowing());
      var window = SettingsDialog.window();
      SwingUtilities.invokeAndWait(() -> {
        var owner = frame[0].getBounds();
        var card = window.getBounds();
        assertEquals(owner.getCenterX(), card.getCenterX(), 1, card + " over " + owner);
        var scaffold = DialogScaffold.contentOf(window);
        var escape =
            scaffold
                .getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                .get(KeyStroke.getKeyStroke("ESCAPE"));
        scaffold.getActionMap().get(escape).actionPerformed(new ActionEvent(scaffold, 0, ""));
        assertFalse(window.isDisplayable());
        assertNull(SettingsDialog.window());
      });
      waitForShowing(() -> field[0].isFocusOwner());
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        if (SettingsDialog.window() != null) SettingsDialog.window().dispose();
        if (frame[0] != null) frame[0].dispose();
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
