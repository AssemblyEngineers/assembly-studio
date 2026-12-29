package org.assemblyengine.studio.forms;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.Insets;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JTextField;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;

/// Keep compact settings together without making their controls as wide as the column.
final class FormLine extends StudioPanel {
  private final int gap = StudioTheme.px("space-4");
  private final FormLine.@Nullable Grid grid;
  private final int columnGap = StudioTheme.px("space-12");

  private final int minimumChoice =
      2 * StudioTheme.px("control-height-compact") + StudioTheme.px("space-16");
  private final int minimumText =
      StudioTheme.px("control-height-compact") + StudioTheme.px("space-24");

  FormLine(Component... controls) {
    this(null, controls);
  }

  FormLine(@Nullable Grid grid, Component... controls) {
    super(null);
    setOpaque(false);
    this.grid = grid;
    for (var control : controls) add(control);
    if (grid != null) grid.include(this, (JLabel) controls[0]);
  }

  @Override
  public Dimension getPreferredSize() {
    int inset = 0;
    for (var parent = getParent(); parent != null; parent = parent.getParent()) {
      var padding = parent.getInsets();
      inset += padding.left + padding.right;
      if (parent instanceof GroupColumns columns)
        return arrange(Math.max(1, columns.columnWidth() - inset), false);
      if (parent instanceof MemberForm && parent.getWidth() > 0)
        return arrange(Math.max(1, parent.getWidth() - inset), false);
    }
    return arrange(Integer.MAX_VALUE, false);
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

  private Dimension arrange(int width, boolean place) {
    var insets = getInsets();
    int available = Math.max(0, width - insets.left - insets.right);
    return layOutControls(fit(available), insets, place);
  }

  private LineFit fit(int available) {
    int labelWidth = grid == null ? 0 : grid.labelWidth(available, columnGap);
    boolean stacked = grid != null && labelWidth == 0;
    int fieldColumn = grid != null && !stacked ? labelWidth + columnGap : 0;
    var controls = measureControls(fieldColumn);
    int actionsWidth = trailingActionsWidth(getComponentCount());
    boolean wrapActions =
        controls.width() > available
            && minimumControlsWidth() + fieldColumn > available
            && actionsWidth > 0
            && actionsWidth <= available;
    int width = wrapActions ? controls.width() - actionsWidth - gap : controls.width();
    int trim =
        controls.editors() == 0
            ? 0
            : Math.ceilDiv(Math.max(0, width - available), controls.editors());
    int actionsStart = wrapActions ? getComponentCount() - 2 : -1;
    // Keep wrapped actions together. They can share the field's indent only if both fit there.
    int actionsIndent = fieldColumn + actionsWidth <= available ? fieldColumn : 0;
    return new LineFit(available, labelWidth, stacked, actionsStart, actionsIndent, trim);
  }

  private record ControlWidths(int width, int editors) {}

  private ControlWidths measureControls(int fieldColumn) {
    int total = fieldColumn == 0 ? 0 : fieldColumn - gap;
    int editors = 0;
    for (int i = grid == null ? 0 : 1; i < getComponentCount(); i++) {
      var component = getComponent(i);
      if (!component.isVisible()) continue;
      if (total > 0) total += gap;
      total += component.getPreferredSize().width;
      if (flexible(component)) editors++;
    }
    return new ControlWidths(total, editors);
  }

  private record LineFit(
      int available,
      int labelWidth,
      boolean stacked,
      int actionsStart,
      int actionsIndent,
      int trim) {
    boolean labelColumn(int index) {
      return index == 0 && labelWidth > 0;
    }

    boolean wrapBefore(int index, int x, int width) {
      return x > 0 && ((stacked && index == 1) || index == actionsStart || x + width > available);
    }

    int indent(int index) {
      return index == actionsStart ? actionsIndent : 0;
    }
  }

  private int controlWidth(Component component, int index, int preferred, LineFit fit) {
    int width = fit.labelColumn(index) ? fit.labelWidth() : preferred;
    if (fit.trim() > 0 && flexible(component)) {
      int minimum = component instanceof JComboBox<?> ? minimumChoice : minimumText;
      width = Math.min(width, Math.max(minimum, width - fit.trim()));
    }
    return Math.min(width, fit.available());
  }

  private Dimension layOutControls(LineFit fit, Insets insets, boolean place) {
    int count = getComponentCount();
    int x = 0, y = insets.top, height = 0, used = 0, rowStart = 0;
    for (int i = 0; i < count; i++) {
      var component = getComponent(i);
      if (!component.isVisible()) continue;
      var preferred = component.getPreferredSize();
      int w = controlWidth(component, i, preferred.width, fit);
      if (fit.wrapBefore(i, x, w)) {
        if (place) centerRow(rowStart, i, y, height);
        y += height;
        x = fit.indent(i);
        height = 0;
        rowStart = i;
      }
      if (place) component.setBounds(insets.left + x, y, w, preferred.height);
      used = Math.max(used, x + w);
      x += w + (fit.labelColumn(i) ? columnGap : gap);
      height = Math.max(height, preferred.height);
    }
    if (place) centerRow(rowStart, count, y, height);
    return new Dimension(insets.left + used + insets.right, y + height + insets.bottom);
  }

  private int minimumControlsWidth() {
    int width = 0;
    for (int i = grid == null ? 0 : 1; i < getComponentCount(); i++) {
      var control = getComponent(i);
      if (!control.isVisible()) continue;
      if (width > 0) width += gap;
      int preferred = control.getPreferredSize().width;
      width += control instanceof JTextField ? Math.min(preferred, minimumText) : preferred;
    }
    return width;
  }

  private int trailingActionsWidth(int count) {
    if (count < 4
        || !(getComponent(count - 2) instanceof JButton first)
        || !(getComponent(count - 1) instanceof JButton second)
        || !first.isVisible()
        || !second.isVisible()) return 0;
    return first.getPreferredSize().width + gap + second.getPreferredSize().width;
  }

  private static boolean flexible(Component component) {
    return component instanceof JComboBox<?> || component instanceof JTextField;
  }

  private void centerRow(int first, int end, int y, int height) {
    for (int i = first; i < end; i++) {
      var component = getComponent(i);
      if (component.isVisible())
        component.setLocation(component.getX(), y + (height - component.getHeight()) / 2);
    }
  }

  /// All settings in a section make the same column-versus-stack decision, by width. A trailing
  /// pair of actions, such as Use site value and Overrides site, wraps onto its own line under the
  /// field, so where that line fits beside the labels the section keeps its columns.
  static final class Grid {
    private final int labelCap = StudioTheme.px("inspector-label-max-width");
    private int longestLabel;
    private int widestControls;

    private void include(FormLine row, JLabel label) {
      int width = label.getPreferredSize().width;
      longestLabel = Math.max(longestLabel, Math.min(width, labelCap));
      // A trailing pair wraps onto its own line under the field, so beside its label it needs
      // only its own width there, not the field line's width plus its own.
      int actions = row.trailingActionsWidth(row.getComponentCount());
      int controls = row.minimumControlsWidth();
      widestControls =
          Math.max(
              widestControls,
              actions == 0 ? controls : Math.max(controls - actions - row.gap, actions));
      if (width > labelCap) label.setToolTipText(label.getText());
    }

    /// Room for controls a row does not show yet but gains when it is set.
    void reserve(int controls) {
      widestControls = Math.max(widestControls, controls);
    }

    private int labelWidth(int width, int columnGap) {
      return longestLabel + columnGap + widestControls <= width ? longestLabel : 0;
    }
  }
}
