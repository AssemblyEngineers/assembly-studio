package org.assemblyengine.studio.artifacts;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;

/// Checks relationships only after each companion passes its schema.
final class PlanRelationships {
  private record Position(long x, long y, long z) implements Comparable<Position> {
    /// Only a position that its schema passed reaches here.
    static Position of(@Nullable Object value) {
      List<?> at = Objects.requireNonNull((List<?>) value);
      return new Position((Long) at.get(0), (Long) at.get(1), (Long) at.get(2));
    }

    @Override
    public int compareTo(Position other) {
      int result = Long.compare(y, other.y);
      if (result == 0) result = Long.compare(z, other.z);
      return result == 0 ? Long.compare(x, other.x) : result;
    }
  }

  private final Set<?> elements;
  private final Set<?> roles;
  private final Set<Object> observedRoles = new HashSet<>();
  private final PlanPositions written = new PlanPositions();
  // The size of each unit of the order, which is all the stages need of it.
  private IntStream.Builder unitSizes = IntStream.builder();
  private boolean ordered;
  private boolean strays;
  private @Nullable Map<?, ?> stages;

  PlanRelationships(Map<?, ?> manifest) {
    elements = new HashSet<>((List<?>) manifest.get("elements"));
    roles = Objects.requireNonNull((Map<?, ?>) manifest.get("roles")).keySet();
  }

  /// Checks one whole cell file.
  void cells(String relative, Object value) {
    var each = cells(relative);
    for (Object item : (List<?>) value) each.accept((Map<?, ?>) item);
  }

  /// Checks the cells of one cell file, given one at a time in the file's order.
  Consumer<Map<?, ?>> cells(String relative) {
    String[] chunk =
        relative.substring("cells/c.".length(), relative.length() - ".json".length()).split("\\.");
    var previous = new Position[1];
    return cell -> {
      Position at = Position.of(cell.get("at"));
      require(
          Long.toString(Math.floorDiv(at.x(), 16)).equals(chunk[0])
              && Long.toString(Math.floorDiv(at.z(), 16)).equals(chunk[1]),
          "Cell is in the wrong chunk");
      require(
          previous[0] == null || previous[0].compareTo(at) < 0, "Cells are not strictly ordered");
      previous[0] = at;
      if (cell.get("owner") instanceof Map<?, ?> owner) {
        element(owner.get("element"));
        Object role = owner.get("role");
        require(roles.contains(role), "Cell owner names an unlisted role");
        observedRoles.add(role);
      }
      for (String field : List.of("co_owners", "elements")) {
        if (cell.get(field) instanceof List<?> names) names.forEach(this::element);
      }
      if (Set.of("write", "clear").contains(cell.get("kind"))) written.add(at.x(), at.y(), at.z());
    };
  }

  /// Checks the whole of `order.json`.
  void order(@Nullable Object value) {
    order();
    for (Object unit : members(value, "units")) unit(Objects.requireNonNull(unit));
  }

  /// Begins `order.json`, which follows every cell file.
  void order() {
    ordered = true;
    strays = false;
    unitSizes = IntStream.builder();
    written.seal();
  }

  /// One unit of the order. [#finish] says what is wrong with it.
  void unit(Object value) {
    var unit = (List<?>) value;
    for (Object item : unit) {
      Position at = Position.of(item);
      strays |= !written.take(at.x(), at.y(), at.z());
    }
    unitSizes.add(unit.size());
  }

  void stages(@Nullable Object value) {
    stages = (Map<?, ?>) value;
  }

  /// Checks the whole of `floating.json`.
  void floating(@Nullable Object value) {
    var floating = new Floating();
    for (Object component : members(value, "components")) {
      floating.component();
      for (Object at : (List<?>) component) floating.cell(at);
      floating.endComponent();
    }
    floating.finish();
  }

  /// The Engine refuses a floating file out of this order (`R-PLAN-127`). A component can hold
  /// blocks the plan leaves as they are, so its cells are not held to the written ones.
  static final class Floating {
    private final PlanPositions listed = new PlanPositions();
    private @Nullable Position lowest;
    private @Nullable Position first;
    private @Nullable Position previous;

    /// Begins a component.
    void component() {
      first = null;
      previous = null;
    }

    void cell(Object value) {
      Position at = Position.of(value);
      require(
          previous == null || previous.compareTo(at) < 0,
          "Floating cells are not strictly ordered");
      listed.add(at.x(), at.y(), at.z());
      if (first == null) first = at;
      previous = at;
    }

    void endComponent() {
      // Both readers refuse an empty component before they end it.
      require(
          lowest == null || lowest.compareTo(Objects.requireNonNull(first)) < 0,
          "Floating components are out of order");
      lowest = first;
    }

    void finish() {
      require(!listed.seal(), "A cell floats in two components");
    }
  }

  Optional<PlanInspection.Staging> finish() {
    require(observedRoles.equals(roles), "Manifest roles do not match cell owners");
    require(ordered, "Plan order is absent");
    require(!strays, "Order repeats or names a non-written cell");
    require(written.allTaken(), "Order omits a written cell");
    if (stages == null) return Optional.empty();
    var stageSizes = members(stages, "stages");
    long maxCells = (Long) Objects.requireNonNull(stages.get("max_cells"));
    int[] units = unitSizes.build().toArray();
    int offset = 0;
    // Stage sizes count units. The cell limit applies to the sum of their sizes.
    for (Object item : stageSizes) {
      long count = (Long) item;
      require(count <= units.length - offset, "Stages exceed the available units");
      long cells = 0;
      int end = offset + (int) count;
      while (offset < end) {
        cells += units[offset++];
        require(cells <= maxCells, "Stage exceeds max_cells");
      }
    }
    require(offset == units.length, "Stages omit units");
    return Optional.of(new PlanInspection.Staging(stageSizes.size(), (int) maxCells));
  }

  /// A list that the file's schema requires.
  private static List<?> members(@Nullable Object file, String member) {
    var map = Objects.requireNonNull((Map<?, ?>) file);
    return Objects.requireNonNull((List<?>) map.get(member));
  }

  private void element(@Nullable Object name) {
    require(elements.contains(name), "Cell names an unlisted element");
  }

  private static void require(boolean condition, String message) {
    if (!condition) throw new IllegalArgumentException(message);
  }
}
