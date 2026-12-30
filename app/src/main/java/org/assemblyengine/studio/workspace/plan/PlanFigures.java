package org.assemblyengine.studio.workspace.plan;

import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleRole;
import javax.swing.JComponent;
import org.assemblyengine.studio.artifacts.PlanCellFiles.Kind;
import org.assemblyengine.studio.schematic.ChangeColors;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.workspace.command.PlanEvidence;
import org.jspecify.annotations.Nullable;

/// The cell counts of a plan as a grid of figures: each number large in the numeric face with its
/// label quiet beneath it.
///
/// The figures are painted rather than built from labels, so a screen reader meets one label that
/// reads the counts as the summary's sentence instead of fragments without their order. The figures
/// share a row when the width gives each one room for its widest label and number, otherwise they
/// stand two to a row. A square before a label is the color the 3D view outlines those cells in.
/// The width comes from [#setWidthHint], since the row count sets the height its parent asks for
/// before it is laid out.
final class PlanFigures extends JComponent {
  /// @param color the token of the color the 3D view outlines these cells in, or null for none
  record Figure(String label, long value, @Nullable String color, boolean warns) {}

  private List<Figure> figures = List.of();
  private String sentence = "";
  private int widthHint;

  PlanFigures() {
    setName("selectedPlanFigures");
    setOpaque(false);
  }

  void show(PlanEvidence.CellCounts counts) {
    var shown = new ArrayList<Figure>();
    shown.add(new Figure("added", counts.added(), ChangeColors.token(Kind.ADDED), false));
    shown.add(new Figure("replaced", counts.replaced(), ChangeColors.token(Kind.REPLACED), false));
    shown.add(new Figure("removed", counts.removed(), ChangeColors.token(Kind.REMOVED), false));
    // A conflict asks for attention, so it is there only when there is one.
    if (counts.conflicts() > 0)
      shown.add(
          new Figure(
              counts.conflicts() == 1 ? "conflict" : "conflicts", counts.conflicts(), null, true));
    figures = List.copyOf(shown);
    sentence = counts.text();
    revalidate();
    repaint();
  }

  List<Figure> figures() {
    return figures;
  }

  /// The width the grid will be laid out at.
  void setWidthHint(int width) {
    if (widthHint == width) return;
    widthHint = width;
    revalidate();
  }

  static Font numberFont() {
    // The numeric face at the heading's size: the count is what the card is for.
    return StudioTheme.mono(StudioTheme.font("ui-heading").getSize2D());
  }

  static Font labelFont() {
    return StudioTheme.font("ui-small");
  }

  /// How many figures share a row at `width`: all of them when each fits, otherwise two.
  int columns(int width) {
    if (figures.isEmpty()) return 1;
    var number = getFontMetrics(numberFont());
    var label = getFontMetrics(labelFont());
    int widest = 0;
    for (var figure : figures) {
      widest = Math.max(widest, number.stringWidth(format(figure.value())));
      widest = Math.max(widest, swatchWidth(figure) + label.stringWidth(figure.label()));
    }
    int need = widest + StudioTheme.px("space-12");
    return width >= need * figures.size() ? figures.size() : 2;
  }

  private static int swatchWidth(Figure figure) {
    return figure.color() == null ? 0 : StudioTheme.px("space-8") + StudioTheme.px("space-4");
  }

  private int cellHeight() {
    return getFontMetrics(numberFont()).getHeight()
        + StudioTheme.px("space-2")
        + getFontMetrics(labelFont()).getHeight();
  }

  @Override
  public Dimension getPreferredSize() {
    if (figures.isEmpty()) return new Dimension(0, 0);
    int columns = columns(widthHint > 0 ? widthHint : getWidth());
    int rows = (figures.size() + columns - 1) / columns;
    int height = rows * cellHeight() + (rows - 1) * StudioTheme.px("space-8");
    return new Dimension(Math.max(widthHint, 0), height);
  }

  @Override
  public Dimension getMinimumSize() {
    return new Dimension(0, getPreferredSize().height);
  }

  @Override
  public Dimension getMaximumSize() {
    return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
  }

  @Override
  protected void paintComponent(Graphics source) {
    if (figures.isEmpty()) return;
    var g = (Graphics2D) source.create();
    try {
      g.setRenderingHint(
          RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
      int columns = columns(widthHint > 0 ? widthHint : getWidth());
      int cellWidth = getWidth() / columns;
      FontMetrics number = g.getFontMetrics(numberFont());
      FontMetrics label = g.getFontMetrics(labelFont());
      int rowStep = cellHeight() + StudioTheme.px("space-8");
      for (int index = 0; index < figures.size(); index++) {
        var figure = figures.get(index);
        int x = (index % columns) * cellWidth;
        int y = (index / columns) * rowStep;
        g.setFont(numberFont());
        g.setColor(StudioTheme.color(figure.warns() ? "warning-text" : "text-primary"));
        g.drawString(format(figure.value()), x, y + number.getAscent());
        g.setFont(labelFont());
        g.setColor(StudioTheme.color(figure.warns() ? "warning-text" : "text-secondary"));
        int labelTop = y + number.getHeight() + StudioTheme.px("space-2");
        g.drawString(figure.label(), x + swatchWidth(figure), labelTop + label.getAscent());
        if (figure.color() != null) {
          int side = StudioTheme.px("space-8");
          g.setColor(StudioTheme.color(figure.color()));
          g.fillRect(x, labelTop + (label.getHeight() - side) / 2, side, side);
        }
      }
    } finally {
      g.dispose();
    }
  }

  static String format(long value) {
    return String.format(Locale.ROOT, "%,d", value);
  }

  @Override
  public AccessibleContext getAccessibleContext() {
    if (accessibleContext == null) accessibleContext = new SpokenFigures();
    return accessibleContext;
  }

  /// Reads the figures as the summary's sentence of counts.
  private final class SpokenFigures extends AccessibleJComponent {
    @Override
    public AccessibleRole getAccessibleRole() {
      return AccessibleRole.LABEL;
    }

    @Override
    public String getAccessibleName() {
      String name = super.getAccessibleName();
      return name != null ? name : sentence;
    }
  }
}
