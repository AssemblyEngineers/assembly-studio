package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.AppliedLookup;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Failure;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Receipt;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Status;
import org.jspecify.annotations.Nullable;

/// Cross-receipt evidence is available only after every decoded entry has passed validation.
final class ReceiptStoreRelationships {
  private final List<ReceiptStoreEntry> entries;
  private final Map<String, String> activeRollbacks;

  private ReceiptStoreRelationships(
      List<ReceiptStoreEntry> entries, Map<String, String> activeRollbacks) {
    this.entries = entries;
    this.activeRollbacks = activeRollbacks;
  }

  static ReceiptStoreRelationships validate(NavigableMap<String, ReceiptStoreEntry> entries)
      throws Failure {
    var activeRollbacks = new HashMap<String, String>();
    for (var entry : entries.values()) {
      Receipt receipt = entry.receipt();
      if (!receipt.kind().equals("rollback")) continue;
      // The receipt schema requires rolls_back of a rollback.
      if (!receipt.state().equals("failed")
          && activeRollbacks.putIfAbsent(
                  Objects.requireNonNull(receipt.rollsBack()), receipt.state())
              != null) throw malformed("Multiple active rollbacks");
    }
    // The apply may still say done, but a claimed rolled-back state needs a completed rollback.
    for (var entry : entries.values()) {
      Receipt receipt = entry.receipt();
      if (receipt.state().equals("rolled_back")
          && !"done".equals(activeRollbacks.get(receipt.id())))
        throw malformed("Missing completed rollback");
    }
    return new ReceiptStoreRelationships(
        List.copyOf(entries.values()), Map.copyOf(activeRollbacks));
  }

  /// A world must prove the inverse before projecting a rollback onto a saved apply. Site
  /// inspection can still report the headers alone when a request exceeds the limit.
  ///
  /// @param mine the rollback's cells, or null when it sends no request or was not read
  /// @param theirs the Apply's cells when they were kept, or null to read them again, which refuses
  ///   a file that is no longer the one first read
  static void checkRollback(
      ReceiptStoreEntry rollback,
      @Nullable RecordedCells mine,
      @Nullable ReceiptStoreEntry target,
      @Nullable RecordedCells theirs)
      throws IOException, Failure {
    if (target == null || !namesEarlierApply(rollback.receipt(), target.receipt()))
      throw malformed("Invalid rollback relationship");
    if (rollback.receipt().tooLarge() != null || target.receipt().tooLarge() != null) {
      if (rollback.receipt().assembly() != null)
        throw new Failure(Status.REFUSED, "Cannot verify rollback against an oversized request");
      return;
    }
    var original = target.request();
    var reversal = rollback.request();
    if (original == null) {
      if (reversal != null || !rollback.left().isEmpty())
        throw malformed("Invalid rollback relationship");
      return;
    }
    if (theirs == null) theirs = original.recordedCells();
    var leftUnits = ReceiptStoreEntry.unitsLeft(rollback.left(), theirs);
    if (reversal == null) {
      if (leftUnits.cardinality() != original.units())
        throw malformed("Index-only rollback must leave every apply cell");
    } else if (!reversal.reverses(
        // A rollback's request keeps its cells unless it is too large, which returned above.
        Objects.requireNonNull(mine), original, theirs, leftUnits)) {
      throw malformed("Invalid rollback request");
    }
  }

  private static boolean namesEarlierApply(Receipt rollback, Receipt target) {
    return target.id().compareTo(rollback.id()) < 0
        && target.kind().equals("apply")
        && Set.of("done", "rolled_back").contains(target.state())
        && rollback.planId().equals(target.planId())
        && rollback.dimension().equals(target.dimension());
  }

  Receipt effectiveReceipt(Receipt receipt) {
    if (receipt.assembly() != null && "done".equals(activeRollbacks.get(receipt.id())))
      return receipt.reversed();
    return receipt;
  }

  List<ReceiptStoreEntry> entries() {
    return entries;
  }

  private record PlanKey(String id, boolean imported, String dimension) {}

  AppliedLookup appliedReceipt(ArtifactScope scope, String element) throws IOException, Failure {
    var world = scope.format();
    return appliedReceipt(
        scope,
        receipt ->
            world == null
                ? PlanInspection.changes(scope.root(), receipt.planId(), element)
                : PlanInspection.changes(world, element, receipt));
  }

  AppliedLookup appliedReceipt(
      ArtifactScope scope, Function<Receipt, Optional<PlanInspection.Changes>> readPlan)
      throws IOException, Failure {
    // Evidence is local to this lookup. Only the request check varies between stages.
    var changes = new HashMap<PlanKey, Optional<PlanInspection.Changes>>();
    var world = scope.format();
    // Receipt order is publication order. The latest candidate may make the outcome unknown.
    for (var entry : entries.reversed()) {
      Receipt receipt = entry.receipt();
      String rollback = activeRollbacks.get(receipt.id());
      if (!isApplyCandidate(receipt) || "done".equals(rollback)) continue;
      var key =
          new PlanKey(
              receipt.planId(),
              world != null && world.importedReceipt(receipt.id()),
              receipt.dimension());
      var checked = changes.computeIfAbsent(key, ignored -> readPlan.apply(receipt));
      if (checked.isEmpty() || entry.request() == null) return new AppliedLookup(null, false);
      var plan = checked.orElseThrow();
      if (world != null && !plan.matches(entry)) return new AppliedLookup(null, false);
      if (entry.request().changesElement(plan.positions())) {
        boolean known = receipt.state().equals("done") && !"prepared".equals(rollback);
        return new AppliedLookup(known ? receipt : null, known);
      }
    }
    return new AppliedLookup(null, true);
  }

  private static boolean isApplyCandidate(Receipt receipt) {
    return receipt.hasRequest()
        && receipt.kind().equals("apply")
        && (receipt.state().equals("done") || receipt.state().equals("prepared"));
  }

  private static Failure malformed(String reason) {
    return new Failure(Status.MALFORMED, reason);
  }
}
