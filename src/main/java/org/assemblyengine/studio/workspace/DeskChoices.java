package org.assemblyengine.studio.workspace;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.workspace.dock.PaneLayout;

/// What a person has changed in a desk's arrangement, so that an arrangement remembered for the
/// site and read after the window opened fills in only the rest.
///
/// Fields carry the names they have in a saved arrangement. Each is chosen on its own, except that
/// `automatic` goes with `active`, which only together say whether the task slot shows, and that a
/// pane's region and whether it floats are one field, `pane:` and the pane's id.
final class DeskChoices {
  private static final List<String> FIELDS =
      List.of(
          "active",
          "automatic",
          "output",
          "pinned",
          "source",
          "preview",
          "last",
          "left",
          "right",
          "editor",
          "drawer");
  private static final Map<String, PaneLayout.Size> SIZES =
      Map.of(
          "left", PaneLayout.Size.LEFT,
          "right", PaneLayout.Size.RIGHT,
          "editor", PaneLayout.Size.EDITOR,
          "drawer", PaneLayout.Size.BOTTOM);
  private static final List<String> FRONTS = List.of("active", "output", "pinned", "source");
  private static final String PANE = "pane:";

  private final Set<String> fields = new LinkedHashSet<>();
  private boolean whole;

  /// Starts over. What Studio arranged while it built the window is nobody's choice.
  void clear() {
    fields.clear();
    whole = false;
  }

  void add(String field) {
    fields.add(field);
  }

  /// A reset or a named layout chooses the whole arrangement.
  void chooseAll() {
    whole = true;
  }

  boolean all() {
    return whole;
  }

  boolean any() {
    return whole || !fields.isEmpty();
  }

  Set<String> fields() {
    return Set.copyOf(fields);
  }

  /// Puts the choice back to what [#fields()] returned.
  void keep(Set<String> chosen) {
    fields.clear();
    fields.addAll(chosen);
  }

  /// Chooses every field that differs between two snapshots of the desk.
  void note(Map<String, Object> before, Map<String, Object> after) {
    for (var field : FIELDS)
      if (!Objects.equals(before.get(field), after.get(field)))
        fields.add(field.equals("automatic") ? "active" : field);
    var panes = new LinkedHashSet<String>();
    for (var snapshot : List.of(before, after)) {
      panes.addAll(Json.object(snapshot.get("locations")).keySet());
      for (var id : (List<?>) snapshot.get("floating")) panes.add((String) id);
    }
    for (var id : panes) if (!placed(before, id).equals(placed(after, id))) fields.add(PANE + id);
  }

  private static List<Object> placed(Map<String, Object> snapshot, String id) {
    var region = Json.object(snapshot.get("locations")).get(id);
    return List.of(
        Objects.requireNonNullElse(region, ""), ((List<?>) snapshot.get("floating")).contains(id));
  }

  /// Runs what Studio does by itself, which chooses nothing.
  void ignoring(Runnable change) {
    var kept = fields();
    try {
      change.run();
    } finally {
      keep(kept);
    }
  }

  /// Returns what puts the choice of each size back as it is now, for a drag that is taken back.
  Runnable sizeSnapshot() {
    var marked = fields();
    return () -> fields.removeIf(field -> SIZES.containsKey(field) && !marked.contains(field));
  }

  Set<PaneLayout.Size> sizes() {
    var chosen = EnumSet.noneOf(PaneLayout.Size.class);
    SIZES.forEach((field, size) -> {
      if (fields.contains(field)) chosen.add(size);
    });
    return chosen;
  }

  /// The remembered arrangement, with each field named in `chosen` as `current` has it. A pane
  /// chosen for the front of a region also stays in that region.
  static Map<String, Object> over(
      Map<String, Object> remembered, Map<String, Object> current, Set<String> chosen) {
    var result = new LinkedHashMap<>(remembered);
    for (var field : FIELDS)
      if (chosen.contains(field.equals("automatic") ? "active" : field))
        take(current, result, field);
    var panes = new LinkedHashSet<String>();
    for (var field : chosen) if (field.startsWith(PANE)) panes.add(field.substring(PANE.length()));
    for (var front : FRONTS)
      if (chosen.contains(front) && current.get(front) instanceof String id) panes.add(id);
    var locations = new LinkedHashMap<String, Object>();
    if (remembered.get("locations") instanceof Map<?, ?> saved)
      locations.putAll(Json.object(saved));
    var chosenLocations = Json.object(current.get("locations"));
    for (var id : panes) take(chosenLocations, locations, id);
    result.put("locations", locations);
    return result;
  }

  private static void take(Map<String, Object> from, Map<String, Object> into, String key) {
    if (from.containsKey(key)) into.put(key, from.get(key));
    else into.remove(key);
  }
}
