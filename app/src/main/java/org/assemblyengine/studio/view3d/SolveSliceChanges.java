package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.schematic.SchematicView.Mode;

/// The layers and sections where consecutive views of a solve draw different marks.
record SolveSliceChanges(List<CutRange> layers, List<CutRange> sections) {
  record CutRange(int first, int last) {}

  private record Mark(double x0, double row0, double x1, double row1, String role) {}

  private record Edge(long cut, Mark mark, int delta) {}

  static SolveSliceChanges compare(Viewport.Overlay before, Viewport.Overlay proposed) {
    return new SolveSliceChanges(
        differences(before, proposed, true), differences(before, proposed, false));
  }

  private static List<CutRange> differences(
      Viewport.Overlay before, Viewport.Overlay proposed, boolean top) {
    var edges = new ArrayList<Edge>();
    add(edges, before, top, 1);
    add(edges, proposed, top, -1);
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

  private static void add(List<Edge> edges, Viewport.Overlay overlay, boolean top, int delta) {
    var roles = new HashMap<String, String>();
    for (var entry : overlay.legend()) roles.put(entry.colorToken(), entry.label());
    for (var primitive : overlay.primitives()) {
      // Only shaded columns paint in Top and Side; their captions and tints are not design changes.
      if (!(primitive instanceof Viewport.ShadedColumn column)) continue;
      var min = column.minimum();
      var max = column.maximum();
      if (min.x() >= max.x() || min.y() >= max.y() || min.z() >= max.z()) continue;
      long start = firstCenter(top ? min.y() : min.z());
      long end = firstCenter(top ? max.y() : max.z());
      if (start >= end) continue;
      var mark =
          new Mark(
              min.x(),
              top ? min.z() : min.y(),
              max.x(),
              top ? max.z() : max.y(),
              roles.getOrDefault(column.colorToken(), column.colorToken()));
      edges.add(new Edge(start, mark, delta));
      edges.add(new Edge(end, mark, -delta));
    }
  }

  // A shaded column covers a cut when it includes the center of the block at that cut.
  static long firstCenter(double boundary) {
    return Math.clamp((long) Math.ceil(boundary - 0.5), Integer.MIN_VALUE, Integer.MAX_VALUE + 1L);
  }

  Integer nearest(Mode mode, int at) {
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
