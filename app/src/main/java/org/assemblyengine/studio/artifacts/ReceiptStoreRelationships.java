package org.assemblyengine.studio.artifacts;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.AppliedLookup;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Failure;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Receipt;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Status;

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
      String targetId = receipt.rollsBack();
      checkRollback(entry, entries.get(targetId));
      if (!receipt.state().equals("failed")
          && activeRollbacks.putIfAbsent(targetId, receipt.state()) != null)
        throw malformed("Multiple active rollbacks");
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

  private static void checkRollback(ReceiptStoreEntry rollback, ReceiptStoreEntry target)
      throws Failure {
    if (target == null || !namesEarlierApply(rollback.receipt(), target.receipt()))
      throw malformed("Invalid rollback relationship");
    var original = target.request();
    var reversal = rollback.request();
    if (original == null) {
      if (reversal != null || !rollback.left().isEmpty())
        throw malformed("Invalid rollback relationship");
      return;
    }
    var leftUnits = original.unitsLeft(rollback.left());
    if (reversal == null) {
      if (leftUnits.cardinality() != original.units().size())
        throw malformed("Index-only rollback must leave every apply cell");
    } else if (!reversal.reverses(original, leftUnits)) {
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

  List<ReceiptStoreEntry> entries() {
    return entries;
  }

  AppliedLookup appliedReceipt(Path site, String element) {
    var changes = new HashMap<String, Optional<Set<List<?>>>>();
    // Receipt order is publication order. The latest candidate may make the outcome unknown.
    for (var entry : entries.reversed()) {
      Receipt receipt = entry.receipt();
      String rollback = activeRollbacks.get(receipt.id());
      if (!isApplyCandidate(receipt) || "done".equals(rollback)) continue;
      var positions =
          changes.computeIfAbsent(
              receipt.planId(), plan -> PlanInspection.changedPositions(site, plan, element));
      if (positions.isEmpty()) return new AppliedLookup(null, false);
      if (entry.request().changesElement(positions.orElseThrow())) {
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
