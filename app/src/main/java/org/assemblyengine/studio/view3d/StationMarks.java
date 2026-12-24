package org.assemblyengine.studio.view3d;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.util.OptionalLong;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.tools.StationGesture;

/// A range's line as a view shows it: which station the pointer is on, and the drawing of the line,
/// the span and its ends. The marks go over the terrain, as other tool marks do, so a cell that the
/// ground hides can still be seen and chosen.
///
/// Both work from the cell centers that the view projects, so what is drawn is what snaps. A line
/// can hold 65,536 cells, and each call passes over them once.
final class StationMarks {
  /// Where a position in the world lands in a view, or null when the view does not reach it.
  @FunctionalInterface
  interface View {
    double[] pixel(double x, double y, double z);
  }

  // Squared distances in pixels that differ by less than this are the same distance.
  private static final double SAME_DISTANCE = 1e-6;
  // Below this width a cell's square cannot be told from the line through it.
  private static final int SMALLEST_SQUARE = 8;
  // The fill of a marked area in the viewport, as annotation boxes use.
  private static final int SPAN_ALPHA = 48;

  private StationMarks() {}

  /// The station whose cell is nearest to a pixel, or empty when none is within `limit` pixels. Of
  /// stations in one cell, or at one distance, the lower one is taken.
  static OptionalLong nearest(
      ToolClient.RangeLine line, View view, double x, double y, double limit) {
    var cells = line.cells();
    double best = limit * limit;
    int found = -1;
    for (int i = 0; i < cells.size(); i++) {
      var pixel = center(view, cells.get(i));
      if (pixel == null) continue;
      double dx = pixel[0] - x, dy = pixel[1] - y;
      double distance = dx * dx + dy * dy;
      if (found < 0 ? distance <= best : distance < best - SAME_DISTANCE) {
        best = distance;
        found = i;
      }
    }
    return found < 0 ? OptionalLong.empty() : OptionalLong.of(line.start() + found);
  }

  private static double[] center(View view, Point cell) {
    return view.pixel(cell.x() + 0.5, cell.y() + 0.5, cell.z() + 0.5);
  }

  static void paint(Graphics2D graphics, StationGesture stations, View view, Rectangle clip) {
    var line = stations.line().orElse(null);
    if (line == null) return;
    var g = (Graphics2D) graphics.create();
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      stroked(g, through(line, view, line.start(), line.end()), "cad-snap", "stroke-hairline");
      var from = stations.from();
      var at = stations.at();
      if (from.isPresent()) {
        long first = from.getAsLong();
        long other = stations.to().orElse(at.orElse(first));
        paintSpan(g, line, view, Math.min(first, other), Math.max(first, other), clip);
        paintEnd(g, line, view, first, "From " + first, true, clip);
      }
      var to = stations.to();
      // The chosen end keeps its own label while the pointer is still on it.
      if (to.isPresent())
        paintEnd(g, line, view, to.getAsLong(), "To " + to.getAsLong(), true, clip);
      else if (at.isPresent() && !at.equals(from))
        paintEnd(g, line, view, at.getAsLong(), "Station " + at.getAsLong(), false, clip);
    } finally {
      g.dispose();
    }
  }

  /// The line through the cell centers from one station to another. Cells that land within a pixel
  /// of the last one drawn add nothing to see.
  private static Path2D through(ToolClient.RangeLine line, View view, long first, long last) {
    var path = new Path2D.Double();
    double[] drawn = null;
    for (long station = first; station <= last; station++) {
      var pixel = center(view, line.cell(station));
      if (pixel == null) {
        drawn = null;
      } else if (drawn == null) {
        path.moveTo(pixel[0], pixel[1]);
        drawn = pixel;
      } else if (station == last
          || Math.abs(pixel[0] - drawn[0]) >= 1
          || Math.abs(pixel[1] - drawn[1]) >= 1) {
        path.lineTo(pixel[0], pixel[1]);
        drawn = pixel;
      }
      // A station at the end of the number range has no next one.
      if (station == Long.MAX_VALUE) break;
    }
    return path;
  }

  /// Marks the walk from one station to the other with a thick line, and every cell of it that is
  /// wide enough on screen with a square through its center. Smaller squares would not be seen, and
  /// filling tens of thousands of them made each pointer move pause.
  private static void paintSpan(
      Graphics2D g, ToolClient.RangeLine line, View view, long first, long last, Rectangle clip) {
    var squares = new Path2D.Double(Path2D.WIND_NON_ZERO);
    // A long line runs mostly outside the view. The margin keeps the squares that cross its edge.
    var near = new Rectangle(clip);
    near.grow(clip.width / 2, clip.height / 2);
    for (long station = first; station <= last; station++) {
      var cell = line.cell(station);
      var middle = center(view, cell);
      if (middle != null && near.contains(middle[0], middle[1])) square(squares, view, cell);
      if (station == Long.MAX_VALUE) break;
    }
    var color = StudioTheme.color("cad-selection");
    g.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), SPAN_ALPHA));
    g.fill(squares);
    g.setColor(color);
    g.setStroke(new BasicStroke(StudioTheme.px("stroke-hairline")));
    g.draw(squares);
    stroked(g, through(line, view, first, last), "cad-selection", "stroke-selection");
  }

  // The halo keeps the two tool colors legible over any texture, as under the annotation lines.
  private static void stroked(Graphics2D g, Shape shape, String ink, String width) {
    int wide = StudioTheme.px(width);
    g.setColor(StudioTheme.color("overlay-halo"));
    g.setStroke(
        new BasicStroke(
            wide + StudioTheme.px("stroke-focus"), BasicStroke.CAP_BUTT, BasicStroke.JOIN_BEVEL));
    g.draw(shape);
    g.setColor(StudioTheme.color(ink));
    g.setStroke(new BasicStroke(wide, BasicStroke.CAP_BUTT, BasicStroke.JOIN_BEVEL));
    g.draw(shape);
  }

  private static void square(Path2D squares, View view, Point cell) {
    double y = cell.y() + 0.5;
    var corner = view.pixel(cell.x(), y, cell.z());
    var right = view.pixel(cell.x() + 1, y, cell.z());
    var left = view.pixel(cell.x(), y, cell.z() + 1);
    if (corner == null || right == null || left == null) return;
    double width = Math.hypot(right[0] - corner[0], right[1] - corner[1]);
    double depth = Math.hypot(left[0] - corner[0], left[1] - corner[1]);
    if (Math.max(width, depth) < SMALLEST_SQUARE) return;
    var far = view.pixel(cell.x() + 1, y, cell.z() + 1);
    if (far == null) return;
    squares.moveTo(corner[0], corner[1]);
    squares.lineTo(right[0], right[1]);
    squares.lineTo(far[0], far[1]);
    squares.lineTo(left[0], left[1]);
    squares.closePath();
  }

  private static void paintEnd(
      Graphics2D g,
      ToolClient.RangeLine line,
      View view,
      long station,
      String label,
      boolean chosen,
      Rectangle clip) {
    var pixel = center(view, line.cell(station));
    if (pixel == null) return;
    double radius = StudioTheme.px("cad-handle") / 2.0;
    var mark = new Ellipse2D.Double(pixel[0] - radius, pixel[1] - radius, radius * 2, radius * 2);
    g.setColor(StudioTheme.color(chosen ? "cad-selection" : "cad-snap"));
    g.fill(mark);
    g.setColor(StudioTheme.color("surface-canvas"));
    g.setStroke(new BasicStroke(StudioTheme.px("stroke-hairline")));
    g.draw(mark);
    new GripPaint(false, GripPaint.Pointer.AWAY, false, false)
        .paintReadout(g, label, pixel[0], pixel[1], clip);
  }
}
