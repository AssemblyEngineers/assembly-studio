package org.assemblyengine.studio.capture;

import org.assemblyengine.studio.actions.ReduceMotion;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.ui.Motion;

/// Gives the Reduce motion command a capture's own preferences, so Settings offers it as a running
/// Studio does, while every transition stays instant.
///
/// Without preferences the command says Studio has no settings folder, and Settings draws its
/// checkbox disabled, which a running Studio never shows. The preferences a capture attaches live
/// in its scratch home, never the person's own. Attaching them would turn motion on, since Reduce
/// motion starts cleared, so the reduced-motion property is set first: [Motion#enabled] reads it on
/// every call and stays false whatever the preference says. A capture is a still image and must
/// show the end of every change.
final class CaptureMotion {
  private CaptureMotion() {}

  /// Keeps motion off for the rest of this process, then attaches `preferences`. Call on the event
  /// dispatch thread.
  static void attach(StudioPreferences preferences) {
    System.setProperty(Motion.REDUCED, "true");
    ReduceMotion.use(preferences);
  }

  /// Detaches the preferences again, so the next capture starts from its own. Call on the event
  /// dispatch thread.
  static void detach() {
    ReduceMotion.use(null);
  }
}
