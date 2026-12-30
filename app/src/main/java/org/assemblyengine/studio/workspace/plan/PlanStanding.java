package org.assemblyengine.studio.workspace.plan;

import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.assemblyengine.studio.workspace.command.PlanDesignMatch;
import org.assemblyengine.studio.workspace.command.PlanEvidence;
import org.assemblyengine.studio.workspace.command.PlanOutOfDate;
import org.assemblyengine.studio.workspace.command.PlanProvenance;
import org.assemblyengine.studio.workspace.engine.SiteInputs;
import org.assemblyengine.studio.workspace.site.PendingSolves;
import org.jspecify.annotations.Nullable;

/// Whether a saved plan is current with the design and the world data the site uses, and whether
/// Apply can take it. The Plan pane, the toolbar, the plan lead, Apply's review and the plan
/// workflow all ask, and each gets the same answer for the same moment.
///
/// It only answers. Every answer is read afresh from the published catalog, the site's inputs, the
/// engine's pending solves, the selection and the window's command availability, so it holds no
/// state of its own and a late catalog cannot leave a stale answer behind.
public final class PlanStanding {
  /// What the Plan pane has read of a plan, which decides Apply beyond what the catalog says.
  interface Evidence {
    /// A catalog plan, with the pane's evidence when the pane has read the same manifest.
    PlanUse catalogUse(@Nullable String id, @Nullable String version, boolean reading);

    /// Why Apply can't open for the plan the pane displays, or null.
    @Nullable String applyReason(String id, @Nullable String commandReason);

    /// Why Apply can't open for a catalog plan, or null.
    @Nullable String applyReason(PlanUse plan, @Nullable String commandReason);
  }

  /// What the window answers about its commands, since command availability is its job.
  public interface Commands {
    /// Why no plan can be made now, whatever the design, or null.
    @Nullable String planPreparationReason();

    /// The toolbar's next step, or null when it offers none.
    @Nullable String toolbarStep();

    /// Why the command `id` can't run now, or null.
    @Nullable String unavailableReason(String id);

    /// Why Apply can't run for any plan, or null.
    @Nullable String applyBlocked();
  }

  private final Path root;
  private final SavedArtifactCatalog saved;
  private final SiteInputs inputs;
  private final PendingSolves pendingSolves;
  private final BooleanSupplier designEdited;
  private final SavedArtifactSelection detail;
  private final BooleanSupplier readingPlan;
  private final Evidence evidence;
  private final Commands commands;

  /// @param root the site's folder, which a command target must name to be compared at all
  /// @param designEdited whether a design file has edits that are not saved
  /// @param detail the plan or receipt on show, whose inspection Apply keeps
  /// @param readingPlan whether the selected plan's files are being read now
  public PlanStanding(
      Path root,
      SavedArtifactCatalog saved,
      SiteInputs inputs,
      PendingSolves pendingSolves,
      BooleanSupplier designEdited,
      SavedArtifactSelection detail,
      BooleanSupplier readingPlan,
      Evidence evidence,
      Commands commands) {
    this.root = root;
    this.saved = saved;
    this.inputs = inputs;
    this.pendingSolves = pendingSolves;
    this.designEdited = designEdited;
    this.detail = detail;
    this.readingPlan = readingPlan;
    this.evidence = evidence;
    this.commands = commands;
  }

  /// The published catalog's plans, weighed against what the site uses now.
  public PlanFreshness freshness() {
    return saved.freshness(inputs.used());
  }

  /// Whether a design file has edits that are not saved, which every comparison with a plan weighs.
  boolean designEdited() {
    return designEdited.getAsBoolean();
  }

  /// What to solve before a plan can be made, or null when no solve is pending.
  @Nullable String solveStep() {
    return pendingSolves.any() ? pendingSolves.nextStep() : null;
  }

  /// The plan the summary shows when no plan has been chosen.
  @Nullable String summaryPlan() {
    return saved.summaryPlan(inputs.used(), designEdited());
  }

  /// Why the plan `id` is out of date, or null.
  @Nullable PlanOutOfDate outOfDate(String id) {
    return freshness().compare(id, designEdited());
  }

  /// Why the plan `plan` is out of date, as its row, summary and render say it, or an empty text.
  public String outOfDateSentence(String plan) {
    var outOfDate = outOfDate(plan);
    return outOfDate == null ? "" : outOfDate.sentence();
  }

  /// The newest saved plan, or null. It is the plan the header treats as current while the design
  /// is being checked, edited or planned, when no plan matches yet.
  @Nullable String newestPlanId() {
    return freshness().facts().newestPlan();
  }

  /// The plan the current design would apply, or the next step towards one.
  public PlanFreshness.CurrentDesignPlan currentDesignPlan() {
    var freshness = freshness();
    boolean dirty = designEdited();
    var current = freshness.currentDesign(dirty, inputs.trusted(), solveStep());
    if (current == null)
      return freshness.nextDesignPlan(
          dirty, commands.planPreparationReason(), commands.toolbarStep());
    if (freshness.facts().design(current.id()) != PlanDesignMatch.CONFIRMED) return current;
    var plan = catalogUse(freshness, current.id());
    return PlanEvidence.IN_WORLD.equals(evidence.applyReason(plan, null))
        ? new PlanFreshness.CurrentDesignPlan(
            current.id(), PlanEvidence.IN_WORLD + "\n" + current.text(), current.nextAction())
        : current;
  }

  /// A catalog plan with the pane's evidence. The selected plan counts as being read while its
  /// files are, so a decision waits for them.
  public PlanUse catalogUse(PlanFreshness freshness, @Nullable String id) {
    boolean reading =
        id != null
            && detail.subject() instanceof SavedArtifactSelection.Plan selected
            && id.equals(selected.id())
            && readingPlan.getAsBoolean();
    return evidence.catalogUse(id, freshness.planVersion(id), reading);
  }

  /// Whether the catalog describes an applicable plan for this row.
  public boolean applicable(String id) {
    return catalogApplyReason(freshness(), id, commands.applyBlocked()) == null;
  }

  /// Apply keeps the evidence of the displayed inspection through the handoff to exact review.
  public @Nullable String applyReason(String plan, @Nullable String commandReason) {
    return displayedPlan(plan) != null
        ? evidence.applyReason(plan, commandReason)
        : catalogApplyReason(freshness(), plan, commandReason);
  }

  public @Nullable String catalogApplyReason(
      PlanFreshness freshness, @Nullable String id, @Nullable String commandReason) {
    var plan = catalogUse(freshness, id);
    return plan.applyPreflight(evidence.applyReason(plan, commandReason), freshness.catalog());
  }

  /// What the Plan pane says of the inspection on show: its date, its receipt and whether the
  /// design has moved on.
  public PlanPane.Metadata metadata(PlanProvenance displayed) {
    return saved.metadata(displayed, inputs.used(), designEdited(), this::applicable);
  }

  public String confirmation(String plan) {
    return freshness().reviewConfirmation(plan);
  }

  public String confirmation(CommandTarget target) {
    var freshness = freshness();
    return matchesVersion(freshness, target) ? freshness.reviewConfirmation(target.id()) : "";
  }

  /// An Apply choice can name an inspected generation while the catalog already describes a
  /// replacement. Only give advice when the comparison belongs to the chosen plan.
  public String applyNotice(CommandTarget target) {
    var freshness = freshness();
    if (!matchesVersion(freshness, target)) return "";
    boolean dirty = designEdited();
    var issue = freshness.compare(target.id(), dirty);
    if (issue == null) return "";
    return joinNotes(issue.sentence(), applyNextStep(freshness, target.id(), dirty));
  }

  /// Two sentences of a notice, either of which may be empty.
  static String joinNotes(String first, String next) {
    if (first.isBlank()) return next;
    return next.isBlank() ? first : first + " " + next;
  }

  private boolean matchesVersion(PlanFreshness freshness, CommandTarget target) {
    if (!target.site().equals(root.toAbsolutePath().normalize())) return false;
    var plan = freshness.plan(target.id());
    return plan != null && !target.changed(PlanProvenance.fromCatalog(plan).manifestFingerprint());
  }

  private String applyNextStep(PlanFreshness freshness, String id, boolean dirty) {
    var solve = solveStep();
    if (solve != null) return solve;
    if (!dirty && freshness.facts().design(id) == PlanDesignMatch.CHECKING) return "";
    var current = freshness.currentPlan(dirty);
    if (current != null && !current.equals(id)) return "Show the current plan to review it.";
    var blocked = commands.unavailableReason(CommandFlow.PLAN);
    if (blocked == null) return "Create a plan for the current design.";
    return PlanSource.PLAN_NEEDS_ENGINE.equals(blocked) ? blocked : "";
  }

  /// Whether the Plan pane shows a plan, which the toolbar's Apply does not have to use.
  public boolean showsPlan() {
    return detail.displayedPlan() != null;
  }

  private @Nullable PlanProvenance displayedPlan(String id) {
    var displayed = detail.displayedPlan();
    return displayed != null && displayed.id().equals(id) ? displayed : null;
  }
}
