package org.assemblyengine.studio.workspace.command;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.jspecify.annotations.Nullable;

/// Receipt evidence is specific to the world a plan targets. A server choice affects both the
/// history shown for a plan and which recovery command can be offered.
public final class PlanHistory {
  private PlanHistory() {}

  /// A failed tick read settles only the selector it tried. A different selection has pending
  /// evidence until its read finishes, so the Inspector can wait before calling it unknown.
  public record SnapshotTicks(
      Map<String, SiteArtifacts.SnapshotFacts> ticks, @Nullable String checked) {
    public static final SnapshotTicks EMPTY = new SnapshotTicks(Map.of(), null);

    public SnapshotTicks {
      ticks = Map.copyOf(ticks);
    }

    public boolean checked(String selector) {
      return selector.equals(checked) || ticks.containsKey(selector);
    }

    public SnapshotTicks withRead(String selector, SiteArtifacts.@Nullable SnapshotFacts facts) {
      if (facts == null) return new SnapshotTicks(ticks, selector);
      var read = new HashMap<>(ticks);
      read.put(selector, facts);
      return new SnapshotTicks(read, checked);
    }

    public World planWorld(
        SiteArtifacts.Snapshot catalog,
        CommandFlow.Inputs made,
        CommandFlow.Inputs used,
        @Nullable String server) {
      var selector = made.snapshot();
      return World.of(catalog, made, used, selector == null ? null : ticks.get(selector), server);
    }

    /// Null while the current snapshot is still being read.
    public @Nullable World siteWorld(
        SiteArtifacts.Snapshot catalog, CommandFlow.Inputs used, @Nullable String server) {
      if (used.snapshot() == null) return World.NO_SNAPSHOT;
      return checked(used.snapshot()) ? planWorld(catalog, used, used, server) : null;
    }
  }

  /// A receipt's kind in the name its command has in Studio. A kind Studio has no name for is shown
  /// as the engine wrote it.
  public static String kindName(String kind) {
    return switch (kind) {
      case "apply" -> "Apply";
      case "rollback" -> "Roll back";
      default -> kind;
    };
  }

  /// What is known of whether the world still holds a plan whose cells were all in place in the
  /// world snapshot it was made from. Each part comes from files that stay as they are, so the same
  /// site says the same after a restart: the snapshot the plan was made from, the one the site
  /// uses, the tick in that snapshot and the tick by which each receipt's run finished.
  ///
  /// @param receipt for [Kind#CHANGED], the receipt whose run changed the world after the snapshot
  public record World(Kind kind, SiteArtifacts.@Nullable Receipt receipt) {
    public enum Kind {
      /// The site uses the snapshot, and no run has written to the world since it was fetched.
      CURRENT,
      /// The site uses another world snapshot than the one the plan was made from.
      OTHER_SNAPSHOT,
      /// An Apply or a Roll back wrote to the world after the snapshot was fetched.
      CHANGED,
      /// Studio can't tell, as when the snapshot's file is gone.
      UNKNOWN,
      /// The site uses no world snapshot, as when the saved one was refused and none is chosen.
      NO_SNAPSHOT
    }

    public static final World UNKNOWN = new World(Kind.UNKNOWN, null);

    static final World NO_SNAPSHOT = new World(Kind.NO_SNAPSHOT, null);

    /// A refused selection leaves no chosen snapshot for the Inspector to assess.
    public static final String NO_SNAPSHOT_CHOSEN =
        "No world snapshot is chosen, so Studio can’t tell whether these cells are in place.";

    /// What the Inspector says, for [Kind#UNKNOWN], in place of the engine's word that an element's
    /// cells are already in place, as the Plan pane withholds "in world" then.
    public static final String UNREAD_SNAPSHOT =
        "Studio can’t read when the site’s world snapshot was fetched, so it can’t tell whether"
            + " these cells are in place now.";

    /// @param made what the plan was made from
    /// @param used what the site uses now
    /// @param snapshot the tick and dimension of the snapshot the plan was made from, or null when
    ///   they aren't known
    /// @param server the server Studio fetches the world from, or null when it names none
    static World of(
        SiteArtifacts.Snapshot catalog,
        CommandFlow.Inputs made,
        CommandFlow.Inputs used,
        SiteArtifacts.@Nullable SnapshotFacts snapshot,
        @Nullable String server) {
      if (made.snapshot() == null) return UNKNOWN;
      if (made.otherSnapshot(used)) return new World(Kind.OTHER_SNAPSHOT, null);
      if (snapshot == null) return UNKNOWN;
      long tick = snapshot.tick();
      SiteArtifacts.Receipt latest = null;
      for (var receipt : catalog.receipts())
        if (receipt.changedTick() != null
            && sameWorld(catalog, receipt, snapshot.dimension(), server)
            && receipt.changedTick() > tick
            // Only a receipt with a changed tick is ever kept.
            && (latest == null
                || receipt.changedTick() > Objects.requireNonNull(latest.changedTick())))
          latest = receipt;
      return latest == null ? new World(Kind.CURRENT, null) : new World(Kind.CHANGED, latest);
    }

    /// Whether the receipt's run wrote to the world the snapshot was read from: the same server and
    /// dimension. Ticks of other servers or dimensions can't be compared. What isn't known is
    /// counted, since a run wrongly counted only asks for a fetch, while one wrongly left out lets
    /// the plan say the world holds what it may not.
    ///
    /// @param server the server Studio fetches the world from, or null when it names none
    private static boolean sameWorld(
        SiteArtifacts.Snapshot catalog,
        SiteArtifacts.Receipt receipt,
        String dimension,
        @Nullable String server) {
      if (server != null && !receipt.server().isEmpty() && !receipt.server().equals(server))
        return false;
      // A receipt names its dimension only when it records no run; a run's is its plan's.
      var written = receipt.dimension();
      if (written == null)
        for (var plan : catalog.plans())
          if (plan.id().equals(receipt.planId())) written = plan.dimension();
      return written == null || dimension == null || written.equals(dimension);
    }

    /// Why the plan can no longer say its design is in the world, for [Kind#CHANGED].
    public String changed() {
      // of() gives a changed world its receipt, one with a changed tick.
      var receipt = Objects.requireNonNull(this.receipt);
      var name = kindName(receipt.kind()) + " " + CommandDefaults.shortId(receipt.id());
      return (Objects.requireNonNull(receipt.changedTick()) == Long.MAX_VALUE
              ? name + " hasn’t finished, so the world may have changed"
              : name + " changed the world")
          + " after this plan’s world snapshot was fetched. Fetch the world again to see what it"
          + " holds now.";
    }

    /// What the Inspector says, for [Kind#CHANGED], in place of the engine's word that an element's
    /// cells are already in place: that word was read from the site's world snapshot, which is
    /// older than the run.
    public String olderSnapshot() {
      var receipt = Objects.requireNonNull(this.receipt);
      var name = kindName(receipt.kind()) + " " + CommandDefaults.shortId(receipt.id());
      return Objects.requireNonNull(receipt.changedTick()) == Long.MAX_VALUE
          ? name
              + " hasn’t finished, so the world snapshot may be older than what it wrote. Studio"
              + " can’t tell whether these cells are in place now."
          : "The world snapshot is older than "
              + name
              + ", so Studio can’t tell whether these cells are in place now.";
    }
  }

  /// The id of the receipt of the Apply that holds a plan in the world on the server the catalog
  /// was read for, or null. It is the rule that makes [SiteArtifacts.Plan#applied] true, so the
  /// Plan pane and the toolbar, which reads that, agree.
  public static @Nullable String applyOf(SiteArtifacts.Snapshot catalog, String plan) {
    for (var saved : catalog.plans())
      if (saved.id().equals(plan))
        return SiteArtifacts.holdingApply(
            catalog.receipts(), plan, saved.stages(), catalog.server());
    return null;
  }

  /// What to know before applying a staged plan an earlier Apply stopped partway through on the
  /// server the catalog was read for, or null. Apply sends the stages that are not applied.
  public static @Nullable String stoppedPartway(SiteArtifacts.Snapshot catalog, String plan) {
    for (var saved : catalog.plans()) {
      if (!saved.id().equals(plan) || saved.applied() || saved.stages() == null) continue;
      int stages = saved.stages();
      int applied = SiteArtifacts.stagesApplied(catalog.receipts(), plan, stages, catalog.server());
      if (applied == 0 || stages == 0) return null;
      return "An earlier Apply stopped partway: "
          + applied
          + " of "
          + stages
          + " stages are applied"
          + (catalog.server() == null ? "" : " on " + catalog.server())
          + ". Apply sends the rest.";
    }
    return null;
  }

  /// The most recent completed rollback on this server, unless the plan is currently applied.
  public static SiteArtifacts.@Nullable Receipt rollbackOf(
      SiteArtifacts.Snapshot catalog, String plan) {
    for (var saved : catalog.plans()) if (saved.id().equals(plan) && saved.applied()) return null;
    SiteArtifacts.Receipt newest = null;
    for (var receipt : catalog.receipts())
      if (receipt.planId().equals(plan)
          && (catalog.server() == null || catalog.server().equals(receipt.server()))
          && receipt.kind().equals("rollback")
          && receipt.state().equals("done")
          && (newest == null || receipt.id().compareTo(newest.id()) > 0)) newest = receipt;
    return newest;
  }
}
