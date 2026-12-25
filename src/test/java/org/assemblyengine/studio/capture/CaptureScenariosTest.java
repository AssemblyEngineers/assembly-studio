package org.assemblyengine.studio.capture;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.DataFileField;
import org.junit.jupiter.api.Test;

/// What the capture scenarios wait for, checked headless, since the scenarios need a window.
class CaptureScenariosTest {
  @Test
  void theKitIsOpenedOnlyOnceItsButtonCanBePressed() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var field = new DataFileField(new JTextField(), "kit", null, () -> {});
      field.setName("field-kit");

      assertFalse(CaptureScenarios.opensKit(field), "the engine has yet to describe the kit");
      field.state("Kit yard", false, true);

      assertTrue(CaptureScenarios.opensKit(field));
    });
  }
}
