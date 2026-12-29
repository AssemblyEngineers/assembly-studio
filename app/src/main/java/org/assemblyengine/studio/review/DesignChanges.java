package org.assemblyengine.studio.review;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.jspecify.annotations.Nullable;

/// What changed between two design cells files, by element and by cell.
///
/// The comparison is between the cells of the retained compile, not between plans, because a plan
/// leaves out the cells of a held element and the cells already built. An element that is renamed
/// is one removed and one added element: nothing here guesses a rename.
///
/// A cell belongs to the element that gets it, as the file says, so a cell that moves from one
/// element to another is a removed cell of the first and an added cell of the second. A cell counts
/// as changed when the same element has it in both files and its role, block, block state
/// properties or held state differ, or the contenders of a conflict there differ. Whether a cell is
/// in place is a fact about the world when the compile ran, not about the design, so it never makes
/// a cell changed.
///
/// Elements come in code point order of their names. The cells of an element are boxes in ascending
/// y, then z, then x, as the file orders its runs: the stretches along X that differ in the same
/// way, and the rows of those that lie side by side along Z, are one box.
///
/// @param outcome what was compared
/// @param compared the box both files cover, which the cells counted lie in, or empty when nothing
///   was compared
/// @param elements the elements with at least one added, removed or changed cell
/// @param unchangedElements how many elements have cells in the compared box and no change
public record DesignChanges(
    Outcome outcome, Optional<Span> compared, List<ElementChange> elements, int unchangedElements) {
  public DesignChanges {
    elements = List.copyOf(elements);
  }

  /// Whether the two files were compared.
  public enum Outcome {
    /// Both files were compared over the box they share.
    COMPARED,
    /// The checkpoint kept no design cells, because the engine had no retained compile when it was
    /// taken, so there is nothing to compare with.
    NO_CHECKPOINT_CELLS,
    /// The boxes of the two files share no cell.
    NO_COMMON_REGION
  }

  /// How an element or a cell differs.
  public enum Kind {
    ADDED,
    REMOVED,
    CHANGED
  }

  /// What a cell holds for one element.
  ///
  /// @param role write or clear for an owner, conflict for a cell that elements cannot share
  /// @param block the planned block id, or empty for a conflict
  /// @param properties the block state properties of the block
  /// @param held whether the element is held out of the plan
  /// @param contenders the elements that claim a conflict cell, in code point order, and empty for
  ///   any other cell
  public record CellState(
      Role role,
      String block,
      Map<String, String> properties,
      boolean held,
      List<String> contenders) {
    public CellState {
      properties = Map.copyOf(properties);
      contenders = List.copyOf(contenders);
    }

    static CellState of(Run run) {
      return new CellState(
          run.role(),
          run.block(),
          run.properties(),
          run.held(),
          run.role() == Role.CONFLICT ? run.elements() : List.of());
    }
  }

  /// Cells of one element that changed in the same way: a box one cell high, `length` cells along X
  /// from `x` and `depth` cells along Z from `z`, at one `y`, all with the same state before and
  /// the same after.
  ///
  /// @param kind added when the element did not have the cells, removed when it no longer does
  /// @param before what the cells held, or empty when they are added
  /// @param after what the cells hold now, or empty when they are removed
  public record CellChange(
      Kind kind,
      long x,
      long y,
      long z,
      int length,
      int depth,
      Optional<CellState> before,
      Optional<CellState> after) {
    /// How many cells the box holds.
    public long cells() {
      return (long) length * depth;
    }
  }

  /// What changed for one element.
  ///
  /// @param name the element's name
  /// @param kind added when no cell of it was in the first file, removed when none is in the
  ///   second, else changed
  /// @param cellsAdded how many cells it has now that it did not
  /// @param cellsRemoved how many cells it had that it no longer has
  /// @param cellsChanged how many cells it has in both files, with a different state
  /// @param cells the boxes of cells that differ, in ascending y, then z, then x of their first
  ///   cell
  public record ElementChange(
      String name,
      Kind kind,
      long cellsAdded,
      long cellsRemoved,
      long cellsChanged,
      List<CellChange> cells) {
    public ElementChange {
      cells = List.copyOf(cells);
    }
  }

  /// Compares the checkpoint's design cells with today's.
  ///
  /// @param before the checkpoint's file, or empty when it kept none: the result then says so and
  ///   lists no element, instead of calling every cell added
  /// @param after today's file
  public static DesignChanges compare(Optional<DesignCellsFile> before, DesignCellsFile after) {
    return before.map(file -> compare(file, after)).orElseGet(DesignChanges::noCheckpointCells);
  }

  /// Compares two files over the box they share. A cell outside the other file's box is not
  /// counted, since the other file says nothing about it.
  public static DesignChanges compare(DesignCellsFile before, DesignCellsFile after) {
    var common = intersection(before.region(), after.region());
    if (common.isEmpty())
      return new DesignChanges(Outcome.NO_COMMON_REGION, Optional.empty(), List.of(), 0);
    var box = common.get();
    var cellsBefore = rows(before, box);
    var cellsAfter = rows(after, box);

    var names = new TreeSet<>(CODE_POINTS);
    names.addAll(cellsBefore.keySet());
    names.addAll(cellsAfter.keySet());
    var changes = new ArrayList<ElementChange>();
    int unchanged = 0;
    for (var name : names) {
      var change = element(name, cellsBefore.get(name), cellsAfter.get(name));
      if (change == null) unchanged++;
      else changes.add(change);
    }
    return new DesignChanges(Outcome.COMPARED, common, changes, unchanged);
  }

  private static DesignChanges noCheckpointCells() {
    return new DesignChanges(Outcome.NO_CHECKPOINT_CELLS, Optional.empty(), List.of(), 0);
  }

  /// Whether nothing was found to differ in a comparison that was made.
  public boolean isEmpty() {
    return elements.isEmpty();
  }

  /// How many elements have the given kind of change.
  public long count(Kind kind) {
    return elements.stream().filter(e -> e.kind() == kind).count();
  }

  private static final Comparator<String> CODE_POINTS =
      (a, b) -> {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
          int left = a.codePointAt(i);
          int right = b.codePointAt(j);
          if (left != right) return Integer.compare(left, right);
          i += Character.charCount(left);
          j += Character.charCount(right);
        }
        return Integer.compare(a.length() - i, b.length() - j);
      };

  private static Optional<Span> intersection(Span a, Span b) {
    var min =
        new Point(
            Math.max(a.min().x(), b.min().x()),
            Math.max(a.min().y(), b.min().y()),
            Math.max(a.min().z(), b.min().z()));
    var max =
        new Point(
            Math.min(a.max().x(), b.max().x()),
            Math.min(a.max().y(), b.max().y()),
            Math.min(a.max().z(), b.max().z()));
    if (min.x() > max.x() || min.y() > max.y() || min.z() > max.z()) return Optional.empty();
    return Optional.of(new Span(min, max));
  }

  /// The cells of a stretch of one row along X.
  private record Segment(long from, long to, CellState state) {}

  /// A row of cells: the cells at one y and z.
  private record Row(long y, long z) implements Comparable<Row> {
    @Override
    public int compareTo(Row other) {
      int byY = Long.compare(y, other.y);
      return byY != 0 ? byY : Long.compare(z, other.z);
    }
  }

  /// The cells each element has in the box, as stretches of rows. A conflict is a cell of each
  /// contender.
  private static Map<String, TreeMap<Row, List<Segment>>> rows(DesignCellsFile file, Span box) {
    var byElement = new HashMap<String, TreeMap<Row, List<Segment>>>();
    for (var run : file.runs()) {
      if (run.y() < box.min().y() || run.y() > box.max().y()) continue;
      if (run.z() < box.min().z() || run.z() > box.max().z()) continue;
      long from = Math.max(run.x(), box.min().x());
      long to = Math.min((long) run.x() + run.length() - 1, box.max().x());
      if (from > to) continue;
      var state = CellState.of(run);
      for (var element : run.elements())
        byElement
            .computeIfAbsent(element, key -> new TreeMap<>())
            .computeIfAbsent(new Row(run.y(), run.z()), key -> new ArrayList<>())
            .add(new Segment(from, to, state));
    }
    for (var rows : byElement.values())
      for (var row : rows.values()) row.sort(Comparator.comparingLong(Segment::from));
    return byElement;
  }

  /// The change to one element, or null when none of its cells differ.
  private static @Nullable ElementChange element(
      String name,
      @Nullable TreeMap<Row, List<Segment>> before,
      @Nullable TreeMap<Row, List<Segment>> after) {
    var none = new TreeMap<Row, List<Segment>>();
    var was = before == null ? none : before;
    var is = after == null ? none : after;
    var keys = new TreeSet<>(was.keySet());
    keys.addAll(is.keySet());
    var cells = new ArrayList<CellChange>();
    var open = new HashMap<List<Object>, Integer>();
    for (var key : keys) {
      var stretches = sweep(key, was.getOrDefault(key, List.of()), is.getOrDefault(key, List.of()));
      var next = new HashMap<List<Object>, Integer>();
      for (var cell : stretches) {
        // The row before this one, with the same stretch changed the same way, is the box to grow.
        var same =
            List.<Object>of(
                cell.kind(), cell.y(), cell.x(), cell.length(), cell.before(), cell.after());
        var index = open.get(same);
        var box = index == null ? null : cells.get(index);
        if (index != null && box != null && box.z() + box.depth() == cell.z()) {
          cells.set(
              index,
              new CellChange(
                  box.kind(),
                  box.x(),
                  box.y(),
                  box.z(),
                  box.length(),
                  box.depth() + 1,
                  box.before(),
                  box.after()));
          next.put(same, index);
        } else {
          cells.add(cell);
          next.put(same, cells.size() - 1);
        }
      }
      open = next;
    }
    long added = 0;
    long removed = 0;
    long changed = 0;
    for (var box : cells) {
      switch (box.kind()) {
        case ADDED -> added += box.cells();
        case REMOVED -> removed += box.cells();
        case CHANGED -> changed += box.cells();
      }
    }
    if (cells.isEmpty()) return null;
    cells.sort(
        Comparator.comparingLong(CellChange::y)
            .thenComparingLong(CellChange::z)
            .thenComparingLong(CellChange::x));
    var kind = was.isEmpty() ? Kind.ADDED : is.isEmpty() ? Kind.REMOVED : Kind.CHANGED;
    return new ElementChange(name, kind, added, removed, changed, cells);
  }

  /// The stretches of one row where the element's cells differ, left to right, with neighbors that
  /// differ in the same way joined.
  private static List<CellChange> sweep(Row row, List<Segment> before, List<Segment> after) {
    var edges = new TreeSet<Long>();
    for (var segment : before) {
      edges.add(segment.from());
      edges.add(segment.to() + 1);
    }
    for (var segment : after) {
      edges.add(segment.from());
      edges.add(segment.to() + 1);
    }
    var out = new ArrayList<CellChange>();
    Long start = null;
    for (var edge : edges) {
      if (start != null) {
        var was = stateAt(before, start);
        var is = stateAt(after, start);
        var kind = kind(was, is);
        if (kind != null) {
          long length = edge - start;
          var last = out.isEmpty() ? null : out.getLast();
          if (last != null
              && last.kind() == kind
              && last.x() + last.length() == start
              && last.before().equals(Optional.ofNullable(was))
              && last.after().equals(Optional.ofNullable(is))) {
            out.set(
                out.size() - 1,
                new CellChange(
                    kind,
                    last.x(),
                    row.y(),
                    row.z(),
                    Math.toIntExact(last.length() + length),
                    1,
                    last.before(),
                    last.after()));
          } else {
            out.add(
                new CellChange(
                    kind,
                    start,
                    row.y(),
                    row.z(),
                    Math.toIntExact(length),
                    1,
                    Optional.ofNullable(was),
                    Optional.ofNullable(is)));
          }
        }
      }
      start = edge;
    }
    return out;
  }

  private static @Nullable Kind kind(@Nullable CellState was, @Nullable CellState is) {
    if (was == null) return is == null ? null : Kind.ADDED;
    if (is == null) return Kind.REMOVED;
    return was.equals(is) ? null : Kind.CHANGED;
  }

  /// The state of the cell at `x` in a row sorted by where its stretches start, or null when the
  /// element has no cell there.
  private static @Nullable CellState stateAt(List<Segment> row, long x) {
    int low = 0;
    int high = row.size() - 1;
    while (low <= high) {
      int middle = (low + high) >>> 1;
      var segment = row.get(middle);
      if (x < segment.from()) high = middle - 1;
      else if (x > segment.to()) low = middle + 1;
      else return segment.state();
    }
    return null;
  }
}
