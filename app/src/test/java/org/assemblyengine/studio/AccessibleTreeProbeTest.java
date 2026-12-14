package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

class AccessibleTreeProbeTest {
  @Test
  void controlAuditsPruneHiddenBranchesButTheLeakAuditReportsTheirText() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var panel = new JPanel();
      var shown = new JButton();
      shown.setName("shown");
      panel.add(shown);

      var hidden = new JPanel();
      hidden.setName("hidden");
      hidden.add(new JButton());
      hidden.add(placeholderField());
      var note = new JTextField("Hidden note");
      note.setName("note");
      note.getAccessibleContext().setAccessibleName("Note");
      hidden.add(note);
      hidden.setVisible(false);
      panel.add(hidden);

      assertEquals(
          List.of("no name  [JPanel > JPanel > JButton#shown]"),
          AccessibleTreeProbe.unnamed(panel));
      assertEquals(List.of(), AccessibleTreeProbe.unvalued(panel));
      assertEquals(
          List.of(
              "name \"Bench interval\"  [JPanel > JPanel > JPanel#hidden <<HIDDEN>> > JTextField#interval]",
              "name \"Note\"  [JPanel > JPanel > JPanel#hidden <<HIDDEN>> > JTextField#note]",
              "text \"Hidden note\"  [JPanel > JPanel > JPanel#hidden <<HIDDEN>> > JTextField#note]"),
          AccessibleTreeProbe.leaks(panel));
    });
  }

  @Test
  void valueAuditsReportThePlaceholderAndComboSelectionInTreeOrder() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var panel = new JPanel();
      var field = placeholderField();
      var combo = new JComboBox<>(new String[] {"Match nearby ground"});
      combo.setName("choice");
      combo.getAccessibleContext().setAccessibleName("Replanting");
      combo.setSelectedIndex(-1);
      panel.add(field);
      panel.add(combo);

      assertEquals(List.of(), AccessibleTreeProbe.unnamed(panel));
      assertEquals(
          List.of(
              "shows \"6\" but says \"\"  [JPanel > JPanel > JTextField#interval]",
              "selected row has no name  [JPanel > JPanel > JComboBox#choice]"),
          AccessibleTreeProbe.unvalued(panel));
      field.setText("6");
      combo.setSelectedIndex(0);
      assertEquals(List.of(), AccessibleTreeProbe.unvalued(panel));
    });
  }

  private static JTextField placeholderField() {
    var field = new JTextField();
    field.setName("interval");
    field.getAccessibleContext().setAccessibleName("Bench interval");
    field.putClientProperty("JTextField.placeholderText", "6");
    return field;
  }
}
