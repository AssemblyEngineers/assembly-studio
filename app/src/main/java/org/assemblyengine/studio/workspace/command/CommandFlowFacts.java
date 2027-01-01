package org.assemblyengine.studio.workspace.command;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import org.assemblyengine.studio.artifacts.AppliedWorld;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

public final class CommandFlowFacts {
  private CommandFlowFacts() {}

  /// A local file is active only after the engine reports its selector.
  public static StoredInputs.@Nullable Stored acceptedSnapshot(
      List<StoredInputs.Stored> files, @Nullable String digest) {
    if (digest == null) return null;
    StoredInputs.Stored tile = null;
    for (var file : files) {
      if (!file.digest().equals(digest)) continue;
      if (file.kind().equals("manifest")) return file;
      tile = file;
    }
    return tile;
  }

  static CommandFlow.Facts read(
      Path site,
      List<Path> designs,
      SiteArtifacts.Snapshot artifacts,
      SiteState.@Nullable Planned confirmed)
      throws IOException {
    return read(SiteScope.legacy(site), designs, artifacts, confirmed);
  }

  static CommandFlow.Facts read(
      SiteScope scope,
      List<Path> designs,
      SiteArtifacts.Snapshot artifacts,
      SiteState.@Nullable Planned confirmed)
      throws IOException {
    var stored = StoredInputs.list(scope);
    var designMatches =
        scope.world() == null
            ? PlanDesignMatches.read(scope.root(), designs, artifacts.plans(), confirmed)
            : PlanDesignMatches.readWorld(scope, artifacts.plans(), confirmed);
    var plan = designMatches.preferred();
    var snapshots =
        stored.snapshots().stream()
            .sorted(
                Comparator.comparing(StoredInputs.Stored::modified)
                    .reversed()
                    .thenComparing(StoredInputs.Stored::digest))
            .toList();
    var madeFrom = lastMadeFrom(plan, confirmed);
    boolean applied = plan != null && plan.applied();
    var facts =
        new CommandFlow.Facts(
            snapshots,
            !stored.registries().isEmpty(),
            plan == null ? null : plan.id(),
            applied,
            madeFrom,
            designMatches.matches());
    if (plan == null || !applied || facts.design(plan.id()) != PlanDesignMatch.CONFIRMED)
      return facts;
    return facts.withBuiltSnapshot(
        built(scope, artifacts, plan.id(), madeFrom.snapshot(), snapshots));
  }

  /// The newest fetched snapshot when it holds the plan and no other change, or null. Only that one
  /// is read, since it is the one the fetch after an apply saves.
  private static @Nullable String built(
      SiteScope scope,
      SiteArtifacts.Snapshot artifacts,
      String planId,
      @Nullable String before,
      List<StoredInputs.Stored> snapshots) {
    var newest = snapshots.stream().filter(file -> !file.partOfFetch()).findFirst().orElse(null);
    if (newest == null) return null;
    var world = scope.world();
    boolean holds =
        world == null
            ? AppliedWorld.holds(scope.root(), planId, before, newest.digest())
            : AppliedWorld.holds(world, artifacts, planId, before, newest.digest());
    return holds ? newest.digest() : null;
  }

  /// The confirmation for this generation, or null when the manifest has newer evidence.
  public static SiteState.@Nullable Planned confirmation(
      SiteArtifacts.@Nullable Plan plan, SiteState.@Nullable Planned confirmed) {
    return plan == null ? null : PlanProvenance.fromCatalog(plan).confirmation(confirmed);
  }

  /// The world snapshot and block list Create plan last gave this plan for, which decide whether
  /// the plan is out of date and whether Create plan has anything to do. They are not what the plan
  /// is shown to have been made from: that is the manifest's own record, here and in the Apply
  /// review alike, with the confirmation said beside it ([SnapshotAge#confirmation]).
  ///
  /// Create plan can return a plan the site already has, whose files the engine then leaves alone,
  /// so the manifest names the snapshot of the first run. The plan's id does not cover that record
  /// and Apply checks every cell against the world itself, so the same plan is as good for the
  /// later snapshot. When Studio ran Create plan and got this plan, what that run named is the
  /// later word.
  public static CommandFlow.Inputs lastMadeFrom(
      SiteArtifacts.@Nullable Plan plan, SiteState.@Nullable Planned confirmed) {
    return plan == null
        ? CommandFlow.Inputs.UNKNOWN
        : PlanProvenance.fromCatalog(plan).lastMadeFrom(confirmed);
  }
}
