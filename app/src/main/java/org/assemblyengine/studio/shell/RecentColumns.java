package org.assemblyengine.studio.shell;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.nio.file.Path;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.border.AbstractBorder;
import javax.swing.border.Border;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// The shared grid of the recent site list: an icon, the name and path, a status, a date and the
/// actions. The header, every row and the missing group line up because they all use these columns.
final class RecentColumns {
  static final String ROW = "recentSiteRow";
  static final String GROUP = "missingSitesRow";
  static final int ROW_HEIGHT = 2 * ListRows.height();
  private static final int SPACE_8 = StudioTheme.px("space-8");
  private static final int SPACE_12 = StudioTheme.px("space-12");
  private static final int FOCUS_STROKE = StudioTheme.px("stroke-focus");
  private static final Path HOME =
      Path.of(System.getProperty("user.home")).toAbsolutePath().normalize();

  /// The widest status, date and action cells any row may need, so rows do not shift as they
  /// change.
  record Widths(int status, int date, int action) {}

  private RecentColumns() {}

  /// The path with the home folder written as `~`, which keeps most paths short and recognizable.
  static String shortPath(Path path) {
    if (path.equals(HOME)) return "~";
    return path.startsWith(HOME)
        ? "~" + java.io.File.separator + HOME.relativize(path)
        : path.toString();
  }

  static JPanel columns() {
    var row = new StudioPanel(new GridBagLayout());
    row.setOpaque(false);
    row.setBorder(border(false));
    return row;
  }

  static Border border(boolean focused) {
    return BorderFactory.createCompoundBorder(
        new FocusRingBorder(focused), Ui.pad(0, SPACE_12, 0, SPACE_12));
  }

  static JComponent space(int width) {
    return (JComponent) Box.createHorizontalStrut(width);
  }

  static JComponent iconSpace() {
    return space(StudioTheme.px("icon-md"));
  }

  static JPanel cell(int width) {
    var cell = new StudioPanel(new GridBagLayout());
    cell.setOpaque(false);
    int height = Buttons.Height.COMPACT.pixels();
    cell.setPreferredSize(new Dimension(width, height));
    cell.setMinimumSize(cell.getPreferredSize());
    return cell;
  }

  /// Puts `content` in a cell, growing the cell if the content needs more than its minimum width.
  static void fill(JPanel cell, JComponent content, int anchor, int minimumWidth) {
    int width = minimumWidth;
    if (content != null) {
      var constraints = new GridBagConstraints();
      constraints.anchor = anchor;
      constraints.weightx = 1;
      cell.add(content, constraints);
      width = Math.max(width, content.getPreferredSize().width);
    }
    cell.setPreferredSize(new Dimension(width, cell.getPreferredSize().height));
  }

  static void layout(
      JPanel row,
      JComponent icon,
      JComponent names,
      JComponent status,
      JComponent date,
      JComponent action) {
    var constraints = new GridBagConstraints();
    constraints.gridy = 0;
    constraints.anchor = GridBagConstraints.WEST;
    constraints.insets = new Insets(0, 0, 0, SPACE_12);
    row.add(icon, constraints);

    constraints.fill = GridBagConstraints.HORIZONTAL;
    constraints.weightx = 1;
    names.setPreferredSize(new Dimension(1, names.getPreferredSize().height));
    names.setMinimumSize(names.getPreferredSize());
    row.add(names, constraints);

    constraints.weightx = 0;
    constraints.fill = GridBagConstraints.NONE;
    constraints.insets = new Insets(0, 0, 0, SPACE_8);
    row.add(status, constraints);
    row.add(date, constraints);
    constraints.insets = new Insets(0, 0, 0, 0);
    constraints.anchor = GridBagConstraints.EAST;
    row.add(action, constraints);

    int height =
        ROW.equals(row.getName()) || GROUP.equals(row.getName()) ? ROW_HEIGHT : ListRows.height();
    row.setMinimumSize(new Dimension(0, height));
    row.setMaximumSize(new Dimension(Integer.MAX_VALUE, height));
    row.setPreferredSize(new Dimension(row.getPreferredSize().width, height));
    row.setAlignmentX(Component.LEFT_ALIGNMENT);
  }

  private static final class FocusRingBorder extends AbstractBorder {
    private final boolean visible;

    FocusRingBorder(boolean visible) {
      this.visible = visible;
    }

    @Override
    public void paintBorder(
        Component component, Graphics graphics, int x, int y, int width, int height) {
      if (!visible) return;
      graphics.setColor(StudioTheme.color("focus-ring"));
      for (int inset = 0; inset < FOCUS_STROKE; inset++) {
        graphics.drawRect(x + inset, y + inset, width - 1 - inset * 2, height - 1 - inset * 2);
      }
    }

    @Override
    public Insets getBorderInsets(Component component) {
      return new Insets(FOCUS_STROKE, FOCUS_STROKE, FOCUS_STROKE, FOCUS_STROKE);
    }
  }
}
