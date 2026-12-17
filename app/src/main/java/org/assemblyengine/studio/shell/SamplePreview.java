package org.assemblyengine.studio.shell;

import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JComponent;
import org.assemblyengine.studio.theme.StudioTheme;

/// A top-down sketch of the sample's cells.
///
/// The box keeps one size whether or not the plan has arrived, so loading it never moves the sample
/// action beside it. Until then, and if it never arrives, the box is a plain well. Higher cells
/// paint over lower ones, and each block gets one of the design system's six role colors in the
/// order it first appears from the ground up.
final class SamplePreview extends JComponent {
  private static final int ROLES = 6;
  private static final int WIDTH = 10 * StudioTheme.px("space-12");
  private static final int HEIGHT = 6 * StudioTheme.px("space-12");
  private SamplePlan plan = new SamplePlan(List.of());
  private boolean small;

  SamplePreview(String description) {
    setOpaque(false);
    getAccessibleContext().setAccessibleName("Sample preview");
    getAccessibleContext().setAccessibleDescription(description);
  }

  @Override
  public javax.accessibility.AccessibleContext getAccessibleContext() {
    if (accessibleContext == null) {
      accessibleContext =
          new AccessibleJComponent() {
            @Override
            public javax.accessibility.AccessibleRole getAccessibleRole() {
              return javax.accessibility.AccessibleRole.ICON;
            }
          };
    }
    return accessibleContext;
  }

  void show(SamplePlan next) {
    plan = next;
    repaint();
  }

  /// A smaller box, for the room beside a list of recent sites.
  void small(boolean small) {
    this.small = small;
    revalidate();
  }

  boolean drawn() {
    return !plan.cells().isEmpty();
  }

  @Override
  public Dimension getPreferredSize() {
    return small ? new Dimension(WIDTH * 2 / 3, HEIGHT * 2 / 3) : new Dimension(WIDTH, HEIGHT);
  }

  @Override
  public Dimension getMinimumSize() {
    return getPreferredSize();
  }

  @Override
  public Dimension getMaximumSize() {
    return getPreferredSize();
  }

  @Override
  protected void paintComponent(Graphics graphics) {
    var g = (Graphics2D) graphics.create();
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      int arc = StudioTheme.px("radius-sm");
      g.setColor(StudioTheme.color("surface-canvas"));
      g.fillRoundRect(0, 0, getWidth(), getHeight(), arc, arc);
      g.setColor(StudioTheme.color("border-subtle"));
      g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, arc, arc);
      if (drawn()) paintPlan(g);
    } finally {
      g.dispose();
    }
  }

  private void paintPlan(Graphics2D g) {
    int minX = Integer.MAX_VALUE;
    int minZ = Integer.MAX_VALUE;
    int maxX = Integer.MIN_VALUE;
    int maxZ = Integer.MIN_VALUE;
    for (var cell : plan.cells()) {
      minX = Math.min(minX, cell.minX());
      minZ = Math.min(minZ, cell.minZ());
      maxX = Math.max(maxX, cell.maxX());
      maxZ = Math.max(maxZ, cell.maxZ());
    }
    int margin = StudioTheme.px("space-8");
    double scale =
        Math.min(
            (getWidth() - 2.0 * margin) / (maxX - minX + 1),
            (getHeight() - 2.0 * margin) / (maxZ - minZ + 1));
    double left = (getWidth() - scale * (maxX - minX + 1)) / 2;
    double top = (getHeight() - scale * (maxZ - minZ + 1)) / 2;
    var blocks = new ArrayList<String>();
    for (var cell : plan.cells()) {
      if (!blocks.contains(cell.block())) blocks.add(cell.block());
      g.setColor(StudioTheme.color("cad-role-" + (1 + blocks.indexOf(cell.block()) % ROLES)));
      g.fill(
          new java.awt.geom.Rectangle2D.Double(
              left + (cell.minX() - minX) * scale,
              top + (cell.minZ() - minZ) * scale,
              (cell.maxX() - cell.minX() + 1) * scale,
              (cell.maxZ() - cell.minZ() + 1) * scale));
    }
  }
}
