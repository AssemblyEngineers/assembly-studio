package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import org.assemblyengine.studio.view3d.SceneProjection.Sight;
import org.assemblyengine.studio.view3d.SliceSource.Extent;
import org.jspecify.annotations.Nullable;

/// Tracks elements made since the site opened until the builder sees or acknowledges them.
final class UnseenElements {
  record Notice(List<String> names, boolean allTooSmall, boolean awaitingProjection) {
    String text() {
      if (names.isEmpty()) return "";
      String where = allTooSmall ? " too far away to see" : " out of view";
      return names.size() == 1
          ? "The new element " + names.getFirst() + " is" + where
          : names.size() + " new elements are" + where;
    }
  }

  private final Map<String, @Nullable Extent> cells = new LinkedHashMap<>();
  private Notice notice = new Notice(List.of(), true, false);

  boolean add(@Nullable String name, @Nullable Extent box) {
    if (name == null || name.isBlank()) return false;
    cells.put(name, box);
    return true;
  }

  boolean contains(@Nullable String name) {
    return cells.containsKey(name);
  }

  @Nullable Extent bounds(@Nullable String name) {
    return cells.get(name);
  }

  Set<String> names() {
    return Set.copyOf(cells.keySet());
  }

  Notice notice() {
    return notice;
  }

  /// A late report cannot settle membership. An omitted element keeps its place in the tracker with
  /// no reported cells, and a deleted source file can settle removal even then.
  boolean updateCells(
      Map<String, @Nullable Extent> boxes, boolean current, Predicate<String> gone) {
    boolean changed = false;
    for (var iterator = cells.entrySet().iterator(); iterator.hasNext(); ) {
      var entry = iterator.next();
      String name = entry.getKey();
      if (current ? !boxes.containsKey(name) : gone.test(name)) {
        iterator.remove();
        changed = true;
      } else {
        var box = boxes.get(name);
        if (!Objects.equals(box, entry.getValue())) {
          entry.setValue(box);
          changed = true;
        }
      }
    }
    return changed;
  }

  Notice refresh(
      @Nullable String selected,
      Sight selectedSight,
      boolean scanScene,
      Function<Extent, Sight> sceneSight) {
    var names = new ArrayList<String>();
    boolean selectedAway = selected != null && contains(selected) && selectedSight.outOfView();
    if (selectedAway) names.add(selected);
    boolean selectedTooSmall = !selectedAway || selectedSight == Sight.TOO_SMALL;
    boolean awaitingSelection = contains(selected) && selectedSight == Sight.UNKNOWN;
    if (!scanScene) return publish(names, selectedTooSmall, awaitingSelection);

    boolean allTooSmall = selectedTooSmall;
    boolean awaitingProjection = awaitingSelection;
    for (var iterator = cells.entrySet().iterator(); iterator.hasNext(); ) {
      var entry = iterator.next();
      if (entry.getValue() == null || entry.getKey().equals(selected)) continue;
      var sight = sceneSight.apply(entry.getValue());
      if (sight == Sight.UNKNOWN) {
        awaitingProjection = true;
      } else if (sight == Sight.IN) {
        iterator.remove();
      } else {
        names.add(entry.getKey());
        allTooSmall &= sight == Sight.TOO_SMALL;
      }
    }
    return publish(names, allTooSmall, awaitingProjection);
  }

  private Notice publish(List<String> names, boolean allTooSmall, boolean awaitingProjection) {
    notice = new Notice(List.copyOf(names), allTooSmall, awaitingProjection);
    return notice;
  }

  void forget(@Nullable String name) {
    cells.remove(name);
  }

  void dismissNotice() {
    takeNotice().forEach(cells::remove);
  }

  /// Consumes precisely the names shown when the builder presses Show or Dismiss.
  List<String> takeNotice() {
    var names = notice.names();
    notice = new Notice(List.of(), true, false);
    return names;
  }
}
