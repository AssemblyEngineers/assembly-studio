package org.assemblyengine.studio.capture;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ReduceMotion;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.ui.Motion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A capture offers Reduce motion as a running Studio does, from preferences in its own scratch
/// folder, and still never animates.
final class CaptureMotionTest {
  @TempDir Path temporaryDirectory;
  private String reduced;

  @BeforeEach
  void clearProperty() {
    // Starts as a capture process does, with nothing on the command line keeping motion off.
    reduced = System.getProperty(Motion.REDUCED);
    System.clearProperty(Motion.REDUCED);
  }

  @AfterEach
  void restore() throws Exception {
    SwingUtilities.invokeAndWait(CaptureMotion::detach);
    if (reduced == null) System.clearProperty(Motion.REDUCED);
    else System.setProperty(Motion.REDUCED, reduced);
  }

  @Test
  void attachedPreferencesOfferReduceMotionWithoutTurningMotionOn() throws Exception {
    var file = temporaryDirectory.resolve("preferences.properties");
    var preferences = new StudioPreferences(file);
    SwingUtilities.invokeAndWait(() -> {
      CaptureMotion.attach(preferences);
      assertNull(ReduceMotion.unavailableReason(), "Settings draws the checkbox enabled");
      assertFalse(ReduceMotion.selected(), "a fresh preference shows the checkbox clear");
      assertFalse(Motion.enabled(), "a capture shows the end of every change");

      CaptureMotion.detach();
      assertNotNull(ReduceMotion.unavailableReason());
      assertFalse(Motion.enabled());
    });
    assertTrue(Boolean.getBoolean(Motion.REDUCED));
    assertFalse(Files.exists(file), "attaching writes nothing, even to the scratch folder");
  }
}
