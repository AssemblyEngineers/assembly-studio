package org.assemblyengine.studio.forms;

import java.awt.Component;
import java.awt.Dimension;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JTextField;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.StudioPanel;

/// Keep compact settings together without making their controls as wide as the column.
final class FormLine extends StudioPanel {
  private final int gap = StudioTheme.px("space-4");
  private final FormLine.Grid grid;
  private final int columnGap = StudioTheme.px("space-12");

  private final int minimumChoice =
      2 * StudioTheme.px("control-height-compact") + StudioTheme.px("space-16");
  private final int minimumText =
      StudioTheme.px("control-height-compact") + StudioTheme.px("space-24");

  FormLine(Component... controls) {
    this(null, controls);
  }

  FormLine(Grid grid, Component... controls) {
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
    int labelWidth = grid == null ? 0 : grid.labelWidth(available, columnGap);
    boolean stacked = grid != null && labelWidth == 0;
    int total = 0;
    int editors = 0;
    int count = getComponentCount();
    for (int i = 0; i < count; i++) {
      var component = getComponent(i);
      if (grid != null && i == 0) {
        if (!stacked) total = labelWidth + columnGap - gap;
        continue;
      }
      if (!component.isVisible()) continue;
      if (total > 0) total += gap;
      total += component.getPreferredSize().width;
      if (flexible(component)) editors++;
    }
    int actionsWidth = trailingActionsWidth(count);
    boolean wrapActions =
        total > available
            && minimumControlsWidth() + (stacked || grid == null ? 0 : labelWidth + columnGap)
                > available
            && actionsWidth > 0
            && actionsWidth <= available;
    if (wrapActions) total -= actionsWidth + gap;
    int trim = editors == 0 ? 0 : Math.ceilDiv(Math.max(0, total - available), editors);
    int x = 0, y = insets.top, height = 0, used = 0, rowStart = 0;
    for (int i = 0; i < count; i++) {
      var component = getComponent(i);
      if (!component.isVisible()) continue;
      var preferred = component.getPreferredSize();
      int w = preferred.width;
      if (i == 0 && grid != null && !stacked) w = labelWidth;
      if (trim > 0 && flexible(component)) {
        int minimum = component instanceof JComboBox<?> ? minimumChoice : minimumText;
        w = Math.min(w, Math.max(minimum, w - trim));
      }
      w = Math.min(w, available);
      if (x > 0 && ((stacked && i == 1) || (wrapActions && i == count - 2) || x + w > available)) {
        if (place) centerRow(rowStart, i, y, height);
        y += height;
        // Actions that wrap under a label beside its field line up with the field when both fit
        // there, and otherwise keep together from the line's start.
        int fieldColumn = labelWidth + columnGap;
        x =
            wrapActions
                    && i == count - 2
                    && grid != null
                    && !stacked
                    && fieldColumn + actionsWidth <= available
                ? fieldColumn
                : 0;
        height = 0;
        rowStart = i;
      }
      if (place) component.setBounds(insets.left + x, y, w, preferred.height);
      used = Math.max(used, x + w);
      x += w + (i == 0 && grid != null && !stacked ? columnGap : gap);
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
