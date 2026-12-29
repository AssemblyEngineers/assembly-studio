package org.assemblyengine.studio.ui.kit;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.math.BigInteger;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import javax.swing.JLabel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;

/// Edits ordered corners. The accepted pair supplies both proposals and inclusive dimensions.
public final class BoxField extends StudioPanel implements Refusable {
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

  private record Corners(Point minimum, Point maximum) {
    Corners {
      Objects.requireNonNull(minimum, "minimum");
      Objects.requireNonNull(maximum, "maximum");
      for (int axis = 0; axis < 3; axis++) {
        if (minimum.axis(axis) > maximum.axis(axis))
          throw new IllegalArgumentException("Minimum exceeds maximum on " + "XYZ".charAt(axis));
      }
    }

    String sizeText() {
      var parts = new String[3];
      for (int axis = 0; axis < parts.length; axis++) {
        // Even a single dimension can span all 2^64 signed-long positions.
        parts[axis] =
            BigInteger.valueOf(maximum.axis(axis))
                .subtract(BigInteger.valueOf(minimum.axis(axis)))
                .add(BigInteger.ONE)
                .toString();
      }
      return String.join(" × ", parts);
    }
  }

  private Corners accepted;
  private final CoordinateField minimum;
  private final CoordinateField maximum;
  private final JLabel message = StudioTheme.fg(new JLabel(), "danger-text");
  private @Nullable String invalidMessage;
  private BiConsumer<Point, Point> commit = (lo, hi) -> {};

  public BoxField(String name, Point min, Point max) {
    super(new BorderLayout(0, StudioTheme.px("space-4")));
    accepted = new Corners(min, max);
    setOpaque(false);
    minimum = new CoordinateField(name + " Min", min.x(), min.y(), min.z());
    maximum = new CoordinateField(name + " Max", max.x(), max.y(), max.z());
    var rows = new StudioPanel(new GridLayout(2, 1, 0, StudioTheme.px("space-4")));
    rows.setOpaque(false);
    var minimumRow = new FormRow("Min", minimum);
    var maximumRow = new FormRow("Max", maximum);
    // Min and Max differ in width, so the corners share one label column to start together.
    FormRow.alignLabels(List.of(minimumRow, maximumRow));
    rows.add(minimumRow);
    rows.add(maximumRow);
    add(rows, BorderLayout.CENTER);
    message.setFont(StudioTheme.font("ui-small"));
    message.setIcon(Icons.get("error", StudioTheme.px("icon-sm"), "danger-text"));
    message.setIconTextGap(StudioTheme.px("space-4"));
    message.setVisible(false);
    add(message, BorderLayout.SOUTH);
    minimum.onCommit((axis, value) -> submit(true, axis, value));
    maximum.onCommit((axis, value) -> submit(false, axis, value));
    getAccessibleContext().setAccessibleName(name);
  }

  @Override
  public Dimension getMaximumSize() {
    return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
  }

  public CoordinateField minimum() {
    return minimum;
  }

  public CoordinateField maximum() {
    return maximum;
  }

  /// The accepted minimum corner, including when its editor holds a draft.
  public Point minimumValue() {
    return accepted.minimum();
  }

  /// The accepted maximum corner, including when its editor holds a draft.
  public Point maximumValue() {
    return accepted.maximum();
  }

  public void onCommit(BiConsumer<Point, Point> listener) {
    commit = listener;
  }

  public void setDisabledReason(@Nullable String reason) {
    minimum.setDisabledReason(reason);
    maximum.setDisabledReason(reason);
  }

  public void setPending(boolean pending) {
    minimum.setPending(pending);
    maximum.setPending(pending);
  }

  public String sizeText() {
    return accepted.sizeText();
  }

  public void setValues(Point min, Point max) {
    accepted = new Corners(min, max);
    minimum.setValues(min.x(), min.y(), min.z());
    maximum.setValues(max.x(), max.y(), max.z());
    setInvalidMessage(null);
  }

  /// The message about the box as a whole. Each corner's fields show their own.
  @Override
  public @Nullable String invalidMessage() {
    return invalidMessage;
  }

  public void setInvalidMessage(@Nullable String text) {
    var previous = invalidMessage;
    invalidMessage = text;
    message.setText(text == null ? "" : Html.literal(text));
    message.getAccessibleContext().setAccessibleName(text);
    message.setVisible(text != null && !text.isEmpty());
    revalidate();
    firePropertyChange("kit.invalidMessage", previous, text);
  }

  private void submit(boolean editingMinimum, int axis, long value) {
    for (int index = 0; index < 3; index++) {
      if (minimum.axis(index).invalidMessage() != null
          || maximum.axis(index).invalidMessage() != null) return;
    }
    // Other drafts cannot change the proposal or the limit it is checked against.
    var base = accepted;
    Point lo = editingMinimum ? base.minimum().with(axis, value) : base.minimum();
    Point hi = editingMinimum ? base.maximum() : base.maximum().with(axis, value);
    if (lo.axis(axis) > hi.axis(axis)) {
      char letter = "XYZ".charAt(axis);
      String text =
          editingMinimum
              ? "Min " + letter + " must be " + hi.axis(axis) + " or less."
              : "Max " + letter + " must be " + lo.axis(axis) + " or more.";
      (editingMinimum ? minimum : maximum).axis(axis).setInvalidMessage(text);
      return;
    }
    setInvalidMessage(null);
    commit.accept(lo, hi);
  }
}
