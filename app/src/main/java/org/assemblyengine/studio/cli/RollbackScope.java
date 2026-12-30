package org.assemblyengine.studio.cli;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Function;
import org.assemblyengine.studio.artifacts.MutationArtifactInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.jspecify.annotations.Nullable;

/// The receipts a rollback reverses, as the site's records give them, so that a review states the
/// scope it is confirmed for. A staged rollback reverses every done stage of the receipt's plan
/// that was sent to the receipt's server, last first, as `Rollbacker.doneStages` selects them in
/// the engine. One receipt's count never stands for that whole set.
///
/// @param stages the receipts in the order the engine reverses them
/// @param complete whether every stage below the last one reversed is accounted for by a receipt of
///   the plan on the same server, so the set is the whole chain the engine will reverse
public record RollbackScope(List<Stage> stages, boolean complete) {
  public RollbackScope {
    stages = List.copyOf(stages);
  }

  /// One receipt to reverse. The stage is the engine's, counted from 0.
  ///
  /// @param tooLarge whether the cells are unknown because the record is too large to read
  public record Stage(String receipt, OptionalLong stage, OptionalLong cells, boolean tooLarge) {
    public Stage(String receipt, OptionalLong stage, OptionalLong cells) {
      this(receipt, stage, cells, false);
    }

    /// The stage as a builder counts it, from 1.
    public String label() {
      return stage.isPresent()
          ? "Stage " + StagePresentation.number(stage.getAsLong())
          : "Unstaged";
    }
  }

  /// Total cells across every stage, empty when any count is unknown or the set is incomplete.
  public OptionalLong total() {
    if (!complete || stages.isEmpty()) return OptionalLong.empty();
    long sum = 0;
    for (var stage : stages) {
      if (stage.cells().isEmpty()) return OptionalLong.empty();
      sum += stage.cells().getAsLong();
    }
    return OptionalLong.of(sum);
  }

  /// The scope of a single-receipt rollback.
  public static RollbackScope single(String receipt, MutationArtifactInspection.Receipt metadata) {
    return new RollbackScope(List.of(new Stage(receipt, metadata.stage(), metadata.cells())), true);
  }

  static boolean hasLaterStage(
      MutationArtifactInspection.Receipt selected, ReceiptStoreInspection.Result store) {
    return selected.stage().isPresent()
        && store.stagedCandidates(selected.planId()).stream()
            .anyMatch(receipt ->
                receipt.server().equals(selected.originalServer())
                    && receipt.stage().orElseThrow() > selected.stage().orElseThrow());
  }

  /// The scope of `rollback --stage` for the named apply receipt.
  public static RollbackScope staged(
      Path site,
      String receipt,
      MutationArtifactInspection.Receipt metadata,
      ReceiptStoreInspection.Result store) {
    return staged(site, receipt, metadata, store, null);
  }

  static RollbackScope staged(
      Path site,
      String receipt,
      MutationArtifactInspection.Receipt metadata,
      ReceiptStoreInspection.Result store,
      @Nullable WorldFormat world) {
    return staged(
        receipt,
        metadata,
        store.receipts(),
        id -> {
          var earlier =
              (world == null
                      ? MutationArtifactInspection.receipt(site, id)
                      : MutationArtifactInspection.receipt(world, id))
                  .metadata();
          return earlier != null ? earlier.cells() : OptionalLong.empty();
        });
  }

  static RollbackScope staged(
      String receipt,
      MutationArtifactInspection.Receipt metadata,
      List<ReceiptStoreInspection.Receipt> receipts,
      Function<String, OptionalLong> cells) {
    var ofPlan = planStages(receipts, receipt, metadata);
    var done =
        ofPlan.stream()
            .filter(r -> r.state().equals("done"))
            .sorted(
                Comparator.comparingLong(
                        (ReceiptStoreInspection.Receipt r) -> r.stage().orElseThrow())
                    .reversed())
            .toList();
    var reversals = completedReversals(receipts);
    long last = done.isEmpty() ? -1 : done.getFirst().stage().orElseThrow();
    var settled = settledStages(ofPlan, last);
    var stages = new ArrayList<Stage>();
    var active = new HashSet<Long>();
    boolean complete = !done.isEmpty();
    for (var r : done) {
      stages.add(new Stage(r.id(), r.stage(), cells.apply(r.id()), r.tooLarge() != null));
      if (!active.add(r.stage().orElseThrow())
          || !r.dimension().equals(metadata.dimension())
          || reversals.contains(r.id())) complete = false;
    }
    // Every stage through the last active one needs a record, including stages already reversed.
    return new RollbackScope(stages, complete && settled.size() - 1L == last);
  }

  private static List<ReceiptStoreInspection.Receipt> planStages(
      List<ReceiptStoreInspection.Receipt> receipts,
      String receipt,
      MutationArtifactInspection.Receipt metadata) {
    String server =
        receipts.stream()
            .filter(r -> r.id().equals(receipt))
            .map(ReceiptStoreInspection.Receipt::server)
            .findFirst()
            .orElse(metadata.originalServer());
    return receipts.stream()
        .filter(r ->
            r.kind().equals("apply")
                && r.planId().equals(metadata.planId())
                && r.server().equals(server)
                && r.stage().isPresent())
        .toList();
  }

  private static Set<String> completedReversals(List<ReceiptStoreInspection.Receipt> receipts) {
    var reversals = new HashSet<String>();
    for (var r : receipts)
      if (r.kind().equals("rollback") && r.state().equals("done")) reversals.add(r.rollsBack());
    return reversals;
  }

  private static Set<Long> settledStages(List<ReceiptStoreInspection.Receipt> ofPlan, long last) {
    var settled = new HashSet<Long>();
    for (var r : ofPlan) {
      long stage = r.stage().orElseThrow();
      if (stage <= last && (r.state().equals("done") || r.state().equals("rolled_back")))
        settled.add(stage);
    }
    return settled;
  }
}
