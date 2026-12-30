package org.assemblyengine.studio.workspace.inspector;

import java.math.BigDecimal;
import javax.swing.JTextField;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Prose;
import org.jspecify.annotations.Nullable;

/// Reads and writes the exact coordinates a person types for a tool point. Blocks are written with
/// up to three decimals and held as thousandths, so a value that would lose precision is refused
/// instead of rounded.
public final class ExactCoordinates {
  private ExactCoordinates() {}

  public static Prose refusal() {
    var refusal = Prose.small("", "danger-text");
    refusal.setVisible(false);
    return refusal;
  }

  public static @Nullable Point read(DialogScaffold dialog, JTextField field, Prose refusal) {
    try {
      var point = parse(field.getText());
      if (refusal.isVisible()) {
        refusal.setVisible(false);
        field.getAccessibleContext().setAccessibleDescription(null);
        dialog.fit();
      }
      return point;
    } catch (IllegalArgumentException failure) {
      refusal.setText(failure.getMessage());
      refusal.setVisible(true);
      field.getAccessibleContext().setAccessibleDescription(failure.getMessage());
      dialog.fit();
      field.requestFocusInWindow();
      field.selectAll();
      return null;
    }
  }

  static Point parse(String text) {
    var parts = text.strip().split("[\\s,]+", -1);
    if (parts.length != 3) throw new IllegalArgumentException("Enter X, Y and Z in blocks.");
    try {
      return new Point(
          new BigDecimal(parts[0]).movePointRight(3).longValueExact(),
          new BigDecimal(parts[1]).movePointRight(3).longValueExact(),
          new BigDecimal(parts[2]).movePointRight(3).longValueExact());
    } catch (NumberFormatException | ArithmeticException failure) {
      throw new IllegalArgumentException(
          "Enter numbers with up to three decimal places within the coordinate range.", failure);
    }
  }

  public static String text(Point point) {
    return BigDecimal.valueOf(point.x(), 3).toPlainString()
        + ", "
        + BigDecimal.valueOf(point.y(), 3).toPlainString()
        + ", "
        + BigDecimal.valueOf(point.z(), 3).toPlainString();
  }
}
