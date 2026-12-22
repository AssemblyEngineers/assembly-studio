package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.lsp.LanguageServer.Run;

/// An element's cells as boxes for the see-through depth pass.
///
/// The pass grows each box by the see-through margin, so two boxes that match on two axes and leave
/// a gap on the third no wider than twice the margin grow into one. Joining them first leaves the
/// same grown cells and far fewer boxes to draw: a straight tunnel's thousands of runs become a
/// handful. Cells a later element took are not this element's.
final class ElementBoxes {
  // The widest gap in cells that two grown boxes still close.
  private static final int GAP = (int) Math.floor(2 * SeeThroughDepth.MARGIN);

  private static final int X = 0;
  private static final int Y = 1;
  private static final int Z = 2;

  // A box as its low corner in the first three places and its high corner, inclusive, in the last.
  private static final int HIGH = 3;

  private ElementBoxes() {}

  static List<Box> of(List<Run> runs) {
    var boxes = new ArrayList<int[]>(runs.size());
    for (var run : runs) {
      if (run.takenBy() != null) continue;
      int end = run.x() + run.length() - 1;
      boxes.add(new int[] {run.x(), run.y(), run.z(), end, run.y(), run.z()});
    }
    var joined = join(join(join(boxes, X), Z), Y);
    return joined.stream()
        .map(box -> new Box(box[0], box[1], box[2], box[3], box[4], box[5]))
        .toList();
  }

  private static List<int[]> join(List<int[]> boxes, int axis) {
    int first = axis == X ? Y : X;
    int second = axis == Z ? Y : Z;
    Comparator<int[]> across =
        (a, b) ->
            Arrays.compare(
                new int[] {a[first], a[second], a[first + HIGH], a[second + HIGH]},
                new int[] {b[first], b[second], b[first + HIGH], b[second + HIGH]});
    var sorted = new ArrayList<>(boxes);
    sorted.sort(across.thenComparingInt(box -> box[axis]));
    var out = new ArrayList<int[]>();
    int[] open = null;
    for (var box : sorted) {
      if (open != null
          && across.compare(open, box) == 0
          && box[axis] - open[axis + HIGH] - 1 <= GAP) {
        open[axis + HIGH] = Math.max(open[axis + HIGH], box[axis + HIGH]);
      } else {
        open = box.clone();
        out.add(open);
      }
    }
    return out;
  }
}
