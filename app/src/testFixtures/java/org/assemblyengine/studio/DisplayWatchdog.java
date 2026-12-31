package org.assemblyengine.studio;

import java.awt.Dialog;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.AWTEventListener;
import java.awt.event.WindowEvent;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/// Covers setup, the test and teardown. An interrupt alone cannot end a modal nested event loop.
public final class DisplayWatchdog implements BeforeEachCallback, AfterEachCallback {
  private static final Duration LIMIT = Duration.ofMinutes(2);
  private final AtomicReference<String> dialogs = new AtomicReference<>("none");
  private final AWTEventListener listener =
      event -> {
        if (event instanceof WindowEvent)
          dialogs.set(
              Arrays.stream(Window.getWindows())
                  .filter(Dialog.class::isInstance)
                  .map(Dialog.class::cast)
                  .filter(Dialog::isShowing)
                  .map(Dialog::getTitle)
                  .toList()
                  .toString());
      };
  private Runnable cancel;

  @Override
  public void beforeEach(ExtensionContext context) {
    if (!Boolean.getBoolean("studio.displayWatchdog")) return;
    // Keep the last titles on the EDT. The watchdog never has to ask the EDT to answer.
    Toolkit.getDefaultToolkit().addAWTEventListener(listener, java.awt.AWTEvent.WINDOW_EVENT_MASK);
    cancel = start(context.getUniqueId(), LIMIT, dialogs::get);
  }

  @Override
  public void afterEach(ExtensionContext context) {
    if (cancel == null) return;
    Toolkit.getDefaultToolkit().removeAWTEventListener(listener);
    cancel.run();
    cancel = null;
  }

  static Runnable start(String test, Duration limit, Supplier<String> dialogs) {
    var armed = new AtomicBoolean(true);
    var worker = Thread.currentThread();
    var timer =
        Thread.ofPlatform()
            .daemon()
            .name("display-test-watchdog")
            .start(() -> {
              try {
                Thread.sleep(limit);
              } catch (InterruptedException cancelled) {
                return;
              }
              if (!armed.compareAndSet(true, false)) return;
              try {
                System.err.println(
                    "Display test exceeded " + limit + ": " + test + ". Dialogs: " + dialogs.get());
                Thread.getAllStackTraces()
                    .forEach((thread, trace) -> {
                      if (thread == worker || thread.getName().startsWith("AWT-EventQueue")) {
                        System.err.println(thread.getName());
                        for (var frame : trace) System.err.println("    at " + frame);
                      }
                    });
                System.err.flush();
              } finally {
                // Only the display test worker runs this guard. Shutdown hooks may themselves wait
                // on Swing.
                Runtime.getRuntime().halt(1);
              }
            });
    return () -> {
      if (armed.compareAndSet(true, false)) timer.interrupt();
    };
  }
}
