package org.assemblyengine.studio.ui.kit;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.util.function.BiConsumer;
import javax.swing.JLabel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;

/// Three independently editable whole-block coordinates in X, Y, Z order.
public final class CoordinateField extends StudioPanel {
  private final NumberField[] fields = new NumberField[3];
  private final StudioPanel row =
      new StudioPanel(new GridLayout(1, 0, StudioTheme.px("space-4"), 0));
  private final JLabel message = StudioTheme.fg(new JLabel(), "danger-text");
  private BiConsumer<Integer, Long> commit = (axis, value) -> {};

  public CoordinateField(String name, long x, long y, long z) {
    super(new BorderLayout(0, StudioTheme.px("space-4")));
    setOpaque(false);
    long[] values = {x, y, z};

    row.setOpaque(false);
    for (int i = 0; i < fields.length; i++) {
      int axis = i;
      String letter = "XYZ".substring(i, i + 1);
      var field = new NumberField(name + " " + letter, values[i], "");
      field.setAxis(letter);
      field.onCommit(value -> commit.accept(axis, value));
      fields[i] = field;
      field.addPropertyChangeListener("kit.invalidMessage", event -> updateMessage());
      row.add(field);
    }
    add(row, BorderLayout.CENTER);
    message.setFont(StudioTheme.font("ui-small"));
    message.setIcon(Icons.get("error", StudioTheme.px("icon-sm"), "danger-text"));
    message.setIconTextGap(StudioTheme.px("space-4"));
    message.setVisible(false);
    add(message, BorderLayout.SOUTH);
    getAccessibleContext().setAccessibleName(name);
  }

  @Override
  public Dimension getMaximumSize() {
    return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
  }

  public NumberField axis(int index) {
    return fields[index];
  }

  public void onCommit(BiConsumer<Integer, Long> listener) {
    commit = listener;
  }

  public void setAxisVisible(int axis, boolean visible) {
    fields[axis].setVisible(visible);
    row.removeAll();
    // A hidden axis keeps its cell, so the remaining fields stay where they were.
    for (var field : fields) row.add(field.isVisible() ? field : placeholder());
    row.revalidate();
    row.repaint();
  }

  private static StudioPanel placeholder() {
    var empty = new StudioPanel();
    empty.setOpaque(false);
    return empty;
  }

  public void setValues(long x, long y, long z) {
    fields[0].setValue(x);
    fields[1].setValue(y);
    fields[2].setValue(z);
  }

  public void setDisabledReason(@Nullable String reason) {
    for (var field : fields) field.setDisabledReason(reason);
  }

  public void setPending(boolean pending) {
    for (var field : fields) field.setPending(pending);
  }

  private void updateMessage() {
    String text = null;
    for (var field : fields) {
      if (field != null && field.invalidMessage() != null) {
        text = field.invalidMessage();
        break;
      }
    }
    message.setText(text == null ? "" : Html.literal(text));
    message.getAccessibleContext().setAccessibleName(text);
    message.setVisible(text != null && !text.isEmpty());
    revalidate();
  }
}
