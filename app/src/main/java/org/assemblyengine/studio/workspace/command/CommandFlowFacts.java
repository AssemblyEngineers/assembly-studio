package org.assemblyengine.studio.workspace.command;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.settings.SiteState;

public final class CommandFlowFacts {
  private CommandFlowFacts() {}

  /// A local file is active only after the engine reports its selector.
  public static StoredInputs.Stored acceptedSnapshot(
      List<StoredInputs.Stored> files, String digest) {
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
      Path site, List<Path> designs, SiteArtifacts.Snapshot artifacts, SiteState.Planned confirmed)
      throws IOException {
    var stored = StoredInputs.list(site);
    var designMatches = PlanDesignMatches.read(site, designs, artifacts.plans(), confirmed);
    var plan = designMatches.preferred();
    return new CommandFlow.Facts(
        stored.snapshots().stream()
            .sorted(
                Comparator.comparing(StoredInputs.Stored::modified)
                    .reversed()
                    .thenComparing(StoredInputs.Stored::digest))
            .toList(),
        !stored.registries().isEmpty(),
        plan == null ? null : plan.id(),
        plan != null && plan.applied(),
        lastMadeFrom(plan, confirmed),
        designMatches.matches());
  }

  /// The confirmation for this generation, or null when the manifest has newer evidence.
  public static SiteState.Planned confirmation(
      SiteArtifacts.Plan plan, SiteState.Planned confirmed) {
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
      SiteArtifacts.Plan plan, SiteState.Planned confirmed) {
    return plan == null
        ? CommandFlow.Inputs.UNKNOWN
        : PlanProvenance.fromCatalog(plan).lastMadeFrom(confirmed);
  }
}
