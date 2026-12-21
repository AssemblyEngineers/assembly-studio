package org.assemblyengine.studio.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.Container;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.junit.jupiter.api.Test;

class DrawingPromptMeasurementTest {
  /// The measurement once read "Width 1 blocks". The unit follows the count the field shows,
  /// including a value the builder is still typing, for every dimension the tool asks about.
  @Test
  void oneBlockIsSingular() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var prompt = new DrawingPrompt();
      for (var dimension :
          new MeasurementModel.Dimension[] {
            MeasurementModel.Dimension.WIDTH,
            MeasurementModel.Dimension.LENGTH,
            MeasurementModel.Dimension.HEIGHT
          }) {
        prompt.measurement(state(dimension, 1, null), false);
        assertEquals("block", unit(prompt), dimension + " of 1");
        prompt.measurement(state(dimension, 2, null), false);
        assertEquals("blocks", unit(prompt), dimension + " of 2");
        prompt.measurement(state(dimension, 2, "1"), false);
        assertEquals("block", unit(prompt), dimension + " while 1 is typed");
        prompt.measurement(state(dimension, 1, "12"), false);
        assertEquals("blocks", unit(prompt), dimension + " while 12 is typed");
      }
    });
  }

  private static MeasurementModel.State state(
      MeasurementModel.Dimension dimension, long value, String typed) {
    return new MeasurementModel.State(true, dimension, "Width", value, typed, null);
  }

  private static String unit(DrawingPrompt prompt) {
    var field = find(prompt);
    return ((JLabel) field.input().getClientProperty("JTextField.trailingComponent")).getText();
  }

  private static NumberField find(Container root) {
    for (var child : root.getComponents()) {
      if (child instanceof NumberField field) return field;
      if (child instanceof Container container) {
        var found = find(container);
        if (found != null) return found;
      }
    }
    return null;
  }
}
