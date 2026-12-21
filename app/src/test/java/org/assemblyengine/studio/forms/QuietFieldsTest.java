package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.MouseEvent;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

final class QuietFieldsTest {
  private static String style(JTextField field) {
    return String.valueOf(field.getClientProperty("FlatLaf.style"));
  }

  @Test
  void aReadOnlyFieldRestsWithoutAnEdgeExceptInHighContrast() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var field = new JTextField("4");
      field.setEnabled(false);
      var root = new JPanel();
      root.add(field);
      QuietFields.apply(root);
      String fill = StudioTheme.hex("inspector-field");
      assertTrue(style(field).contains("disabledBorderColor: " + fill), style(field));

      StudioTheme.install(Theme.HIGH_CONTRAST);
      field.updateUI();
      String edge = StudioTheme.hex("inspector-field-edge");
      assertTrue(style(field).contains("disabledBorderColor: " + edge), style(field));
    });
  }

  @Test
  void hoverBringsBackTheStrongEdgeAndLeavingRestoresTheSoftOne() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.LIGHT);
      var field = new JTextField("4");
      QuietFields.apply(field);
      String rest = "borderColor: " + StudioTheme.hex("inspector-field-edge");
      String hover = "borderColor: " + StudioTheme.hex("border-strong");
      assertTrue(style(field).contains(rest), style(field));
      for (var l : field.getMouseListeners())
        l.mouseEntered(new MouseEvent(field, MouseEvent.MOUSE_ENTERED, 0, 0, 1, 1, 0, false));
      assertTrue(style(field).contains(hover), style(field));
      for (var l : field.getMouseListeners())
        l.mouseExited(new MouseEvent(field, MouseEvent.MOUSE_EXITED, 0, 0, -1, -1, 0, false));
      assertTrue(style(field).contains(rest), style(field));
      assertFalse(style(field).contains(hover));
    });
  }

  @Test
  void aFieldIsStyledOnce() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var field = new JTextField();
      QuietFields.apply(field);
      int listeners = field.getMouseListeners().length;
      QuietFields.apply(field);
      assertEquals(listeners, field.getMouseListeners().length);
    });
  }
}
