package org.assemblyengine.studio.schematic;

import java.util.ArrayList;
import java.util.Collection;
import java.util.IntSummaryStatistics;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.assemblyengine.studio.lsp.LanguageServer.Run;

/// Where an element a conflict finding names writes cells another element also writes.
///
/// The finding says that the two conflict; this says where, from the two elements' runs. Only
/// `write` runs can conflict: a clear or an adopt leaves the cell for the other element to fill.
public final class Overlaps {
  /// Cells two elements both write, as one run of the named element's.
  ///
  /// @param element the element the finding names
  /// @param other the element that writes the same cells
  /// @param run the shared cells, with the role `conflict`
  public record Overlap(String element, String other, Run run) {}

  private static final String WRITE = "write";
  private static final String CONFLICT_ROLE = "conflict";

  // The conflict run carries no real block, so it says what the cells are instead.
  private static final String CONFLICT_BLOCK = "two structure parts";

  private Overlaps() {}

  public enum Status {
    COMPLETE,
    LIMIT_EXCEEDED
  }

  public record Result(Status status, List<Overlap> overlaps) {
    public Result {
      overlaps = List.copyOf(overlaps);
    }
  }

  // Studio limits keep synchronous conflict inspection bounded; they are not Engine limits.
  public static final int INPUT_LIMIT = 2048;
  private static final int WORK_LIMIT = 50000;
  private static final int OUTPUT_LIMIT = 2048;

  public static boolean selectionLimitExceeded(int elements, int diagnostics) {
    return elements > INPUT_LIMIT
        || diagnostics > INPUT_LIMIT
        || (long) elements * diagnostics > WORK_LIMIT;
  }

  public static Result limited() {
    return new Result(Status.LIMIT_EXCEEDED, List.of());
  }

  /// Finds the cells each named element shares with any other element.
  ///
  /// The overlaps come in the order of the names, then the named element's runs, then the other
  /// elements in the map's order, so the same input always gives the same list.
  ///
  /// @param cells every element's runs by element name
  /// @param named the elements a conflict finding names
  public static Result of(Map<String, List<Run>> cells, Collection<String> named) {
    return of(cells, named, INPUT_LIMIT, WORK_LIMIT, OUTPUT_LIMIT);
  }

  static Result of(
      Map<String, List<Run>> cells,
      Collection<String> named,
      int inputLimit,
      int workLimit,
      int outputLimit) {
    var overlaps = new ArrayList<Overlap>();
    int inputs = 0, work = 0;
    // Count outer entries too, including names absent from the map and empty run lists.
    for (var name : named) {
      if (++inputs > inputLimit) return limited();
      for (var run : cells.getOrDefault(name, List.of())) {
        if (++inputs > inputLimit) return limited();
        // Cells an element lost to a later element in its own file are not written by it.
        if (!run.role().equals(WRITE) || run.takenBy() != null) continue;
        for (var other : cells.entrySet()) {
          if (++work > workLimit) return limited();
          if (other.getKey().equals(name)) continue;
          for (var otherRun : other.getValue()) {
            if (++work > workLimit) return limited();
            var shared = overlap(name, run, other.getKey(), otherRun);
            if (shared.isPresent()) {
              if (overlaps.size() >= outputLimit) return limited();
              overlaps.add(shared.orElseThrow());
            }
          }
        }
      }
    }
    return new Result(Status.COMPLETE, overlaps);
  }

  // Two runs share cells when both write, lie on the same row of X, and their X spans meet.
  private static Optional<Overlap> overlap(String name, Run run, String other, Run otherRun) {
    boolean sameRow = otherRun.y() == run.y() && otherRun.z() == run.z();
    if (!otherRun.role().equals(WRITE) || otherRun.takenBy() != null || !sameRow) {
      return Optional.empty();
    }

    int from = Math.max(run.x(), otherRun.x());
    int to = Math.min(run.lastX(), otherRun.lastX());
    if (from > to) {
      return Optional.empty();
    }

    var shared = new Run(run.y(), run.z(), from, to - from + 1, CONFLICT_ROLE, CONFLICT_BLOCK);
    return Optional.of(new Overlap(name, other, shared));
  }

  /// A one-line place for a set of overlaps, such as "32 cells at Y 64, X 112 to 116, Z -39 to -33,
  /// shared with platform_deck".
  ///
  /// The place is the box that holds every overlap, so it spans more than the overlaps cover when
  /// they are scattered. Empty when there are no overlaps.
  public static String describe(List<Overlap> overlaps) {
    if (overlaps.isEmpty()) {
      return "";
    }

    long cells = overlaps.stream().mapToLong(o -> o.run().length()).sum();
    var xs =
        overlaps.stream()
            .flatMapToInt(o -> IntStream.of(o.run().x(), o.run().lastX()))
            .summaryStatistics();
    var ys = overlaps.stream().mapToInt(o -> o.run().y()).summaryStatistics();
    var zs = overlaps.stream().mapToInt(o -> o.run().z()).summaryStatistics();
    var others = overlaps.stream().map(Overlap::other).distinct().toList();
    return cells
        + (cells == 1 ? " cell" : " cells")
        + " at Y "
        + range(ys)
        + ", X "
        + range(xs)
        + ", Z "
        + range(zs)
        + ", shared with "
        + String.join(", ", others);
  }

  private static String range(IntSummaryStatistics values) {
    int low = values.getMin();
    int high = values.getMax();
    return low == high ? Integer.toString(low) : low + " to " + high;
  }
}
