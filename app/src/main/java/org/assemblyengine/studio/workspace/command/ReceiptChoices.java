package org.assemblyengine.studio.workspace.command;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.ReceiptInspection.RecordedStatus;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.assemblyengine.studio.workspace.command.CommandDefaults.Choices;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// Check uses the recorded kind and state of one receipt. Roll back also needs its relationships to
/// the whole store, which may be unknown even when a selected receipt is readable.
public record ReceiptChoices(
    Choices all,
    List<String> rollbackIds,
    Map<String, RecordedStatus> statuses,
    @Nullable String rollbackStoreProblem) {
  public ReceiptChoices {
    rollbackIds = List.copyOf(rollbackIds);
    statuses = Map.copyOf(statuses);
  }

  ReceiptChoices(Choices all, List<String> rollbackIds, Map<String, RecordedStatus> statuses) {
    this(all, rollbackIds, statuses, null);
  }

  static ReceiptChoices read(
      SiteScope scope,
      List<String> ids,
      List<String> rollbackIds,
      boolean check,
      ReceiptStoreInspection.@Nullable Result store) {
    var statuses = new HashMap<String, RecordedStatus>();
    if (check && scope.world() != null) {
      if (store != null)
        for (var receipt : store.receipts())
          statuses.put(receipt.id(), new RecordedStatus(receipt.kind(), receipt.state()));
      for (var id : ids) statuses.putIfAbsent(id, new RecordedStatus("apply", "unavailable"));
    } else if (check) {
      for (var id : ids) {
        var status = ReceiptInspection.recordedStatus(scope.root(), id);
        if (status != null) statuses.put(id, status);
      }
    }
    return new ReceiptChoices(
        Choices.from(ids),
        rollbackIds,
        statuses,
        store == null ? null : store.rollbackStoreProblem());
  }

  ReceiptChoices preferring(@Nullable String id) {
    return new ReceiptChoices(all.preferring(id), rollbackIds, statuses, rollbackStoreProblem);
  }

  ReceiptChoices withStatus(String id, RecordedStatus status) {
    if (status.equals(statuses.get(id))) return this;
    var changed = new HashMap<>(statuses);
    changed.put(id, status);
    return new ReceiptChoices(all, rollbackIds, changed, rollbackStoreProblem);
  }

  public @Nullable String checkRefusal(@Nullable String id) {
    return id == null ? null : ReceiptEligibility.checkReason(statuses.get(id));
  }

  public Choices forRollback(String selected) {
    if (rollbackStoreProblem == null) return Choices.from(rollbackIds, all.preferred());
    // A failed scan may also have prevented discovery. Keep the existing choice visible until
    // a recorded store can establish what is eligible.
    var displayed = new ArrayList<>(all.ids());
    if (!selected.isBlank() && !displayed.contains(selected)) displayed.add(selected);
    return new Choices(displayed, null);
  }

  /// Offer other choices first when opening without a target. Keep every saved receipt visible,
  /// including a current selection that now has a refusal.
  public Choices forCheck() {
    var candidates = new ArrayList<String>();
    var refused = new ArrayList<String>();
    for (var id : all.ids()) (checkRefusal(id) == null ? candidates : refused).add(id);
    String preferred = all.preferred();
    if ((preferred == null || checkRefusal(preferred) != null) && !candidates.isEmpty())
      preferred = candidates.getFirst();
    candidates.addAll(refused);
    return new Choices(candidates, preferred);
  }
}
