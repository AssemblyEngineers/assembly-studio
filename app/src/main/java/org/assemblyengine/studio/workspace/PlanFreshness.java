package org.assemblyengine.studio.workspace;

import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.settings.SiteState;

/// One comparison of saved design evidence and the site's chosen world inputs.
record PlanFreshness(
    CommandFlow.Facts facts,
    SiteArtifacts.Snapshot catalog,
    SiteState.Planned confirmed,
    CommandFlow.Inputs used) {

  static final String PLAN_IS_CURRENT =
      "The saved design inputs, world snapshot and block list match the last Create plan.";
  static final String PLAN_DATES_CURRENT =
      "File dates show no saved design inputs newer than this plan."
          + " It uses the site's world snapshot and block list.";
  private static final String DESIGN_IS_CURRENT =
      "The saved design inputs match the last Create plan.";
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
    if (id == null || facts.newestPlan() == null) return null;
    var saved = plan(id);
    if (saved == null) return null;
    var made =
        id.equals(facts.newestPlan())
            ? facts.planInputs()
            : CommandFlowFacts.lastMadeFrom(saved, confirmed);
    var issue = designIssue(id, dirty);
    if (!made.differFrom(used)) return issue;
    var before = snapshot(made.snapshot());
    var now = snapshot(used.snapshot());
    return PlanOutOfDate.of(
        issue,
        made.otherSnapshot(used) ? "World snapshot changed" : "Block list changed",
        SnapshotAge.outOfDate(made, before, used, now),
        SnapshotAge.rowNote(made, before, used, now));
  }

  String currentPlan(boolean dirty) {
    return CommandFlow.current(facts, dirty, used) ? facts.newestPlan() : null;
  }

  /// An unconfirmed run can still give Studio the previous stage limit. Missing proof of its design
  /// bytes prevents reuse, but does not prevent a new, reviewed compile.
  String stagingPlan() {
    if (!used.complete()) return null;
    var id = facts.newestPlan();
    if (facts.design(id).current() && used.equals(facts.planInputs())) return id;
    if (confirmed == null || facts.design(confirmed.planId()) != PlanDesignMatch.UNCONFIRMED)
      return null;
    var run = CommandFlowFacts.confirmation(plan(confirmed.planId()), confirmed);
    return run != null && used.equals(new CommandFlow.Inputs(run.snapshot(), run.registry()))
        ? run.planId()
        : null;
  }

  boolean offersStaging(PlanProvenance displayed) {
    if (!displayed.id().equals(stagingPlan())) return false;
    var saved = plan(displayed.id());
    return displayed.manifestFingerprint() != null
        && saved != null
        && saved.designInputs() != null
        && displayed.manifestFingerprint().equals(saved.designInputs().manifestFingerprint());
  }

  SiteState.Planned exactConfirmation(CommandTarget target) {
    if (facts.design(target.id()) != PlanDesignMatch.CONFIRMED || confirmed == null) return null;
    var inputs = new CommandFlow.Inputs(confirmed.snapshot(), confirmed.registry());
    return inputs.complete()
            && inputs.equals(used)
            && target.id().equals(confirmed.planId())
            && target.version() != null
            && target.version().equals(confirmed.manifestFingerprint())
        ? confirmed
        : null;
  }

  /// The current design can have a pending step while a saved plan is still open for review.
  record CurrentDesignPlan(String id, String text, String nextAction) {}

  CurrentDesignPlan currentDesign(boolean dirty, boolean trusted, String pendingSolve) {
    if (pendingSolve != null) return new CurrentDesignPlan(null, pendingSolve, null);
    var current = currentPlan(dirty);
    if (current == null) return null;
    var reason = createRefusal(dirty, trusted);
    return new CurrentDesignPlan(
        current,
        reason == null ? designNote(current, dirty) : reason,
        current.equals(stagingPlan()) ? CommandFlow.STAGING : null);
  }

  CurrentDesignPlan nextDesignPlan(boolean dirty, String blocked, String action) {
    var newest = facts.newestPlan();
    var match = facts.design(newest);
    if (!dirty && match == PlanDesignMatch.CHECKING)
      return new CurrentDesignPlan(null, match.note(), null);
    if (blocked != null) return new CurrentDesignPlan(null, blocked, null);
    if (dirty) return new CurrentDesignPlan(null, "Save the design before creating a plan.", null);
    var note = newest == null ? "" : match.note() + " ";
    return new CurrentDesignPlan(null, note + nextStep(action), action);
  }

  private static String nextStep(String action) {
    if (CommandFlow.FETCH.equals(action)) return "Fetch a world snapshot and block list first.";
    if (CommandFlow.PLAN.equals(action)) return "Create a plan for the current design.";
    if (CommandFlow.NEW_DESIGN.equals(action)) return "Add a design file before creating a plan.";
    return "No plan is ready for the current design.";
  }

  String createRefusal(boolean dirty, boolean trusted) {
    var id = currentPlan(dirty);
    if (id == null) return null;
    var match = facts.design(id);
    if (match == PlanDesignMatch.CONFIRMED) return currentReason(facts.planInputs(), used, trusted);
    if (!used.complete()) {
      var reason = trusted ? SITE_INPUTS_UNKNOWN : SITE_INPUTS_NEED_TRUST;
      return match.note() + reason.substring(DESIGN_IS_CURRENT.length());
    }
    if (!facts.planInputs().complete()) return null;
    return match == PlanDesignMatch.DATES
        ? PLAN_DATES_CURRENT
        : match.note() + " It uses the site's world snapshot and block list.";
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
    var issue = designIssue(displayed.id(), dirty);
    var newest = changed || issue != null ? currentPlan(dirty) : null;
    boolean covered = newest != null && !newest.equals(displayed.id());
    String text =
        (issue == null ? "" : issue.sentence() + " ")
            + SnapshotAge.planLine(
                snapshot(displayed.recorded().snapshot()),
                SnapshotAge.confirmation(displayed, confirmed, used),
                made,
                snapshot(made.snapshot()),
                used,
                snapshot(used.snapshot()),
                covered ? CommandDefaults.shortId(newest) : null);
    return new SnapshotSummary(
        text.stripTrailing(),
        covered ? "go.newest-plan" : changed || issue != null ? CommandFlow.PLAN : null);
  }

  record SnapshotSummary(String text, String action) {
    SnapshotSummary createBlocked(String reason) {
      return PlanSource.PLAN_NEEDS_ENGINE.equals(reason)
          ? new SnapshotSummary(text + " " + reason, "language.restart")
          : new SnapshotSummary(text, null);
    }
  }

  private PlanOutOfDate designIssue(String id, boolean dirty) {
    if (dirty) return PlanOutOfDate.DESIGN;
    return facts.newestPlan() == null ? null : facts.design(id).issue();
  }

  private StoredInputs.Stored snapshot(String selector) {
    return CommandFlowFacts.acceptedSnapshot(facts.snapshots(), selector);
  }

  String designNote(String id, boolean dirty) {
    if (dirty) return "The design has unsaved changes.";
    return facts.design(id).note();
  }
}
