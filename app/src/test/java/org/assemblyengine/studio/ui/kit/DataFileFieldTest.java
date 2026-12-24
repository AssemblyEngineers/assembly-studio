package org.assemblyengine.studio.ui.kit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import javax.swing.AbstractButton;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

final class DataFileFieldTest {
  private static final String LINE =
      "The library fixture.test has changed since the site locked it.";

  // Plant: a line beside its icon measured at the row's whole width, which squeezes the buttons and
  // cuts a sentence that wraps only in the narrower width it is painted in.
  @Test
  void theLineBesideTheErrorMarkFitsAtEveryWidth() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var control =
          new DataFileField(new JTextField("kits/yard.aekit", 10), "Kit", () -> {}, () -> {});
      control.setName("kit");
      var row = new FormRow("Kit", control, refused -> {});
      control.state(LINE, true, true);
      var chooser = find(control, AbstractButton.class, "choose-kit");
      var line = find(control, JTextArea.class, null);

      for (int width = 240; width <= 440; width += 2) {
        lay(row, width);
        assertEquals(chooser.getPreferredSize().width, chooser.getWidth(), "squeezed at " + width);
        try {
          var last = line.modelToView2D(LINE.length());
          assertTrue(last.getMaxY() <= line.getHeight(), "cut at " + width);
        } catch (BadLocationException impossible) {
          throw new AssertionError(impossible);
        }
      }
    });
  }

  /// Lays the row out as its column would, giving it the height it asks for.
  private static void lay(FormRow row, int width) {
    for (int pass = 0; pass < 3; pass++) {
      row.setSize(width, row.getHeight());
      deep(row);
      row.setSize(width, row.getPreferredSize().height);
      deep(row);
    }
  }

  private static void deep(Component component) {
    component.invalidate();
    if (component instanceof Container container) {
      container.doLayout();
      for (var child : container.getComponents()) deep(child);
    }
  }

  private static <T extends Component> T find(Container root, Class<T> type, String name) {
    for (var child : root.getComponents()) {
      if (type.isInstance(child) && (name == null || name.equals(child.getName())))
        return type.cast(child);
      if (child instanceof Container container) {
        var found = find(container, type, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
