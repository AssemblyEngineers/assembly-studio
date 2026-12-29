package org.assemblyengine.studio.actions;

import org.jspecify.annotations.Nullable;

/// What the app, rather than one window, does with its windows. The app installs it once; a
/// window's menus and key bindings reach it through the action registry.
public final class AppWindows {
  private static volatile @Nullable Runnable welcome;

  private AppWindows() {}

  /// Sets what "Welcome to Assembly Studio" does: show the welcome window, or bring it forward.
  public static void onWelcome(Runnable show) {
    welcome = show;
  }

  /// Why the welcome window cannot be shown here, or null when it can.
  static @Nullable String welcomeUnavailableReason() {
    return welcome == null ? "The welcome window is not available in this session." : null;
  }

  static void showWelcome() {
    var show = welcome;
    if (show != null) show.run();
  }
}
