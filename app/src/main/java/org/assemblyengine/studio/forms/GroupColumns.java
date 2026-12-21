package org.assemblyengine.studio.forms;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.util.List;
import javax.swing.JComponent;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.kit.FormRow;

/// Keep each intent group together. Reading down and then across preserves declaration order.
final class GroupColumns extends StudioPanel {
  private final int gap = StudioTheme.px("space-16");
  private final int measure = StudioTheme.px("dialog-width-compact");
  private final int rowGap = StudioTheme.px("space-4");
  private int measuredWidth = -1;

  GroupColumns(List<JComponent> groups) {
    super(null);
    setOpaque(false);
    groups.forEach(this::add);
  }

  private int availableWidth() {
    if (getWidth() > 0) return getWidth();
    for (var parent = getParent(); parent != null; parent = parent.getParent())
      if (parent.getWidth() > 0) return parent.getWidth();
    return 0;
  }

  private int columnCount(int width) {
    return Math.clamp(
        (width + gap) / (measure + gap), 1, Math.max(1, Math.min(getComponentCount(), 3)));
  }

  int columnWidth() {
    return measuredWidth < 0 ? measure : measuredWidth;
  }

  private static void invalidateMeasurements(java.awt.Container group) {
    if (group.getLayout() instanceof javax.swing.BoxLayout layout) layout.invalidateLayout(group);
    for (var component : group.getComponents())
      if (component instanceof java.awt.Container child) invalidateMeasurements(child);
  }

  private int arrange(int width, boolean place) {
    int count = getComponentCount();
    if (count == 0) return 0;
    int available = width > 0 ? width : measure;
    int columns = columnCount(available);
    int columnWidth = Math.max(0, (available - (columns - 1) * gap) / columns);
    boolean resized = columnWidth != measuredWidth;
    measuredWidth = columnWidth;
    for (var group : getComponents())
      if (group instanceof Container container) {
        setFieldWidthHints(container, columnWidth);
        if (resized) invalidateMeasurements(container);
      }
    int index = 0, tallest = 0, remainingHeight = 0;
    for (Component group : getComponents())
      remainingHeight += group.getPreferredSize().height + rowGap;
    for (int column = 0; column < columns; column++) {
      int height = 0, remainingColumns = columns - column;
      int target = Math.ceilDiv(remainingHeight, remainingColumns);
      do {
        Component group = getComponent(index++);
        int h = group.getPreferredSize().height;
        if (place) group.setBounds(column * (columnWidth + gap), height, columnWidth, h);
        height += h + rowGap;
      } while (index < count - (remainingColumns - 1)
          && (remainingColumns == 1 || height < target));
      remainingHeight -= height;
      tallest = Math.max(tallest, height - rowGap);
    }
    return tallest;
  }

  /// Each container between the column and a row takes its padding out of the row's width, so a row
  /// inside an Inspector group wraps its note at the width it is given.
  private static void setFieldWidthHints(Component component, int width) {
    if (component instanceof FormRow row) row.setFieldWidthHint(width);
    if (component instanceof Container container) {
      var padding = container.getInsets();
      int inner = Math.max(1, width - padding.left - padding.right);
      for (var child : container.getComponents()) setFieldWidthHints(child, inner);
    }
  }

  @Override
  public Dimension getPreferredSize() {
    int width = availableWidth();
    return new Dimension(measure, arrange(width, false));
  }

  @Override
  public Dimension getMaximumSize() {
    return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
  }

  @Override
  public Dimension getMinimumSize() {
    return new Dimension(0, getPreferredSize().height);
  }

  @Override
  public void doLayout() {
    arrange(getWidth(), true);
  }
}
