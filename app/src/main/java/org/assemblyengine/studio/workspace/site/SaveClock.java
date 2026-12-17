package org.assemblyengine.studio.workspace.site;

import javax.swing.Timer;

/// Times the feedback for a design edit that is saving: "Saving…" after a second and the offer to
/// cancel after ten. Studio uses wall time; a test moves a manual clock so it reaches ten seconds
/// at once.
public interface SaveClock {
  long nanoTime();

  /// A one-shot alarm that runs `onEdt` on the event thread.
  Alarm alarm(Runnable onEdt);

  interface Alarm {
    /// Sets the alarm to ring once after `delayMillis`, replacing when it was set to ring.
    void restart(int delayMillis);

    void stop();
  }

  SaveClock WALL =
      new SaveClock() {
        @Override
        public long nanoTime() {
          return System.nanoTime();
        }

        @Override
        public Alarm alarm(Runnable onEdt) {
          var timer = new Timer(0, event -> onEdt.run());
          timer.setRepeats(false);
          return new Alarm() {
            @Override
            public void restart(int delayMillis) {
              timer.setInitialDelay(delayMillis);
              timer.restart();
            }

            @Override
            public void stop() {
              timer.stop();
            }
          };
        }
      };
}
