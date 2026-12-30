package org.assemblyengine.studio.workspace.plan;

import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandFlowFacts;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.assemblyengine.studio.workspace.command.PlanDesignMatch;
import org.assemblyengine.studio.workspace.command.PlanHistory;
import org.assemblyengine.studio.workspace.command.PlanOutOfDate;
import org.assemblyengine.studio.workspace.command.PlanProvenance;
import org.assemblyengine.studio.workspace.command.SnapshotAge;
import org.assemblyengine.studio.workspace.command.StoredInputs;
import org.jspecify.annotations.Nullable;

/// One comparison of saved design evidence and the site's chosen world inputs.
public record PlanFreshness(
    CommandFlow.Facts facts,
    SiteArtifacts.Snapshot catalog,
    SiteState.@Nullable Planned confirmed,
    CommandFlow.Inputs used) {

  private static final String WORLD_INPUTS_MATCH =
      "The plan and site name the same world snapshot and block list.";
  static final String PLAN_IS_CURRENT = PlanDesignMatch.CONFIRMED.note() + " " + WORLD_INPUTS_MATCH;
  static final String PLAN_DATES_CURRENT = PlanDesignMatch.DATES.note() + " " + WORLD_INPUTS_MATCH;
  private static final String SITE_INPUTS_UNCERTAIN =
      "Studio can’t confirm both the world snapshot and the block list in use.";
  private static final String CHOOSE_SITE_INPUTS =
      SITE_INPUTS_UNCERTAIN
          + " Use "
          + Actions.get("engine.change-snapshot").name()
          + " and "
          + Actions.get("engine.change-block-list").name()
          + " to choose them.";
  private static final String TRUST_SITE_FOR_INPUTS =
      SITE_INPUTS_UNCERTAIN + " Trust this site so the engine can report them.";
  static final String SITE_INPUTS_UNKNOWN =
      PlanDesignMatch.CONFIRMED.note() + " " + CHOOSE_SITE_INPUTS;

  SiteArtifacts.@Nullable Plan plan(@Nullable String id) {
    for (var plan : catalog.plans()) if (plan.id().equals(id)) return plan;
    return null;
  }

  public @Nullable String planVersion(@Nullable String id) {
    var saved = plan(id);
    var inputs = saved == null ? null : saved.designInputs();
    return inputs == null ? null : inputs.manifestFingerprint();
  }

  /// An inspection that could not open the plan displays no manifest facts. The catalog can still
  /// compare the saved design inputs in that case, independently of the cell read.
  boolean matchesDisplayedVersion(String id, @Nullable String version) {
    return version == null || version.equals(planVersion(id));
  }

  PlanDesignMatch inspectedDesign(String id, @Nullable String version) {
    return matchesDisplayedVersion(id, version) ? facts.design(id) : PlanDesignMatch.UNKNOWN;
  }

  @Nullable PlanOutOfDate compare(@Nullable String id, boolean dirty) {
    if (id == null || facts.newestPlan() == null) return null;
    var saved = plan(id);
    return saved == null ? null : compareSavedPlan(saved, dirty);
  }

  /// Compares a plan from this catalog without looking it up again.
  @Nullable PlanOutOfDate compareSavedPlan(SiteArtifacts.Plan saved, boolean dirty) {
    var id = saved.id();
    var made =
        id.equals(facts.newestPlan())
            ? facts.planInputs()
            : CommandFlowFacts.lastMadeFrom(saved, confirmed);
    return compareInputs(made, designIssue(id, dirty));
  }

  /// The inspection supplies the inputs for its cells. Reuse the catalog's design comparison when
  /// it describes the same manifest.
  @Nullable PlanOutOfDate compareDisplayedPlan(PlanProvenance displayed, boolean dirty) {
    var id = displayed.id();
    boolean sameVersion = matchesDisplayedVersion(id, displayed.manifestFingerprint());
    return compareInputs(
        displayed.lastMadeFrom(confirmed), displayedDesignIssue(id, dirty, sameVersion));
  }

  private @Nullable PlanOutOfDate compareInputs(
      CommandFlow.Inputs made, @Nullable PlanOutOfDate issue) {
    if (!made.differFrom(used)) return issue;
    var before = snapshot(made.snapshot());
    var now = snapshot(used.snapshot());
    return PlanOutOfDate.of(
        issue,
        SnapshotAge.pickerNote(made, before, used, now),
        SnapshotAge.outOfDate(made, before, used, now));
  }

  @Nullable String currentPlan(boolean dirty) {
    return CommandFlow.current(facts, dirty, used) ? facts.newestPlan() : null;
  }

  /// An unconfirmed run can still give Studio the previous stage limit. Missing proof of its design
  /// bytes prevents reuse, but does not prevent a new, reviewed compile.
  public @Nullable String stagingPlan() {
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

  SiteState.@Nullable Planned exactConfirmation(CommandTarget target) {
    if (facts.design(target.id()) != PlanDesignMatch.CONFIRMED || !used.complete()) return null;
    var saved = CommandFlowFacts.confirmation(plan(target.id()), confirmed);
    if (saved == null
        || target.version() == null
        || !target.version().equals(saved.manifestFingerprint())) return null;
    return used.equals(new CommandFlow.Inputs(saved.snapshot(), saved.registry())) ? saved : null;
  }

  /// The current design can have a pending step while a saved plan is still open for review.
  public record CurrentDesignPlan(@Nullable String id, String text, @Nullable String nextAction) {}

  @Nullable CurrentDesignPlan currentDesign(
      boolean dirty, boolean trusted, @Nullable String pendingSolve) {
    if (pendingSolve != null) return new CurrentDesignPlan(null, pendingSolve, null);
    var current = currentPlan(dirty);
    if (current == null) return null;
    var reason = createRefusal(dirty, trusted);
    return new CurrentDesignPlan(
        current,
        reason == null ? designNote(current, dirty) : reason,
        current.equals(stagingPlan()) ? CommandFlow.STAGING : null);
  }

  CurrentDesignPlan nextDesignPlan(
      boolean dirty, @Nullable String blocked, @Nullable String action) {
    var newest = facts.newestPlan();
    var match = facts.design(newest);
    if (!dirty && match == PlanDesignMatch.CHECKING)
      return new CurrentDesignPlan(null, match.note(), null);
    if (blocked != null) return new CurrentDesignPlan(null, blocked, null);
    if (dirty) return new CurrentDesignPlan(null, "Save the design before creating a plan.", null);
    var note = newest == null ? "" : match.note() + " ";
    return new CurrentDesignPlan(null, note + nextStep(action), action);
  }

  static String nextStep(@Nullable String action) {
    if (CommandFlow.FETCH.equals(action)) return "Fetch a world snapshot and block list first.";
    if (CommandFlow.PLAN.equals(action)) return "Create a plan for the current design.";
    if (CommandFlow.NEW_DESIGN.equals(action)) return "Add a design file before creating a plan.";
    return "No plan is ready for the current design.";
  }

  public @Nullable String createRefusal(boolean dirty, boolean trusted) {
    var id = currentPlan(dirty);
    if (id == null) return null;
    var match = facts.design(id);
    return currentReason(match, facts.planInputs(), used, trusted);
  }

  /// An unknown site input leaves Studio unable to say what changed. With both site inputs known,
  /// missing provenance can be filled in by making a new plan.
  static @Nullable String currentReason(
      CommandFlow.Inputs made, CommandFlow.Inputs used, boolean trusted) {
    return currentReason(PlanDesignMatch.CONFIRMED, made, used, trusted);
  }

  private static @Nullable String currentReason(
      PlanDesignMatch match, CommandFlow.Inputs made, CommandFlow.Inputs used, boolean trusted) {
    if (!used.complete())
      return match.note() + " " + (trusted ? CHOOSE_SITE_INPUTS : TRUST_SITE_FOR_INPUTS);
    // The caller has ruled out known differences. Complete selectors are still needed on both
    // sides before Studio can say they match.
    return made.complete() ? match.note() + " " + WORLD_INPUTS_MATCH : null;
  }

  String reviewConfirmation(String id) {
    var saved = plan(id);
    return saved == null ? "" : SnapshotAge.reviewConfirmation(saved, confirmed, used);
  }

  PlanHistory.World planWorld(
      String id,
      @Nullable String version,
      PlanHistory.SnapshotTicks ticks,
      @Nullable String server) {
    var saved = plan(id);
    if (version == null || saved == null) return PlanHistory.World.UNKNOWN;
    var publication = PlanProvenance.fromCatalog(saved);
    if (!version.equals(publication.manifestFingerprint())) return PlanHistory.World.UNKNOWN;
    var recorded = publication.recorded();
    var world = ticks.planWorld(catalog, recorded, used, server);
    // This decision describes findings made against the manifest's original inputs, even when a
    // later confirmation used this plan ID for different inputs.
    return world.kind() == PlanHistory.World.Kind.CURRENT
            && (!used.equals(recorded)
                || CommandFlowFacts.acceptedSnapshot(facts.snapshots(), recorded.snapshot())
                    == null)
        ? PlanHistory.World.UNKNOWN
        : world;
  }

  /// The recorded date comes from the inspection on display. Freshness uses the latest confirmed
  /// inputs, so the preferred plan may be available to open instead of creating one.
  SnapshotSummary snapshotSummary(PlanProvenance displayed, boolean dirty) {
    var made = displayed.lastMadeFrom(confirmed);
    boolean changed = made.differFrom(used);
    boolean sameVersion = matchesDisplayedVersion(displayed.id(), displayed.manifestFingerprint());
    var issue = displayedDesignIssue(displayed.id(), dirty, sameVersion);
    var current = changed || issue != null ? currentPlan(dirty) : null;
    boolean offerCurrent = sameVersion && current != null && !current.equals(displayed.id());
    String text =
        (issue == null ? "" : issue.sentence() + " ")
            + SnapshotAge.planLine(
                snapshot(displayed.recorded().snapshot()),
                SnapshotAge.confirmation(displayed, confirmed, used),
                made,
                snapshot(made.snapshot()),
                used,
                snapshot(used.snapshot()),
                offerCurrent && current != null ? CommandDefaults.shortId(current) : null);
    return new SnapshotSummary(
        text.stripTrailing(),
        offerCurrent
            ? "go.newest-plan"
            : sameVersion && (changed || issue != null) ? CommandFlow.PLAN : null);
  }

  record SnapshotSummary(String text, @Nullable String action) {
    SnapshotSummary createBlocked(String reason) {
      return PlanSource.PLAN_NEEDS_ENGINE.equals(reason)
          ? new SnapshotSummary(text + " " + reason, "language.restart")
          : new SnapshotSummary(text, null);
    }
  }

  private @Nullable PlanOutOfDate designIssue(String id, boolean dirty) {
    if (dirty) return PlanOutOfDate.UNSAVED;
    return facts.newestPlan() == null ? null : facts.design(id).issue();
  }

  private @Nullable PlanOutOfDate displayedDesignIssue(
      String id, boolean dirty, boolean sameVersion) {
    return sameVersion || dirty ? designIssue(id, dirty) : PlanDesignMatch.UNKNOWN.issue();
  }

  private StoredInputs.@Nullable Stored snapshot(@Nullable String selector) {
    return CommandFlowFacts.acceptedSnapshot(facts.snapshots(), selector);
  }

  String designNote(String id, boolean dirty) {
    if (dirty) return PlanOutOfDate.UNSAVED.sentence();
    return facts.design(id).note();
  }

  /// The catalog can arrive before a replacement inspection. Its comparison belongs to the
  /// replacement, even if the displayed plan has the same ID.
  String inspectedDesignNote(String id, @Nullable String version, boolean dirty) {
    return dirty ? PlanOutOfDate.UNSAVED.sentence() : inspectedDesign(id, version).note();
  }
}
