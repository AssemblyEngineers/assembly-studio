package org.assemblyengine.studio.ui.kit;

import java.awt.BasicStroke;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.theme.StudioTheme;

/// Paints an extension's line drawing into a box, keeping its proportions and following the theme.
public final class PicturePainter {
  private PicturePainter() {}

  /// Paints `picture` centered in `box`. A stroke with no color token takes `defaultToken`.
  public static void paint(
      Graphics2D graphics, Contributions.Picture picture, Rectangle box, String defaultToken) {
    if (box.width <= 0 || box.height <= 0) return;
    var g = (Graphics2D) graphics.create();
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
      double scale = Math.min(box.width / picture.width(), box.height / picture.height());
      double left = box.x + (box.width - picture.width() * scale) / 2;
      double bottom = box.y + (box.height + picture.height() * scale) / 2;
      g.setStroke(
          new BasicStroke(
              StudioTheme.px("stroke-selection"), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
      var path = new Path2D.Double();
      for (var stroke : picture.strokes()) {
        path.reset();
        boolean first = true;
        for (var point : stroke.points()) {
          double x = left + point.x() * scale;
          double y = bottom - point.y() * scale;
          if (first) path.moveTo(x, y);
          else path.lineTo(x, y);
          first = false;
        }
        var token = stroke.colorToken().isEmpty() ? defaultToken : stroke.colorToken();
        g.setColor(StudioTheme.color(token));
        if (stroke.filled()) {
          path.closePath();
          g.fill(path);
        } else {
          g.draw(path);
        }
      }
    } finally {
      g.dispose();
    }
  }
}
