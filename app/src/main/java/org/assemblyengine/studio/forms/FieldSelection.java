package org.assemblyengine.studio.forms;

import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.util.function.BooleanSupplier;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

/// A caret and its anchor are meaningful only for the spelling they were taken from.
record FieldSelection(String spelling, int mark, int dot) {
  FieldSelection(JTextField field) {
    this(field.getText(), field.getCaret().getMark(), field.getCaret().getDot());
  }

  boolean matches(JTextField field) {
    return spelling.equals(field.getText());
  }

  boolean apply(JTextField field) {
    if (!matches(field)) return false;
    field.setCaretPosition(mark);
    field.moveCaretPosition(dot);
    return true;
  }

  void restoreOnFocus(JTextField field, BooleanSupplier current) {
    if (!matches(field)) return;
    field.addFocusListener(
        new FocusAdapter() {
          private boolean left;

          @Override
          public void focusGained(FocusEvent event) {
            if (left) return;
            // The look and feel can select the field after delivering its first focus event.
            SwingUtilities.invokeLater(() -> {
              field.removeFocusListener(this);
              if (!left && current.getAsBoolean() && field.isFocusOwner()) apply(field);
            });
          }

          @Override
          public void focusLost(FocusEvent event) {
            left = true;
            field.removeFocusListener(this);
          }
        });
  }
}
