package org.assemblyengine.studio.workspace;

import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;

final class WorkspaceStateTestSupport {
  private WorkspaceStateTestSupport() {}

  @FunctionalInterface
  interface Condition {
    boolean holds() throws Exception;
  }

  /// Wakes the test on UI publication or a change in action admission. The wait owns this
  /// workspace's single state callback until the condition is observed.
  static boolean await(WorkspaceView view, Duration timeout, Condition condition) throws Exception {
    var changes = new ArrayBlockingQueue<Boolean>(1);
    Runnable wake = () -> changes.offer(true);
    var unsubscribe =
        ExtensionUiFixture.edt(() -> {
          view.onStateChanged(wake);
          return view.onAvailabilityChanged(wake);
        });
    try {
      // Checking after registration includes states published before the wait started.
      long deadline = System.nanoTime() + timeout.toNanos();
      while (!condition.holds()) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0 || changes.poll(remaining, TimeUnit.NANOSECONDS) == null)
          return condition.holds();
      }
      return true;
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        unsubscribe.run();
        view.onStateChanged(() -> {});
      });
    }
  }
}
