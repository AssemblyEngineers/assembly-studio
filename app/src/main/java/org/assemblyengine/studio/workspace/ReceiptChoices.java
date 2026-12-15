package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.workspace.CommandDefaults.Choices;

/// Check needs the kind of one receipt. Roll back also needs its relationships to the whole store.
/// Keep those two facts independent when another receipt is missing or unreadable.
record ReceiptChoices(
    Choices all, List<String> rollbackIds, Map<String, String> kinds, String rollbackStoreProblem) {
  ReceiptChoices {
    rollbackIds = List.copyOf(rollbackIds);
    kinds = Map.copyOf(kinds);
  }

  ReceiptChoices(Choices all, List<String> rollbackIds, Map<String, String> kinds) {
    this(all, rollbackIds, kinds, null);
  }

  static ReceiptChoices read(
      Path site,
      List<String> ids,
      List<String> rollbackIds,
      boolean check,
      String rollbackStoreProblem) {
    var kinds = new HashMap<String, String>();
    if (check)
      for (var id : ids) {
        var kind = ReceiptInspection.recordedKind(site, id);
        if (kind != null) kinds.put(id, kind);
      }
    return new ReceiptChoices(Choices.from(ids), rollbackIds, kinds, rollbackStoreProblem);
  }

  ReceiptChoices preferring(String id) {
    return new ReceiptChoices(all.preferring(id), rollbackIds, kinds, rollbackStoreProblem);
  }

  ReceiptChoices withKind(String id, String kind) {
    if (kind.equals(kinds.get(id))) return this;
    var changed = new HashMap<>(kinds);
    changed.put(id, kind);
    return new ReceiptChoices(all, rollbackIds, changed, rollbackStoreProblem);
  }

  boolean checkable(String id) {
    return ReceiptEligibility.checkReason(kinds.get(id)) == null;
  }

  Choices forRollback(String selected) {
    if (rollbackStoreProblem == null) return Choices.from(rollbackIds, all.preferred());
    // A failed scan may also have prevented discovery. Keep the existing choice visible until
    // a recorded store can establish what is eligible.
    var displayed = new ArrayList<>(all.ids());
    if (!selected.isBlank() && !displayed.contains(selected)) displayed.add(selected);
    return new Choices(displayed, null);
  }

  /// Keep rollback receipts visible so the form can explain why Check refuses them.
  Choices forCheck() {
    var ordered = new ArrayList<String>();
    var rollbacks = new ArrayList<String>();
    for (var id : all.ids()) (checkable(id) ? ordered : rollbacks).add(id);
    String preferred = all.preferred();
    if ((preferred == null || !checkable(preferred)) && !ordered.isEmpty())
      preferred = ordered.getFirst();
    ordered.addAll(rollbacks);
    return new Choices(ordered, preferred);
  }
}
