package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.schematic.SchematicView.Mode;
import org.jspecify.annotations.Nullable;

/// The layers and sections where consecutive views of a solve draw different marks. A mark is what
/// the slice draws of a shaded column, line, shape or box outline on one cut, with the role its
/// color names. Labels are words about the design, and a tint alone does not change a role, so
/// neither counts as a change.
record SolveSliceChanges(List<CutRange> layers, List<CutRange> sections) {
  record CutRange(int first, int last) {}

  // A mark whose footprint differs from cut to cut is followed this far. A longer one counts as a
  // whole on every cut it crosses, which can only report more change than there is.
  private static final int FOLLOWED = 4096;

  /// @param footprint the coordinates drawn, on the slice's two axes, in no particular order
  /// @param style how the stroke is drawn, or null for a fill
  private record Mark(
      Class<?> kind, List<List<Long>> footprint, Viewport.@Nullable LineStyle style, String role) {}

  private record Edge(long cut, Mark mark, int delta) {}

  static SolveSliceChanges compare(Viewport.Overlay before, Viewport.Overlay proposed) {
    return new SolveSliceChanges(
        differences(before, proposed, Mode.PLAN), differences(before, proposed, Mode.ELEVATION));
  }

  private static List<CutRange> differences(
      Viewport.Overlay before, Viewport.Overlay proposed, Mode mode) {
    var edges = new ArrayList<Edge>();
    add(edges, before, mode, 1);
    add(edges, proposed, mode, -1);
    edges.sort(Comparator.comparingLong(Edge::cut));
    var active = new HashMap<Mark, Integer>();
    var differing = new ArrayList<CutRange>();
    long first = 0;
    for (int i = 0; i < edges.size(); ) {
      long cut = edges.get(i).cut();
      boolean same = active.isEmpty();
      do {
        var edge = edges.get(i++);
        int count = active.getOrDefault(edge.mark(), 0) + edge.delta();
        if (count == 0) active.remove(edge.mark());
        else active.put(edge.mark(), count);
      } while (i < edges.size() && edges.get(i).cut() == cut);
      if (same && !active.isEmpty()) first = cut;
      else if (!same && active.isEmpty()) differing.add(new CutRange((int) first, (int) (cut - 1)));
    }
    return List.copyOf(differing);
  }

  private static void add(List<Edge> edges, Viewport.Overlay overlay, Mode mode, int delta) {
    var roles = new HashMap<String, String>();
    for (var entry : overlay.legend()) roles.put(entry.colorToken(), entry.label());
    for (var part : OverlayMarks.parts(overlay)) {
      var primitive = part.primitive();
      var corners = OverlayMarks.corners(primitive);
      // What has a point missing draws nothing, and the paint pass reports it.
      if (corners.isEmpty()) continue;
      var token = OverlayMarks.colorToken(primitive);
      new Source(edges, mode, roles.getOrDefault(token, token), delta).add(primitive, corners);
    }
  }

  // One primitive's marks, as edges into and out of the cuts that show each.
  private record Source(List<Edge> edges, Mode mode, String role, int delta) {
    void add(Viewport.Primitive primitive, List<Workspace.Point> corners) {
      var depths = corners.stream().mapToDouble(p -> OverlaySlicePainter.depth(mode, p)).toArray();
      double low = Arrays.stream(depths).min().orElseThrow();
      double high = Arrays.stream(depths).max().orElseThrow();
      switch (primitive) {
        case Viewport.ShadedColumn column -> column(column, low, high);
        case Viewport.Outline outline ->
            range(
                OverlaySlicePainter.firstBlock(low),
                OverlaySlicePainter.lastBlock(low, high),
                mark(Viewport.Outline.class, corners, outline.style()));
        case Viewport.Line line -> {
          // A level line lies in one block, and one along the axis is the same dot in each.
          boolean same =
              low == high || project(corners.getFirst()).equals(project(corners.getLast()));
          follow(
              low,
              high,
              mark(Viewport.Line.class, corners, line.style()),
              same
                  ? null
                  : at ->
                      mark(
                          Viewport.Line.class,
                          OverlaySlicePainter.span(mode, line.from(), line.to(), at),
                          line.style()));
        }
        case Viewport.Shape shape ->
            follow(
                low,
                high,
                mark(Viewport.Shape.class, corners, null),
                low == high
                    ? null
                    : at ->
                        mark(
                            Viewport.Shape.class,
                            OverlaySlicePainter.slab(mode, corners, at),
                            null));
        case Viewport.Label label -> {}
        case Viewport.Pickable pickable -> {}
      }
    }

    // A column shows where it covers the middle of the block, and nowhere when it is flat.
    private void column(Viewport.ShadedColumn column, double low, double high) {
      var min = column.minimum();
      var max = column.maximum();
      if (min.x() >= max.x() || min.y() >= max.y() || min.z() >= max.z()) return;
      range(
          firstCenter(low),
          firstCenter(high) - 1,
          mark(Viewport.ShadedColumn.class, List.of(min, max), null));
    }

    // `perCut` is null when every crossed cut shows `whole`.
    private void follow(
        double low,
        double high,
        Mark whole,
        java.util.function.@Nullable DoubleFunction<Mark> perCut) {
      double first = OverlaySlicePainter.firstBlock(low);
      double last = OverlaySlicePainter.lastBlock(low, high);
      if (perCut == null || last - first >= FOLLOWED) {
        range(first, last, whole);
        return;
      }
      for (double at = first; at <= last; at++) range(at, at, perCut.apply(at));
    }

    private void range(double first, double last, Mark mark) {
      long start = block(first);
      long end = block(last) + 1;
      if (start >= end) return;
      edges.add(new Edge(start, mark, delta));
      edges.add(new Edge(end, mark, -delta));
    }

    // Rounded, so two lines along one path compare equal wherever each was cut from.
    private List<Long> project(Workspace.Point point) {
      return List.of(
          Math.round(point.x() * 1e6),
          Math.round((mode == Mode.PLAN ? point.z() : point.y()) * 1e6));
    }

    private Mark mark(
        Class<?> kind, List<Workspace.Point> points, Viewport.@Nullable LineStyle style) {
      var footprint =
          points.stream()
              .map(this::project)
              .sorted(
                  Comparator.<List<Long>>comparingLong(List::getFirst)
                      .thenComparingLong(List::getLast))
              .toList();
      return new Mark(kind, footprint, style, role);
    }
  }

  // A shaded column covers a cut when it includes the center of the block at that cut.
  static long firstCenter(double boundary) {
    return block(Math.ceil(boundary - 0.5));
  }

  private static long block(double value) {
    return Math.clamp((long) value, Integer.MIN_VALUE, Integer.MAX_VALUE + 1L);
  }

  @Nullable Integer nearest(Mode mode, int at) {
    var ranges = mode == Mode.PLAN ? layers : sections;
    int low = 0, high = ranges.size();
    while (low < high) {
      int mid = (low + high) >>> 1;
      if (ranges.get(mid).last() < at) low = mid + 1;
      else high = mid;
    }
    var previous = low == 0 ? null : ranges.get(low - 1);
    var next = low == ranges.size() ? null : ranges.get(low);
    if (next == null) return previous == null ? null : previous.last();
    if (at >= next.first()) return at;
    if (previous == null) return next.first();
    return (long) at - previous.last() <= (long) next.first() - at ? previous.last() : next.first();
  }
}
