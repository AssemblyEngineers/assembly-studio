package org.assemblyengine.studio.cli;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The engine decides which later claims block reversal and which one must be undone first. Keep
/// the reported positions, including claims by other assemblies, in receipt order.
final class RollbackBlockers {
  private RollbackBlockers() {}

  static String read(Map<String, @Nullable Object> event) {
    EventFields.keys(event, Set.of("event", "findings", "blockers", "undo_first"), Set.of());
    if (!(event.get("blockers") instanceof List<?> blockers))
      throw EventFields.bad("invalid rollback blockers");
    var ids = new HashSet<String>();
    var text = new StringBuilder();
    String previous = "";
    for (var raw : blockers) {
      var blocker = EventFields.object(raw);
      var id = EventFields.string(blocker, "receipt_id");
      if (!id.matches("r-[0-9]{12}") || previous.compareTo(id) > 0)
        throw EventFields.bad("invalid blocker order");
      ids.add(id);
      previous = id;
      text.append(describe(blocker, id));
    }
    var first = event.get("undo_first");
    if (first != null) {
      if (!(first instanceof String id) || !ids.contains(id))
        throw EventFields.bad("invalid first rollback");
      text.append("\nRoll back ").append(id).append(" first.");
    }
    return text.toString();
  }

  private static String describe(Map<String, @Nullable Object> blocker, String id) {
    EventFields.keys(
        blocker,
        Set.of("receipt_id", "assembly", "dimension", "at", "cause", "owners", "retained"),
        Set.of());
    var assembly = EventFields.string(blocker, "assembly");
    var dimension = EventFields.string(blocker, "dimension");
    var cause = EventFields.string(blocker, "cause");
    if (!assembly.matches("[a-z][a-z0-9_]*")
        || !dimension.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")
        || !cause.matches("[a-z_]+")
        || !(blocker.get("retained") instanceof Boolean))
      throw EventFields.bad("invalid rollback blocker");
    if (!(blocker.get("owners") instanceof List<?> owners)
        || !owners.stream().allMatch(String.class::isInstance))
      throw EventFields.bad("invalid blocker owners");
    if (!(blocker.get("at") instanceof List<?> at)
        || at.size() != 3
        || !at.stream().allMatch(Long.class::isInstance))
      throw EventFields.bad("invalid blocker position");
    return "\n" + id + " · " + assembly + " · " + dimension + " " + at + " · " + cause;
  }
}
