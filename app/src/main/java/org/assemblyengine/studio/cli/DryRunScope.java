package org.assemblyengine.studio.cli;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import org.assemblyengine.studio.artifacts.MutationArtifactInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.jspecify.annotations.Nullable;

/// What a passed dry run covered. The pinned engine rehearses only the first pending stage of a
/// staged plan and returns the unit count of the whole plan, and it does not report how many
/// positions it compared with the server. A plan's count is never said to be checked coverage.
public sealed interface DryRunScope {
  /// A plan with no stages.
  record Unstaged() implements DryRunScope {}

  /// A staged plan, its first pending stage counted from 0, and its stage count.
  record Staged(int pending, int stages) implements DryRunScope {}

  /// The site's records do not say whether the plan is staged or which stage is pending.
  record Unknown() implements DryRunScope {}

  String NOT_COMPARED = "The result doesn’t say how many positions were compared with the server.";

  /// The sentence a passed dry run is reported with, in every place it is reported.
  static String passed(long planCells, DryRunScope scope) {
    String cells = "The plan has " + planCells + (planCells == 1 ? " cell" : " cells") + ".";
    return switch (scope) {
      case Unstaged ignored -> "Dry run passed. " + cells + " Nothing changed. " + NOT_COMPARED;
      case Staged staged ->
          "Dry run passed for the first pending stage, stage "
              + StagePresentation.number(staged.pending())
              + " of "
              + staged.stages()
              + ". "
              + cells
              + " Nothing changed. "
              + NOT_COMPARED;
      case Unknown ignored ->
          "Dry run passed. "
              + cells
              + " Nothing changed. A staged plan is checked only for its first pending stage. "
              + "Studio couldn’t identify a stage for this run. "
              + NOT_COMPARED;
    };
  }

  /// Reads the plan and the receipt store of `site`. Not for the event thread.
  static DryRunScope of(@Nullable Path site, @Nullable String plan, String server) {
    return of(site, plan, server, null);
  }

  static DryRunScope of(
      @Nullable Path site, @Nullable String plan, String server, @Nullable WorldFormat world) {
    if (site == null || plan == null) return new Unknown();
    var metadata =
        (world == null
                ? MutationArtifactInspection.plan(site, plan)
                : MutationArtifactInspection.plan(world, plan))
            .metadata();
    if (metadata == null) return new Unknown();
    return of(
        metadata,
        plan,
        server,
        world == null
            ? ReceiptStoreInspection.inspect(site)
            : ReceiptStoreInspection.inspect(world));
  }

  public static DryRunScope of(
      MutationArtifactInspection.Plan metadata,
      String plan,
      String server,
      ReceiptStoreInspection.Result store) {
    if (!metadata.staged() || metadata.cells() == 0) return new Unstaged();
    if (store.status() != ReceiptStoreInspection.Status.ABSENT
        && store.status() != ReceiptStoreInspection.Status.RECORDED) return new Unknown();
    return stages(metadata, plan, server, store.receipts());
  }

  static DryRunScope stages(
      MutationArtifactInspection.Plan metadata,
      String plan,
      String server,
      List<ReceiptStoreInspection.Receipt> receipts) {
    int stages = metadata.stageUnits().size();
    var latest = new HashMap<Long, ReceiptStoreInspection.Receipt>();
    for (var receipt : receipts) {
      if (!receipt.kind().equals("apply")
          || !receipt.planId().equals(plan)
          || !receipt.server().equals(server)
          || receipt.stage().isEmpty()
          || receipt.stage().getAsLong() >= stages) continue;
      if (!receipt.dimension().equals(metadata.dimension())) return new Unknown();
      latest.merge(
          receipt.stage().getAsLong(), receipt, (a, b) -> a.id().compareTo(b.id()) > 0 ? a : b);
    }
    int applied = 0;
    var pending = 0L;
    for (var stage : latest.entrySet()) {
      if (stage.getValue().state().equals("done")) {
        applied++;
        pending = Math.max(pending, stage.getKey() + 1);
      }
    }
    return applied == pending && pending < stages
        ? new Staged((int) pending, stages)
        : new Unknown();
  }
}
