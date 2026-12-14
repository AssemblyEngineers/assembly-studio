package org.assemblyengine.studio.ui.kit;

import java.awt.BorderLayout;
import java.awt.GridLayout;
import java.util.function.BiConsumer;
import javax.swing.JLabel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.StudioPanel;

/// A pair of coordinates whose maximum cannot be below its minimum on any axis.
public final class BoxField extends StudioPanel {
  public record Point(long x, long y, long z) {
    long axis(int index) {
      return switch (index) {
        case 0 -> x;
        case 1 -> y;
        case 2 -> z;
        default -> throw new IndexOutOfBoundsException(index);
      };
    }

    Point with(int axis, long value) {
      return switch (axis) {
        case 0 -> new Point(value, y, z);
        case 1 -> new Point(x, value, z);
        case 2 -> new Point(x, y, value);
        default -> throw new IndexOutOfBoundsException(axis);
      };
    }
  }

  private Point min;
  private Point max;
  private final CoordinateField minimum;
  private final CoordinateField maximum;
  private final JLabel message = StudioTheme.fg(new JLabel(), "danger-text");
  private BiConsumer<Point, Point> commit = (lo, hi) -> {};

  public BoxField(String name, Point min, Point max) {
    super(new BorderLayout(0, StudioTheme.px("space-4")));
    setOpaque(false);
    this.min = min;
    this.max = max;
    minimum = new CoordinateField(name + " Min", min.x(), min.y(), min.z());
    maximum = new CoordinateField(name + " Max", max.x(), max.y(), max.z());
    var rows = new StudioPanel(new GridLayout(2, 1, 0, StudioTheme.px("space-4")));
    rows.setOpaque(false);
    rows.add(new FormRow("Min", minimum));
    rows.add(new FormRow("Max", maximum));
    add(rows, BorderLayout.CENTER);
    message.setFont(StudioTheme.font("ui-small"));
    message.setIcon(
        org.assemblyengine.studio.ui.Icons.get("error", StudioTheme.px("icon-sm"), "danger-text"));
    message.setIconTextGap(StudioTheme.px("space-4"));
    message.setVisible(false);
    add(message, BorderLayout.SOUTH);
    minimum.onCommit((axis, value) -> submit(true, axis, value));
    maximum.onCommit((axis, value) -> submit(false, axis, value));
    getAccessibleContext().setAccessibleName(name);
  }

  @Override
  public java.awt.Dimension getMaximumSize() {
    return new java.awt.Dimension(Integer.MAX_VALUE, getPreferredSize().height);
  }

  public CoordinateField minimum() {
    return minimum;
  }

  public CoordinateField maximum() {
    return maximum;
  }

  public void onCommit(BiConsumer<Point, Point> listener) {
    commit = listener;
  }

  public void setDisabledReason(String reason) {
    minimum.setDisabledReason(reason);
    maximum.setDisabledReason(reason);
  }

  public void setPending(boolean pending) {
    minimum.setPending(pending);
    maximum.setPending(pending);
  }

  public String sizeText() {
    var parts = new String[3];
    for (int axis = 0; axis < parts.length; axis++) {
      parts[axis] =
          java.math.BigInteger.valueOf(max.axis(axis))
              .subtract(java.math.BigInteger.valueOf(min.axis(axis)))
              .add(java.math.BigInteger.ONE)
              .toString();
    }
    return String.join(" × ", parts);
  }

  public void setValues(Point min, Point max) {
    this.min = min;
    this.max = max;
    minimum.setValues(min.x(), min.y(), min.z());
    maximum.setValues(max.x(), max.y(), max.z());
    setInvalidMessage(null);
  }

  public void setInvalidMessage(String text) {
    message.setText(text == null ? "" : org.assemblyengine.studio.ui.Html.literal(text));
    message.getAccessibleContext().setAccessibleName(text);
    message.setVisible(text != null && !text.isEmpty());
    revalidate();
  }

  private void submit(boolean low, int axis, long value) {
    for (int index = 0; index < 3; index++) {
      if (minimum.axis(index).invalidMessage() != null
          || maximum.axis(index).invalidMessage() != null) return;
    }
    Point lo = low ? min.with(axis, value) : min;
    Point hi = low ? max : max.with(axis, value);
    if (lo.axis(axis) > hi.axis(axis)) {
      String letter = "XYZ".substring(axis, axis + 1);
      String text =
          "Max " + letter + " must be at least min " + letter + " (" + lo.axis(axis) + ").";
      (low ? minimum : maximum).axis(axis).setInvalidMessage(text);
      return;
    }
    setInvalidMessage(null);
    commit.accept(lo, hi);
  }
}
