package org.assemblyengine.studio.view3d;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.tools.StationGesture;
import org.jspecify.annotations.Nullable;

/// A range's line as a view shows it: which station the pointer is on, and the drawing of the line,
/// the span and its ends. The marks go over the terrain, as other tool marks do, so a cell that the
/// ground hides can still be seen and chosen.
///
/// Both work from the cell centers that the view projects, so what is drawn is what snaps. A line
/// can hold 65,536 cells. A search passes over them once. The marks of one view are an instance,
/// which builds the walk and the squares once for a line, span and view: building them passes over
/// every cell, and a view repaints far more often than they change.
final class StationMarks {
  /// Where a position in the world lands in a view, or null when the view does not reach it.
  @FunctionalInterface
  interface View {
    double @Nullable [] pixel(double x, double y, double z);
  }

  // Squared distances in pixels that differ by less than this are the same distance.
  private static final double SAME_DISTANCE = 1e-6;
  // Below this width a cell's square cannot be told from the line through it.
  private static final int SMALLEST_SQUARE = 8;
  // The fill of a marked area in the viewport, as annotation boxes use.
  private static final int SPAN_ALPHA = 48;

  // What a shape was built from. `view` is equal for as long as the view maps alike.
  private record Source(
      ToolClient.RangeLine line, long first, long last, Object view, Rectangle clip) {}

  private record Span(Shape squares, Shape walk) {}

  @Nullable private Source walkSource;
  @Nullable private Shape walk;
  @Nullable private Source spanSource;
  @Nullable private Span span;

  /// A value that says how a view without perspective maps, as the slices do: where it puts the
  /// origin and one block along each axis says all of it.
  static Object affine(View view) {
    return List.of(
        point(view.pixel(0, 0, 0)),
        point(view.pixel(1, 0, 0)),
        point(view.pixel(0, 1, 0)),
        point(view.pixel(0, 0, 1)));
  }

  private static Point2D point(double @Nullable [] pixel) {
    // A view without perspective reaches every position.
    var at = Objects.requireNonNull(pixel);
    return new Point2D.Double(at[0], at[1]);
  }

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

  private static double @Nullable [] center(View view, Point cell) {
    return view.pixel(cell.x() + 0.5, cell.y() + 0.5, cell.z() + 0.5);
  }

  /// @param viewKey equal for two calls only where `view` puts every position on the same pixel
  void paint(
      Graphics2D graphics, StationGesture stations, View view, Object viewKey, Rectangle clip) {
    var line = stations.line().orElse(null);
    if (line == null) {
      walkSource = null;
      spanSource = null;
      walk = null;
      span = null;
      return;
    }
    var g = (Graphics2D) graphics.create();
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      var whole = new Source(line, line.start(), line.end(), viewKey, new Rectangle(clip));
      if (!whole.equals(walkSource)) {
        walk = through(line, view, 0, line.cells().size() - 1, clip);
        walkSource = whole;
      }
      // Built with its source, here or on an earlier paint.
      stroked(g, Objects.requireNonNull(walk), "cad-snap", "stroke-hairline");
      var from = stations.from();
      var at = stations.at();
      if (from.isPresent()) {
        long first = from.getAsLong();
        long other = stations.to().orElse(at.orElse(first));
        var chosen =
            new Source(
                line, Math.min(first, other), Math.max(first, other), viewKey, new Rectangle(clip));
        paintSpan(g, chosen, view);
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

  /// Marks the walk from one station to the other with a thick line, and every cell of it that is
  /// wide enough on screen with a square through its center. Smaller squares would not be seen, and
  /// filling tens of thousands of them made each pointer move pause.
  private void paintSpan(Graphics2D g, Source source, View view) {
    if (!source.equals(spanSource)) {
      var line = source.line();
      int first = Math.toIntExact(source.first() - line.start());
      int last = Math.toIntExact(source.last() - line.start());
      span =
          new Span(
              squares(line, view, first, last, source.clip()),
              through(line, view, first, last, source.clip()));
      spanSource = source;
    }
    var marked = Objects.requireNonNull(span);
    var color = StudioTheme.color("cad-selection");
    g.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), SPAN_ALPHA));
    g.fill(marked.squares());
    g.setColor(color);
    g.setStroke(new BasicStroke(StudioTheme.px("stroke-hairline")));
    g.draw(marked.squares());
    stroked(g, span.walk(), "cad-selection", "stroke-selection");
  }

  /// The line through the cell centers, between two indexes on the line. A straight run is one
  /// segment, which every view draws as one, and a segment that stays outside `clip` is left out,
  /// so a long walk costs what of it is seen. Cells within a pixel of the last one drawn add
  /// nothing to see.
  static Path2D through(ToolClient.RangeLine line, View view, int first, int last, Rectangle clip) {
    var cells = line.cells();
    var area = new Rectangle(clip);
    area.grow(StudioTheme.px("cad-handle"), StudioTheme.px("cad-handle"));
    var path = new Path2D.Double();
    // Where the walk has got to, and whether the path is there too.
    double @Nullable [] pen = null;
    boolean down = false;
    double @Nullable [] here = center(view, cells.get(first));
    for (int i = first; i <= last; i++) {
      var next = i == last ? null : center(view, cells.get(i + 1));
      if (here == null) {
        pen = null;
      } else if (pen == null) {
        pen = here;
        down = false;
      } else if (next == null || !straight(cells, i) && apart(pen, here)) {
        if (area.intersectsLine(pen[0], pen[1], here[0], here[1])) {
          if (!down) path.moveTo(pen[0], pen[1]);
          path.lineTo(here[0], here[1]);
          down = true;
        } else {
          down = false;
        }
        pen = here;
      }
      here = next;
    }
    return path;
  }

  private static boolean straight(List<Point> cells, int index) {
    Point before = cells.get(index - 1), here = cells.get(index), after = cells.get(index + 1);
    return here.x() - before.x() == after.x() - here.x()
        && here.y() - before.y() == after.y() - here.y()
        && here.z() - before.z() == after.z() - here.z();
  }

  private static boolean apart(double[] a, double[] b) {
    return Math.abs(a[0] - b[0]) >= 1 || Math.abs(a[1] - b[1]) >= 1;
  }

  /// The squares of the cells between two indexes that reach into `clip`.
  static Path2D squares(ToolClient.RangeLine line, View view, int first, int last, Rectangle clip) {
    var squares = new Path2D.Double(Path2D.WIND_NON_ZERO);
    // A cell whose center is far outside cannot reach in, so its corners are not worked out.
    var near = new Rectangle(clip);
    near.grow(clip.width / 2, clip.height / 2);
    for (int i = first; i <= last; i++) {
      var cell = line.cells().get(i);
      var middle = center(view, cell);
      if (middle != null && near.contains(middle[0], middle[1])) square(squares, view, cell, clip);
    }
    return squares;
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

  private static void square(Path2D squares, View view, Point cell, Rectangle clip) {
    double y = cell.y() + 0.5;
    var corner = view.pixel(cell.x(), y, cell.z());
    var right = view.pixel(cell.x() + 1, y, cell.z());
    var left = view.pixel(cell.x(), y, cell.z() + 1);
    if (corner == null || right == null || left == null) return;
    double width = Math.hypot(right[0] - corner[0], right[1] - corner[1]);
    double depth = Math.hypot(left[0] - corner[0], left[1] - corner[1]);
    if (Math.max(width, depth) < SMALLEST_SQUARE) return;
    var far = view.pixel(cell.x() + 1, y, cell.z() + 1);
    if (far == null || !reaches(clip, corner, right, far, left)) return;
    squares.moveTo(corner[0], corner[1]);
    squares.lineTo(right[0], right[1]);
    squares.lineTo(far[0], far[1]);
    squares.lineTo(left[0], left[1]);
    squares.closePath();
  }

  // Whether the box around the corners overlaps the clip.
  private static boolean reaches(Rectangle clip, double[]... corners) {
    double left = Double.MAX_VALUE, top = Double.MAX_VALUE;
    double right = -Double.MAX_VALUE, bottom = -Double.MAX_VALUE;
    for (var corner : corners) {
      left = Math.min(left, corner[0]);
      right = Math.max(right, corner[0]);
      top = Math.min(top, corner[1]);
      bottom = Math.max(bottom, corner[1]);
    }
    return right > clip.x
        && left < clip.x + clip.width
        && bottom > clip.y
        && top < clip.y + clip.height;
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
