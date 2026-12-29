package org.assemblyengine.studio.view3d;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.jspecify.annotations.Nullable;

/// Finds the run that holds a cell, for runs that do not overlap.
final class RunIndex {
  private record Row(int y, int z) {}

  private final Map<Row, TreeMap<Integer, Run>> rows = new HashMap<>();

  RunIndex(List<Run> runs) {
    for (var run : runs)
      rows.computeIfAbsent(new Row(run.y(), run.z()), row -> new TreeMap<>()).put(run.x(), run);
  }

  /// The run that holds the cell, or null.
  @Nullable Run at(int x, int y, int z) {
    var row = rows.get(new Row(y, z));
    var before = row == null ? null : row.floorEntry(x);
    return before != null && before.getValue().lastX() >= x ? before.getValue() : null;
  }

  /// The first x after `x` where a run of the row starts, or `end` when none starts before it.
  int nextStart(int x, int y, int z, int end) {
    var row = rows.get(new Row(y, z));
    var next = row == null ? null : row.higherKey(x);
    return next == null ? end : Math.min(end, next);
  }
}
