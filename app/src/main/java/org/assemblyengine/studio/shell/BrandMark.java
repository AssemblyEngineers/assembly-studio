package org.assemblyengine.studio.shell;

import java.awt.BasicStroke;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import javax.swing.JComponent;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.theme.Tokens;

/// The brand mark: a cube with a selection stroke on its left face.
///
/// It sits on the brand panel, which keeps its dark colors in every theme, so the mark draws in the
/// dark theme's accent and selection colors rather than the current theme's.
final class BrandMark extends JComponent {
  private static final int SIZE = 40;
  private static final float STROKE_WIDTH = 2f;

  BrandMark() {
    setPreferredSize(new Dimension(SIZE, SIZE));
    setMaximumSize(new Dimension(SIZE, SIZE));
  }

  @Override
  protected void paintComponent(Graphics g) {
    var g2 = (Graphics2D) g.create();
    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g2.setStroke(new BasicStroke(STROKE_WIDTH, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));

    var tokens = Tokens.get();
    g2.setColor(tokens.color("accent-text", Theme.DARK));
    g2.draw(cube());
    g2.setColor(tokens.color("cad-selection", Theme.DARK));
    g2.draw(selection());
    g2.dispose();
  }

  /// The hexagonal outline of the cube, with the three edges that meet at its near corner.
  private static Path2D cube() {
    var cube = new Path2D.Float();
    cube.moveTo(20, 4);
    cube.lineTo(34, 12);
    cube.lineTo(34, 28);
    cube.lineTo(20, 36);
    cube.lineTo(6, 28);
    cube.lineTo(6, 12);
    cube.closePath();
    cube.moveTo(6, 12);
    cube.lineTo(20, 20);
    cube.lineTo(34, 12);
    cube.moveTo(20, 20);
    cube.lineTo(20, 36);
    return cube;
  }

  /// The selection stroke inside the cube's left face.
  private static Path2D selection() {
    var selection = new Path2D.Float();
    selection.moveTo(13, 16);
    selection.lineTo(13, 24);
    selection.lineTo(20, 28);
    return selection;
  }
}
