package org.assemblyengine.studio.artifacts;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// Checks relationships only after each companion passes its schema.
final class PlanRelationships {
  private record Position(long x, long y, long z) implements Comparable<Position> {
    static Position of(Object value) {
      List<?> at = (List<?>) value;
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
  private final Set<Position> written = new HashSet<>();
  private List<?> units;
  private Map<?, ?> stages;

  PlanRelationships(Map<?, ?> manifest) {
    elements = new HashSet<>((List<?>) manifest.get("elements"));
    roles = ((Map<?, ?>) manifest.get("roles")).keySet();
  }

  void cells(String relative, Object value) {
    String[] chunk =
        relative.substring("cells/c.".length(), relative.length() - ".json".length()).split("\\.");
    Position previous = null;
    for (Object item : (List<?>) value) {
      Map<?, ?> cell = (Map<?, ?>) item;
      Position at = Position.of(cell.get("at"));
      require(
          Long.toString(Math.floorDiv(at.x(), 16)).equals(chunk[0])
              && Long.toString(Math.floorDiv(at.z(), 16)).equals(chunk[1]),
          "Cell is in the wrong chunk");
      require(previous == null || previous.compareTo(at) < 0, "Cells are not strictly ordered");
      previous = at;
      if (cell.get("owner") instanceof Map<?, ?> owner) {
        element(owner.get("element"));
        Object role = owner.get("role");
        require(roles.contains(role), "Cell owner names an unlisted role");
        observedRoles.add(role);
      }
      for (String field : List.of("co_owners", "elements")) {
        if (cell.get(field) instanceof List<?> names) names.forEach(this::element);
      }
      if (Set.of("write", "clear").contains(cell.get("kind"))) written.add(at);
    }
  }

  void order(Object value) {
    units = (List<?>) ((Map<?, ?>) value).get("units");
  }

  void stages(Object value) {
    stages = (Map<?, ?>) value;
  }

  /// The Engine refuses a floating file out of this order (`R-PLAN-127`). A component can hold
  /// blocks the plan leaves as they are, so its cells are not held to the written ones.
  void floating(Object value) {
    var listed = new HashSet<Position>();
    Position lowest = null;
    for (Object component : (List<?>) ((Map<?, ?>) value).get("components")) {
      Position previous = null;
      for (Object item : (List<?>) component) {
        Position at = Position.of(item);
        require(
            previous == null || previous.compareTo(at) < 0,
            "Floating cells are not strictly ordered");
        require(listed.add(at), "A cell floats in two components");
        previous = at;
      }
      Position first = Position.of(((List<?>) component).getFirst());
      require(
          lowest == null || lowest.compareTo(first) < 0, "Floating components are out of order");
      lowest = first;
    }
  }

  Optional<PlanInspection.Staging> finish() {
    require(observedRoles.equals(roles), "Manifest roles do not match cell owners");
    require(units != null, "Plan order is absent");
    // Removing positions detects repeats without keeping a second full position set.
    for (Object unit : units) {
      for (Object at : (List<?>) unit) {
        require(written.remove(Position.of(at)), "Order repeats or names a non-written cell");
      }
    }
    require(written.isEmpty(), "Order omits a written cell");
    if (stages == null) return Optional.empty();
    var stageSizes = (List<?>) stages.get("stages");
    long maxCells = (Long) stages.get("max_cells");
    int offset = 0;
    // Stage sizes count units. The cell limit applies to the sum of their sizes.
    for (Object item : stageSizes) {
      long count = (Long) item;
      require(count <= units.size() - offset, "Stages exceed the available units");
      long cells = 0;
      int end = offset + (int) count;
      while (offset < end) {
        cells += ((List<?>) units.get(offset++)).size();
        require(cells <= maxCells, "Stage exceeds max_cells");
      }
    }
    require(offset == units.size(), "Stages omit units");
    return Optional.of(new PlanInspection.Staging(stageSizes.size(), (int) maxCells));
  }

  private void element(Object name) {
    require(elements.contains(name), "Cell names an unlisted element");
  }

  private static void require(boolean condition, String message) {
    if (!condition) throw new IllegalArgumentException(message);
  }
}
