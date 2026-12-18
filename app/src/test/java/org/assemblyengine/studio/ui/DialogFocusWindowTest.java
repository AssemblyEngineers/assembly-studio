package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertSame;

import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/// In a real window, the focus a closed dialog gives back to the control that opened it yields to a
/// place the window chose for focus after the dialog closed.
class DialogFocusWindowTest {
  private JFrame frame;
  private JButton opener;
  private JButton chosen;

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      if (frame != null) frame.dispose();
    });
  }

  /// A request for focus reaches the focus owner in a later event. The return, which waits for an
  /// event of its own, must not take the request for an unclaimed window and send focus back.
  @Test
  void theReturnYieldsToARequestStillOnItsWay() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      frame = new JFrame("Dialog focus");
      opener = Buttons.secondary("Opener");
      chosen = Buttons.secondary("Chosen");
      var content = new JPanel();
      content.add(opener);
      content.add(chosen);
      frame.setContentPane(content);
      frame.pack();
      frame.setLocationRelativeTo(null);
      frame.setVisible(true);
      frame.toFront();
    });
    await(() -> frame.isFocused(), "the window to take focus");
    SwingUtilities.invokeAndWait(opener::requestFocusInWindow);
    await(() -> focusOwner() == opener, "the opener to take focus");

    SwingUtilities.invokeAndWait(() -> {
      DialogFocus.restore(frame, opener);
      chosen.requestFocusInWindow();
    });
    // The return runs in the next event. Its own request would name the opener as the window's next
    // focus owner at once.
    SwingUtilities.invokeAndWait(() -> {});
    SwingUtilities.invokeAndWait(() -> assertSame(chosen, frame.getMostRecentFocusOwner()));
    await(() -> focusOwner() == chosen, "the chosen control to keep focus");
  }

  private static Component focusOwner() {
    return KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
  }

  private static void await(BooleanSupplier condition, String what) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (true) {
      var holds = new boolean[1];
      SwingUtilities.invokeAndWait(() -> holds[0] = condition.getAsBoolean());
      if (holds[0]) return;
      if (System.nanoTime() > deadline) throw new AssertionError("Timed out waiting for " + what);
      Thread.onSpinWait();
    }
  }
}
