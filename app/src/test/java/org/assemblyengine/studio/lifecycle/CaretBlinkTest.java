package org.assemblyengine.studio.lifecycle;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.EventQueue;
import javax.swing.BoxLayout;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import org.junit.jupiter.api.Test;

class CaretBlinkTest {
  @Test
  void quietStopsEveryCaretInTheTree() throws Exception {
    EventQueue.invokeAndWait(() -> {
      var field = new JTextField("x");
      var area = new JTextArea("y");
      var inner = new JPanel();
      inner.add(area);
      var root = new JPanel();
      root.setLayout(new BoxLayout(root, BoxLayout.Y_AXIS));
      root.add(field);
      root.add(inner);
      // A caret that never heard its focus leave keeps blinking, and so keeps its timer.
      field.getCaret().setVisible(true);
      area.getCaret().setVisible(true);
      assertTrue(field.getCaret().isVisible());
      assertTrue(area.getCaret().isVisible());

      CaretBlink.quiet(root);

      assertFalse(field.getCaret().isVisible());
      assertFalse(area.getCaret().isVisible());
    });
  }
}
