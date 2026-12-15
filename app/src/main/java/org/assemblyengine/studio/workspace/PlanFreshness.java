package org.assemblyengine.studio.workspace;

import java.util.Objects;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.settings.SiteState;

/// Observations from one site refresh. The newest plan can be confirmed by a matching design
/// fingerprint. For an older one, prefer model identity over modification time when available.
record PlanFreshness(
    CommandFlow.Facts facts,
    SiteArtifacts.Snapshot catalog,
    SiteState.Planned confirmed,
    CommandFlow.Inputs used) {

  static final String PLAN_IS_CURRENT =
      "The design, world snapshot and block list have not changed since the last plan.";
  private static final String DESIGN_IS_CURRENT = "The design has not changed since the last plan.";
  static final String SITE_INPUTS_UNKNOWN =
      DESIGN_IS_CURRENT
          + " Studio does not know which world snapshot and block list the site uses, so it"
          + " cannot tell whether they changed. Use "
          + Actions.get("engine.change-snapshot").name()
          + " and "
          + Actions.get("engine.change-block-list").name()
          + " to choose them.";
  private static final String SITE_INPUTS_NEED_TRUST =
      DESIGN_IS_CURRENT
          + " Studio does not know which world snapshot and block list the site uses, so it"
          + " cannot tell whether they changed. Trust this site so the engine can say.";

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

  String currentPlan(boolean dirty) {
    return CommandFlow.current(facts, dirty, used) ? facts.newestPlan() : null;
  }

  String createRefusal(boolean dirty, boolean trusted) {
    return currentPlan(dirty) == null ? null : currentReason(facts.planInputs(), used, trusted);
  }

  /// An unknown site input leaves Studio unable to say what changed. With both site inputs known,
  /// missing provenance can be filled in by making a new plan.
  static String currentReason(CommandFlow.Inputs made, CommandFlow.Inputs used, boolean trusted) {
    if (!used.complete()) return trusted ? SITE_INPUTS_UNKNOWN : SITE_INPUTS_NEED_TRUST;
    return made.complete() ? PLAN_IS_CURRENT : null;
  }

  String reviewConfirmation(String id) {
    var saved = plan(id);
    return saved == null ? "" : SnapshotAge.reviewConfirmation(saved, confirmed, used);
  }

  PlanHistory.World planWorld(String id, PlanHistory.SnapshotTicks ticks, String server) {
    var saved = plan(id);
    return saved == null
        ? PlanHistory.World.UNKNOWN
        : ticks.planWorld(catalog, CommandFlowFacts.lastMadeFrom(saved, confirmed), used, server);
  }

  /// The recorded date comes from the inspection on display. Freshness uses the latest confirmed
  /// inputs, so a newer plan of the same design and inputs may already cover the site's change.
  SnapshotSummary snapshotSummary(PlanProvenance displayed, boolean dirty) {
    var made = displayed.lastMadeFrom(confirmed);
    boolean changed = made.differFrom(used);
    var newest = changed ? currentPlan(dirty) : null;
    boolean covered = newest != null && !newest.equals(displayed.id());
    String text =
        PlanOutOfDate.summary(compare(displayed.id(), dirty), changed)
            + SnapshotAge.planLine(
                snapshot(displayed.recorded().snapshot()),
                SnapshotAge.confirmation(displayed, confirmed, used),
                made,
                snapshot(made.snapshot()),
                used,
                snapshot(used.snapshot()),
                covered ? CommandDefaults.shortId(newest) : null);
    return new SnapshotSummary(
        text, covered ? "go.newest-plan" : changed ? CommandFlow.PLAN : null);
  }

  record SnapshotSummary(String text, String action) {
    SnapshotSummary createBlocked(String reason) {
      return PlanSource.PLAN_NEEDS_ENGINE.equals(reason)
          ? new SnapshotSummary(text + " " + reason, "language.restart")
          : new SnapshotSummary(text, null);
    }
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
