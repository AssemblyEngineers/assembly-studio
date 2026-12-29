package org.assemblyengine.studio.view3d;

import java.awt.BasicStroke;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.ProfileSource.MarkerState;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// The vertical marks of the profile chart. Each state has its own head, and a skipped mark has a
/// dashed stem, so the states are told apart without color.
final class ProfileMarkers {
  private static final int HEAD = StudioTheme.px("space-12") - StudioTheme.px("space-2");
  private static final int GAP = StudioTheme.px("space-2");
  private static final int REACH = StudioTheme.px("space-6");

  // Which labels are placed first when they compete for room.
  private static final List<MarkerState> LABEL_ORDER =
      List.of(MarkerState.WARNING, MarkerState.MOVED, MarkerState.SKIPPED, MarkerState.NORMAL);

  private ProfileMarkers() {}

  /// One painted marker, and the pixels that point at it.
  ///
  /// @param x the column of its stem
  /// @param y the row of its head
  /// @param label where its label was drawn, or null when it was left out
  record Hit(
      ProfileData source,
      ProfileSource.Marker marker,
      int x,
      int y,
      Rectangle reach,
      @Nullable Rectangle label) {
    boolean contains(int px, int py) {
      return reach.contains(px, py) || label != null && label.contains(px, py);
    }

    boolean onHead(int px, int py) {
      return head(x, y).contains(px, py);
    }
  }

  private static Rectangle head(int x, int y) {
    int side = HEAD + 2 * GAP;
    return new Rectangle(x - side / 2, y - side / 2, side, side);
  }

  /// The pixels to keep free above the highest value for heads and labels.
  static int headroom(FontMetrics metrics) {
    return HEAD / 2 + GAP + metrics.getHeight();
  }

  /// @param selected the columns of the selection lines, which labels interrupt
  static List<Hit> paint(
      Graphics2D g, ProfilePlot plot, int width, List<ProfileData> drawn, List<Integer> selected) {
    var hits = new ArrayList<Hit>();
    for (var data : drawn) {
      for (var marker : data.markers()) {
        int x = (int) Math.round(plot.x(marker.distance()));
        int y = (int) Math.round(plot.y(marker.high()));
        int foot = (int) Math.round(plot.y(marker.low()));
        paintStem(g, marker.state(), x, y, foot);
        var reach = new Rectangle(x - REACH, y - REACH, 2 * REACH + 1, foot - y + 2 * REACH + 1);
        hits.add(new Hit(data, marker, x, y, reach, null));
      }
    }
    // Heads go over every stem, so no neighbor's stem crosses one.
    for (var hit : hits) paintHead(g, hit.marker().state(), hit.x(), hit.y());
    return paintLabels(g, plot.left(), width, hits, selected);
  }

  static String color(MarkerState state) {
    return switch (state) {
      case NORMAL -> "cad-dimension";
      case MOVED -> "cad-role-2";
      case SKIPPED -> "text-muted";
      case WARNING -> "warning-text";
    };
  }

  private static void paintStem(Graphics2D g, MarkerState state, int x, int y, int foot) {
    g.setColor(StudioTheme.color(color(state)));
    float width = StudioTheme.px("stroke-focus");
    g.setStroke(
        state == MarkerState.SKIPPED
            ? new BasicStroke(
                width,
                BasicStroke.CAP_BUTT,
                BasicStroke.JOIN_MITER,
                10,
                new float[] {StudioTheme.px("space-6"), StudioTheme.px("space-4")},
                0)
            : new BasicStroke(width));
    g.drawLine(x, y, x, foot);
    g.setStroke(new BasicStroke(width));
    g.drawLine(x - HEAD / 2, foot, x + HEAD / 2, foot);
  }

  /// A square for a mark in place, a diamond for one that moved, a cross for one left out and a
  /// triangle for a warning.
  private static void paintHead(Graphics2D g, MarkerState state, int x, int y) {
    g.setColor(StudioTheme.color(color(state)));
    int half = HEAD / 2;
    var path = new Path2D.Double();
    switch (state) {
      case NORMAL -> g.fillRect(x - half, y - half, HEAD, HEAD);
      case MOVED -> {
        int point = half + GAP;
        path.moveTo(x, y - point);
        path.lineTo(x + point, y);
        path.lineTo(x, y + point);
        path.lineTo(x - point, y);
        path.closePath();
        g.fill(path);
      }
      case SKIPPED -> {
        g.setStroke(new BasicStroke(StudioTheme.px("stroke-focus")));
        g.drawLine(x - half, y - half, x + half, y + half);
        g.drawLine(x - half, y + half, x + half, y - half);
      }
      case WARNING -> {
        path.moveTo(x, y - half - GAP);
        path.lineTo(x + half + GAP, y + half);
        path.lineTo(x - half - GAP, y + half);
        path.closePath();
        g.fill(path);
      }
    }
  }

  /// Draws each label over its head unless it would cover another label or any marker's head.
  ///
  /// @param start the column of the height axis, whose numbers no label may cover
  private static List<Hit> paintLabels(
      Graphics2D g, int start, int width, List<Hit> hits, List<Integer> selected) {
    var metrics = g.getFontMetrics();
    var taken = new ArrayList<Rectangle>(hits.size() * 2);
    for (var hit : hits) taken.add(head(hit.x(), hit.y()));
    var order = new ArrayList<Integer>(hits.size());
    for (int i = 0; i < hits.size(); i++) order.add(i);
    order.sort(
        Comparator.<Integer>comparingInt(i -> LABEL_ORDER.indexOf(hits.get(i).marker().state()))
            .thenComparingInt(i -> hits.get(i).x()));
    var placed = new ArrayList<>(hits);
    for (int i : order) {
      var hit = hits.get(i);
      var text = hit.marker().label();
      int across = metrics.stringWidth(text);
      int left = Math.clamp(hit.x() - across / 2, start, Math.max(start, width - across));
      int top = head(hit.x(), hit.y()).y - metrics.getHeight();
      var box = new Rectangle(left, top, across, metrics.getHeight());
      if (taken.stream().anyMatch(box::intersects)) continue;
      // A little air on both sides, so that two labels never read as one.
      taken.add(new Rectangle(left - REACH, top, across + 2 * REACH, metrics.getHeight()));
      // A selection line through the letters would make them hard to read, so it breaks here.
      if (selected.stream().anyMatch(column -> box.contains(column, box.y))) {
        g.setColor(StudioTheme.color("surface-canvas"));
        g.fill(box);
      }
      g.setColor(StudioTheme.color(color(hit.marker().state())));
      g.drawString(text, left, top + metrics.getAscent());
      placed.set(i, new Hit(hit.source(), hit.marker(), hit.x(), hit.y(), hit.reach(), box));
    }
    return List.copyOf(placed);
  }
}
