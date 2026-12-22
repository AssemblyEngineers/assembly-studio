package org.assemblyengine.studio.extensions;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.SecondaryLoop;
import java.awt.Toolkit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;

/// A consent question a test keeps open the way a modal dialog is: events go on running until the
/// test answers it.
public final class HeldQuestion {
  private final CountDownLatch open = new CountDownLatch(1);
  private SecondaryLoop loop;

  /// For a prompt, on the EDT. Returns true once [#answer] is called.
  public boolean ask() {
    loop = Toolkit.getDefaultToolkit().getSystemEventQueue().createSecondaryLoop();
    open.countDown();
    loop.enter();
    return true;
  }

  public void awaitOpen() throws InterruptedException {
    assertTrue(open.await(10, TimeUnit.SECONDS), "the question was never asked");
  }

  /// Allows it. Safe to call again, and before the question was ever asked.
  public void answer() {
    SwingUtilities.invokeLater(() -> {
      if (loop != null) loop.exit();
    });
  }
}
