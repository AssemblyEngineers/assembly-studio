package org.assemblyengine.studio.workspace.plan;

import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.util.List;
import java.util.Locale;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleRole;
import javax.swing.JComponent;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.workspace.command.PlanEvidence;

/// The cell counts of a plan as a grid of figures: each number large in the numeric face with its
/// label quiet beneath it.
///
/// The figures are painted rather than built from labels, so a screen reader meets one label that
/// reads the counts as the summary's sentence instead of eight fragments without their order. Four
/// figures share a row when the width gives each one room for its widest label and number,
/// otherwise they take two rows of two. The width comes from [#setWidthHint], since the row count
/// sets the height its parent asks for before it is laid out.
final class PlanFigures extends JComponent {
  record Figure(String label, long value, boolean warns) {}

  private List<Figure> figures = List.of();
  private String sentence = "";
  private int widthHint;

  PlanFigures() {
    setName("selectedPlanFigures");
    setOpaque(false);
  }

  void show(PlanEvidence.CellCounts counts) {
    figures =
        List.of(
            new Figure("writes", counts.writes(), false),
            new Figure("clears", counts.clears(), false),
            new Figure("confirmations", counts.confirms(), false),
            // Only a conflict asks for attention, so only a nonzero count takes the warning color.
            new Figure("conflicts", counts.conflicts(), counts.conflicts() > 0));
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

  /// How many figures share a row at `width`: four when each fits, otherwise two.
  int columns(int width) {
    if (figures.isEmpty()) return 1;
    var number = getFontMetrics(numberFont());
    var label = getFontMetrics(labelFont());
    int widest = 0;
    for (var figure : figures) {
      widest = Math.max(widest, number.stringWidth(format(figure.value())));
      widest = Math.max(widest, label.stringWidth(figure.label()));
    }
    int need = widest + StudioTheme.px("space-12");
    return width >= need * figures.size() ? figures.size() : 2;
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
        g.drawString(figure.label(), x, labelTop + label.getAscent());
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
