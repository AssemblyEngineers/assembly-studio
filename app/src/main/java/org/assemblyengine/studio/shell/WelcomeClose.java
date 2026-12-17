package org.assemblyengine.studio.shell;

import java.util.function.BooleanSupplier;
import org.assemblyengine.studio.lifecycle.QuitCoordinator;

/// How the Welcome window takes part in quitting.
///
/// Welcome holds no work, so it never asks anything. It only agrees to close, and it closes in the
/// commit step that runs after every window has agreed. A window with unsaved work can still cancel
/// the quit, and then Welcome stays open and nothing of it has changed.
public final class WelcomeClose {
  private WelcomeClose() {}

  /// @param open whether the window is still on screen, checked again before the commit
  /// @param close closes the window
  public static QuitCoordinator.Participant participant(BooleanSupplier open, Runnable close) {
    return done -> done.accept(new QuitCoordinator.PreparedClose(open, close));
  }
}
