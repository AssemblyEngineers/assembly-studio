package org.assemblyengine.studio.workspace;

import java.util.Objects;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.settings.SiteState;

/// Observations from one site refresh. The newest plan can be confirmed by a matching design
/// fingerprint. For an older one, prefer model identity over modification time when available.
record PlanFreshness(
    CommandFlow.Facts facts,
    SiteArtifacts.Snapshot catalog,
    SiteState.Planned confirmed,
    CommandFlow.Inputs used) {

  SiteArtifacts.Plan plan(String id) {
    for (var plan : catalog.plans()) if (plan.id().equals(id)) return plan;
    return null;
  }

  PlanOutOfDate compare(String id, boolean dirty) {
    if (id == null) return null;
    boolean newest = id.equals(facts.newestPlan());
    var made = newest ? facts.planInputs() : CommandFlowFacts.lastMadeFrom(plan(id), confirmed);
    boolean changed = dirty || designChanged(id, newest);
    if (!made.differFrom(used)) return changed ? PlanOutOfDate.DESIGN : null;
    var before = snapshot(made.snapshot());
    var now = snapshot(used.snapshot());
    return PlanOutOfDate.of(
        changed,
        made.otherSnapshot(used) ? "World snapshot changed" : "Block list changed",
        SnapshotAge.outOfDate(made, before, used, now),
        SnapshotAge.rowNote(made, before, used, now));
  }

  private boolean designChanged(String id, boolean newest) {
    boolean current = CommandFlow.designCurrent(facts, false);
    if (newest) return !current;
    // Saving an edit and undoing it advances the modification time without changing the design.
    var older = plan(id);
    if (older == null) return false;
    var latest = plan(facts.newestPlan());
    if (current && latest != null && latest.model() != null && older.model() != null) {
      return !older.model().equals(latest.model());
    }
    return older.modified().isBefore(facts.designTime());
  }

  private StoredInputs.Stored snapshot(String selector) {
    return CommandFlowFacts.acceptedSnapshot(facts.snapshots(), selector);
  }

  String designNote(String id, boolean dirty) {
    if (!Objects.equals(id, facts.newestPlan()))
      return "Studio hasn’t checked this plan against the current design.";
    if (dirty) return "The design has unsaved changes.";
    if (Boolean.TRUE.equals(facts.confirmedCurrent()))
      return "Matches the design from the last Create plan.";
    return CommandFlow.designCurrent(facts, false)
        ? "No newer design file found."
        : "This plan may not match the current design.";
  }
}
