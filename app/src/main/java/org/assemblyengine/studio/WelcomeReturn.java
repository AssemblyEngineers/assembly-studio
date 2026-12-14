package org.assemblyengine.studio;

import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.awt.desktop.AppReopenedListener;
import java.util.function.BooleanSupplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;

/// Brings the welcome window back when no window is left, as Xcode and JetBrains do: after the last
/// site window closes, and when the Dock icon is clicked with nothing on screen.
final class WelcomeReturn {
  private final BooleanSupplier windowOnScreen;
  private final BooleanSupplier starting;
  private final ReopenAfterQuit reopenAfterQuit;
  private final Runnable showWelcome;

  WelcomeReturn(
      BooleanSupplier windowOnScreen,
      BooleanSupplier starting,
      ReopenAfterQuit reopenAfterQuit,
      Runnable showWelcome) {
    this.windowOnScreen = windowOnScreen;
    this.starting = starting;
    this.reopenAfterQuit = reopenAfterQuit;
    this.showWelcome = showWelcome;
  }

  /// A window has closed. The check waits until the window is gone, and until a site that replaces
  /// it is on screen, so it sees the windows that remain.
  void windowClosed() {
    SwingUtilities.invokeLater(this::showIfNoWindow);
  }

  void showIfNoWindow() {
    if (!reopenAfterQuit.quitting() && !starting.getAsBoolean() && !windowOnScreen.getAsBoolean())
      showWelcome.run();
  }

  /// The listener the system calls when the Dock icon is clicked.
  AppReopenedListener dockClick() {
    return event -> {
      StudioDiagnostics.record("native reopen received pid=" + ProcessHandle.current().pid());
      if (!reopenAfterQuit.deferReopen()) {
        // A native quit callback may already have queued the start of quit on the EDT.
        SwingUtilities.invokeLater(() -> {
          if (!reopenAfterQuit.deferReopen()) showIfNoWindow();
        });
      }
    };
  }

  /// Listens for Dock clicks where the desktop reports them.
  void installDockClick() {
    if (GraphicsEnvironment.isHeadless() || !Desktop.isDesktopSupported()) return;
    var desktop = Desktop.getDesktop();
    if (desktop.isSupported(Desktop.Action.APP_EVENT_REOPENED))
      desktop.addAppEventListener(dockClick());
  }
}
