package org.assemblyengine.studio.workspace;

import java.time.Duration;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.workspace.site.SaveClock;

/// Save feedback time that moves only when the test moves it.
public final class ManualSaveClock implements SaveClock {
  private long now;
  private Runnable ring;
  private long due = Long.MAX_VALUE;

  @Override
  public long nanoTime() {
    return now;
  }

  @Override
  public Alarm alarm(Runnable onEdt) {
    return new Alarm() {
      @Override
      public void restart(int delayMillis) {
        ring = onEdt;
        due = now + Duration.ofMillis(delayMillis).toNanos();
      }

      @Override
      public void stop() {
        if (ring == onEdt) due = Long.MAX_VALUE;
      }
    };
  }

  /// Moves time on by `step` on the event thread, ringing the alarm each time it falls due.
  public void advance(Duration step) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      long target = now + step.toNanos();
      while (due <= target) {
        now = due;
        due = Long.MAX_VALUE;
        ring.run();
      }
      now = target;
    });
  }
}
