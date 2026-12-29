package org.assemblyengine.studio.actions;

import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.ui.Motion;
import org.jspecify.annotations.Nullable;

/// The `app.reduce-motion` command: a preference that keeps every transition instant.
///
/// Motion is one setting for the whole application, like the theme, so this command answers the
/// same in every window rather than through each window's own bindings. Welcome screens and site
/// workspaces both route the id here.
///
/// The preference only turns motion off. With it cleared, `-Dstudio.reducedMotion=true` still keeps
/// Studio still, since [Motion#enabled] checks that property on every read.
public final class ReduceMotion {
  /// The action id.
  public static final String ID = "app.reduce-motion";

  // Read and written on the event dispatch thread only, like Motion's own switch. Null until Studio
  // starts, so tests and captures that never call [#use] cannot change the person's preferences.
  private static @Nullable StudioPreferences preferences;

  private ReduceMotion() {}

  /// Reads the preference from `stored` and applies it to [Motion]. Studio's main entry point calls
  /// this once its preferences have loaded; a test passes its own isolated preferences and then
  /// null to detach them.
  public static void use(@Nullable StudioPreferences stored) {
    preferences = stored;
    Motion.enable(stored != null && !stored.reduceMotion());
  }

  /// Whether the preference is on.
  public static boolean selected() {
    return preferences != null && preferences.reduceMotion();
  }

  /// Why the command cannot run, or null when it can.
  public static @Nullable String unavailableReason() {
    return preferences == null
        ? "Studio can’t save preferences without its settings folder."
        : null;
  }

  /// Flips the preference and applies it at once. The file is written in the background, so the
  /// change shows even when the write fails.
  public static void toggle() {
    if (preferences == null) return;
    boolean reduce = !preferences.reduceMotion();
    preferences.setReduceMotion(reduce);
    Motion.enable(!reduce);
  }
}
