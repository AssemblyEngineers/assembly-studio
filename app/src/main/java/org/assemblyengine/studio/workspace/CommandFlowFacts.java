package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.settings.SiteState;

final class CommandFlowFacts {
  private CommandFlowFacts() {}

  /// A local file is active only after the engine reports its selector.
  static StoredInputs.Stored acceptedSnapshot(List<StoredInputs.Stored> files, String digest) {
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
    Instant designTime = Instant.MIN;
    for (Path design : designs) {
      Path file = design.isAbsolute() ? design : site.resolve(design);
      if (Files.isRegularFile(file)) {
        Instant modified = Files.getLastModifiedTime(file).toInstant();
        if (modified.isAfter(designTime)) designTime = modified;
      }
    }
    boolean matches = false;
    if (confirmed != null) {
      try {
        matches = confirmed.designFingerprint().equals(DesignFingerprint.read(site, designs));
      } catch (IOException | SecurityException unreadable) {
        // Never keep an unreadable or deleted design marked current.
      }
    }
    var plan = artifacts.plans().isEmpty() ? null : artifacts.plans().getFirst();
    if (matches) {
      plan =
          artifacts.plans().stream()
              .filter(candidate -> candidate.id().equals(confirmed.planId()))
              .findFirst()
              .orElse(plan);
    }
    String id = plan == null ? null : plan.id();
    Boolean confirmedCurrent = confirmed != null && confirmed.planId().equals(id) ? matches : null;
    boolean applied = plan != null && plan.applied();
    return new CommandFlow.Facts(
        stored.snapshots().stream()
            .sorted(
                java.util.Comparator.comparing(StoredInputs.Stored::modified)
                    .reversed()
                    .thenComparing(StoredInputs.Stored::digest))
            .toList(),
        !stored.registries().isEmpty(),
        plan == null ? null : plan.id(),
        plan == null ? Instant.MIN : plan.modified(),
        designTime,
        applied,
        confirmedCurrent,
        lastMadeFrom(plan, confirmed));
  }

  /// The confirmation that says something of `plan`, or null: Studio ran Create plan and got this
  /// plan, and the manifest has not been written since. A manifest newer than the confirmation was
  /// written by a later run, so what it records is the later word and the confirmation is passed
  /// over.
  static SiteState.Planned confirmation(SiteArtifacts.Plan plan, SiteState.Planned confirmed) {
    if (plan == null || confirmed == null || !confirmed.planId().equals(plan.id())) return null;
    return plan.modified() != null && plan.modified().toEpochMilli() > confirmed.createdAt()
        ? null
        : confirmed;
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
  static CommandFlow.Inputs lastMadeFrom(SiteArtifacts.Plan plan, SiteState.Planned confirmed) {
    if (plan == null) return CommandFlow.Inputs.UNKNOWN;
    var later = confirmation(plan, confirmed);
    return new CommandFlow.Inputs(
        later != null && later.snapshot() != null ? later.snapshot() : plan.snapshot(),
        later != null && later.registry() != null ? later.registry() : plan.registry());
  }
}
