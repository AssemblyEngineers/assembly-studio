package org.assemblyengine.studio.view3d;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import org.assemblyengine.studio.artifacts.PlanCellFiles.Change;
import org.jspecify.annotations.Nullable;

/// The cells a plan changes, to find one by its place and to go through them in groups.
///
/// A group is the changed cells of one element that touch, by a face, an edge or a corner. Elements
/// come in the order of how many cells they change, the most first, and so do an element's groups.
/// Building one is linear in the cells but for a search per row, so it belongs off the event
/// thread.
public final class PlanChangeIndex {
  /// Cells of one element that touch.
  ///
  /// @param element the element that owns them, or null when the plan names none
  public record Group(@Nullable String element, SliceSource.Extent extent, int cells) {}

  /// A changed cell a ray meets, and how far along it, in lengths of the ray's direction.
  record Hit(Change change, double distance) {}

  static final Comparator<Change> ORDER =
      Comparator.comparingInt(Change::y).thenComparingInt(Change::z).thenComparingInt(Change::x);

  private final List<Change> cells;
  private final List<Group> groups;
  // The pane asks about each of its rows, and there can be a group for every cell.
  private final Set<@Nullable String> elements = new HashSet<>();
  private final SliceSource.@Nullable Extent extent;

  private PlanChangeIndex(List<Change> cells) {
    this.cells = cells;
    this.groups = grouped();
    for (var group : groups) elements.add(group.element());
    this.extent = cells.isEmpty() ? null : around(groups.stream().map(Group::extent).toList());
  }

  static PlanChangeIndex of(List<Change> cells) {
    var ordered = new ArrayList<>(cells);
    ordered.sort(ORDER);
    return new PlanChangeIndex(Collections.unmodifiableList(ordered));
  }

  public List<Group> groups() {
    return groups;
  }

  /// Whether a group is of this element, or of none for null.
  boolean has(@Nullable String element) {
    return elements.contains(element);
  }

  /// The box the changed cells fill, or null when there are none.
  public SliceSource.@Nullable Extent extent() {
    return extent;
  }

  /// The change at a cell, or null when the plan leaves it alone.
  @Nullable Change at(long x, long y, long z) {
    int found = from(x, y, z);
    return found < cells.size() && holds(found, x, y, z) ? cells.get(found) : null;
  }

  private boolean holds(int index, long x, long y, long z) {
    var cell = cells.get(index);
    return cell.x() == x && cell.y() == y && cell.z() == z;
  }

  /// The position of the first cell at or after a place in [#ORDER].
  private int from(long x, long y, long z) {
    int low = 0;
    int high = cells.size();
    while (low < high) {
      int middle = (low + high) >>> 1;
      var cell = cells.get(middle);
      int side = Long.compare(cell.y(), y);
      if (side == 0) side = Long.compare(cell.z(), z);
      if (side == 0) side = Long.compare(cell.x(), x);
      if (side < 0) low = middle + 1;
      else high = middle;
    }
    return low;
  }

  /// The first changed cell a ray enters that `drawn` accepts, or null. Every cell counts as whole,
  /// as the design's cells do, whatever its block's model fills.
  @Nullable Hit first(Ray ray, Predicate<Change> drawn) {
    if (extent == null) return null;
    var span =
        ray.crossing(
            new double[] {extent.minX(), extent.minY(), extent.minZ()},
            new double[] {extent.maxX() + 1.0, extent.maxY() + 1.0, extent.maxZ() + 1.0});
    if (span == null) return null;
    var walk = new CellWalk(ray, span[0]);
    while (walk.distance() <= span[1]) {
      var change = at(walk.cell(0), walk.cell(1), walk.cell(2));
      if (change != null && drawn.test(change)) return new Hit(change, walk.distance());
      walk.step();
    }
    return null;
  }

  /// The cells a ray passes through, one after another.
  private static final class CellWalk {
    private final long[] cell = new long[3];
    private final int[] step = new int[3];
    private final double[] next = new double[3];
    private final double[] every = new double[3];
    private double distance;

    CellWalk(Ray ray, double start) {
      distance = start;
      for (int axis = 0; axis < 3; axis++) {
        double direction = ray.direction()[axis];
        // A start on a face belongs to the cell the ray is going into, which half a thousandth of a
        // step further along decides.
        double at = ray.origin()[axis] + (start + 1e-6) * direction;
        cell[axis] = (long) Math.floor(at);
        step[axis] = (int) Math.signum(direction);
        double face = step[axis] > 0 ? cell[axis] + 1 : cell[axis];
        next[axis] =
            direction == 0 ? Double.POSITIVE_INFINITY : (face - ray.origin()[axis]) / direction;
        every[axis] = direction == 0 ? Double.POSITIVE_INFINITY : Math.abs(1 / direction);
      }
    }

    long cell(int axis) {
      return cell[axis];
    }

    double distance() {
      return distance;
    }

    void step() {
      int axis = next[0] <= next[1] ? (next[0] <= next[2] ? 0 : 2) : next[1] <= next[2] ? 1 : 2;
      distance = next[axis];
      cell[axis] += step[axis];
      next[axis] += every[axis];
    }
  }

  private List<Group> grouped() {
    var seen = new boolean[cells.size()];
    var found = new ArrayList<Group>();
    var totals = new HashMap<String, Integer>();
    for (int i = 0; i < cells.size(); i++) {
      if (seen[i]) continue;
      var group = spread(i, seen);
      found.add(group);
      totals.merge(name(group), group.cells(), Integer::sum);
    }
    found.sort(
        Comparator.comparingInt((Group group) -> -Objects.requireNonNull(totals.get(name(group))))
            .thenComparing(PlanChangeIndex::name)
            .thenComparingInt(group -> -group.cells()));
    return List.copyOf(found);
  }

  private static String name(Group group) {
    return Objects.requireNonNullElse(group.element(), "");
  }

  /// The group the cell at `start` is in, whose cells are marked in `seen`.
  private Group spread(int start, boolean[] seen) {
    var element = cells.get(start).element();
    var waiting = new ArrayDeque<Integer>();
    var bounds = new Growing();
    int count = 0;
    waiting.add(start);
    seen[start] = true;
    while (!waiting.isEmpty()) {
      var cell = cells.get(waiting.remove());
      bounds.add(cell);
      count++;
      for (int y = cell.y() - 1; y <= cell.y() + 1; y++)
        for (int z = cell.z() - 1; z <= cell.z() + 1; z++)
          for (int i = from(cell.x() - 1L, y, z); i < cells.size(); i++) {
            var near = cells.get(i);
            if (near.y() != y || near.z() != z || near.x() > cell.x() + 1) break;
            if (seen[i] || !Objects.equals(near.element(), element)) continue;
            seen[i] = true;
            waiting.add(i);
          }
    }
    return new Group(element, bounds.extent(), count);
  }

  /// The box around `boxes`, of which there is at least one.
  public static SliceSource.Extent around(List<SliceSource.Extent> boxes) {
    var bounds = new Growing();
    for (var box : boxes) {
      bounds.add(box.minX(), box.minY(), box.minZ());
      bounds.add(box.maxX(), box.maxY(), box.maxZ());
    }
    return bounds.extent();
  }

  private static final class Growing {
    private final int[] low = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE};
    private final int[] high = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};

    void add(Change cell) {
      add(cell.x(), cell.y(), cell.z());
    }

    void add(int... place) {
      for (int axis = 0; axis < 3; axis++) {
        low[axis] = Math.min(low[axis], place[axis]);
        high[axis] = Math.max(high[axis], place[axis]);
      }
    }

    SliceSource.Extent extent() {
      return new SliceSource.Extent(low[0], low[1], low[2], high[0], high[1], high[2]);
    }
  }
}
