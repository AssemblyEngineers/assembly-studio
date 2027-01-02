package org.assemblyengine.studio.workspace.plan;

import java.util.function.Supplier;
import org.assemblyengine.studio.ui.RenderPanel;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.PlanDesignMatch;
import org.assemblyengine.studio.workspace.preview.PreviewData;
import org.jspecify.annotations.Nullable;

/// What the plan summary, the preview's slice, the saved renders and the Plan pane's lead say about
/// a plan the design or the world data has moved past, and the step each offers.
///
/// Each notice is said afresh from [PlanStanding] whenever the window asks, since a fetch, an edit
/// or a solve moves the site on while the plan stays on show. A step a notice offers is left out
/// while the window would refuse it, so no notice offers a button that only explains itself.
public final class PlanNotices {
  /// What the window answers about its commands, which decides the step a notice offers.
  public interface Commands {
    /// Why the command `id` can't run now, or null.
    @Nullable String unavailableReason(String id);

    /// Whether `id` is the toolbar's step now.
    boolean primaryCommand(String id);

    /// The toolbar's next step, or null when it offers none.
    @Nullable String toolbarStep();

    /// What has to happen before a new plan: deciding what is open in Review, or solving what needs
    /// a solve. Null when neither waits.
    @Nullable PlanStep stepBeforePlan();
  }

  private static final String APPLY_OPENS_REVIEW = "Apply opens a review for this saved plan.";

  private final boolean demo;
  private final PlanStanding standing;
  private final SavedPlanDisplay display;
  private final PlanPane pane;
  private final PreviewData preview;
  private final SliceState sliceState;
  private final RenderPanel renders;
  private final Supplier<@Nullable String> server;
  private final Commands commands;

  /// Shows on the preview's slice what the plan it draws says, and the step it offers.
  @FunctionalInterface
  public interface SliceState {
    void show(String summary, String detail, View3dPane.SliceNotice remedy);
  }

  /// @param demo whether the site is the demo, which makes no plans and so offers no step
  /// @param display the plan whose inspection the summary describes
  /// @param preview the plan whose cells the slice shows, which can differ from the one on display
  /// @param sliceState shows the plan's state on the preview's slice
  /// @param renders the preview's saved renders
  /// @param server the server the site remembers, which the lead names as Apply's destination
  public PlanNotices(
      boolean demo,
      PlanStanding standing,
      SavedPlanDisplay display,
      PlanPane pane,
      PreviewData preview,
      SliceState sliceState,
      RenderPanel renders,
      Supplier<@Nullable String> server,
      Commands commands) {
    this.demo = demo;
    this.standing = standing;
    this.display = display;
    this.pane = pane;
    this.preview = preview;
    this.sliceState = sliceState;
    this.renders = renders;
    this.server = server;
    this.commands = commands;
  }

  /// Says in the plan summary which snapshot the plan was made from, and that the site uses another
  /// snapshot or block list now when it does.
  public void snapshot() {
    var freshness = standing.freshness();
    boolean dirty = standing.designEdited();
    // Selecting another plan requests a read. The summary still belongs to the inspection on view.
    var recorded = display.displayed();
    if (recorded == null) return;
    var summary = freshness.snapshotSummary(recorded, dirty);
    pane.stagingPlan(freshness.offersStaging(recorded) ? recorded.id() : null);
    var solve = standing.solveStep();
    if (solve != null) {
      summary =
          new PlanFreshness.SnapshotSummary(PlanStanding.joinNotes(summary.text(), solve), null);
    }
    var match = freshness.inspectedDesign(recorded.id(), recorded.manifestFingerprint());
    if ((match == PlanDesignMatch.CHANGED || match == PlanDesignMatch.UNCONFIRMED)
        && standing.applicable(recorded.id())) {
      summary =
          new PlanFreshness.SnapshotSummary(
              PlanStanding.joinNotes(summary.text(), APPLY_OPENS_REVIEW), summary.action());
    }
    publishSnapshot(summary);
  }

  /// Says on the slice when the plan whose cells it shows is out of date. A missing or empty cell
  /// set is the first thing to explain, so freshness then stays in the details.
  public void slice() {
    var displayed = preview.displayedPlan();
    if (displayed == null) {
      sliceState.show("", "", View3dPane.SliceNotice.DETAILS);
      return;
    }
    var outOfDate = standing.freshness().compareDisplayedPlan(displayed, standing.designEdited());
    boolean changedPlan = outOfDate != null;
    var summary = preview.summary();
    var detail = preview.details();
    if (outOfDate != null) {
      if (preview.planReason().isEmpty())
        summary = CommandDefaults.shortId(displayed.id()) + " · " + outOfDate.brief();
      detail += "\n" + outOfDate.sentence();
    }
    boolean offerPlan = changedPlan && !demo && commands.primaryCommand("plan.again");
    sliceState.show(
        summary,
        detail,
        offerPlan ? View3dPane.SliceNotice.PLAN_AGAIN : View3dPane.SliceNotice.DETAILS);
  }

  /// Says beside the saved renders when their plan is out of date, and what stands in the way of
  /// making it again.
  public void render() {
    var id = renders.selectedPlanId();
    String changed = null;
    if (id != null && !demo) {
      var outOfDate = standing.outOfDate(id);
      changed = outOfDate == null ? null : outOfDate.sentence();
    }
    var solve = changed == null ? null : standing.solveStep();
    var wait =
        changed == null ? null : solve != null ? solve : commands.unavailableReason("plan.again");
    if (changed != null && solve != null) changed = PlanStanding.joinNotes(changed, solve);
    renders.planOutOfDate(changed, wait);
  }

  /// The Plan pane leads with the current design: what its next plan would change, where Apply
  /// would send it, and the step that moves it on.
  public void lead() {
    if (demo) {
      pane.lead(PlanLead.State.NONE);
      return;
    }
    var current = standing.currentDesignPlan();
    var toolbar = commands.toolbarStep();
    // A plan of the site settings alone can match them, but there is nothing in it to stage or
    // apply until the site has a design file.
    if (CommandFlow.NEW_DESIGN.equals(toolbar))
      current =
          new PlanFreshness.CurrentDesignPlan(
              current.id(), PlanFreshness.nextStep(toolbar), toolbar);
    var before = commands.stepBeforePlan();
    var step = before != null ? before.action() : current.nextAction();
    if (step == null) step = toolbar;
    var state = leadState(current, server.get(), step, standing.newestPlanId());
    // Once something else has to happen first, or the design has moved on, an applied plan has
    // nothing left to do here.
    boolean movedOn =
        (before != null || CommandFlow.PLAN.equals(step)) && standing.freshness().facts().applied();
    var said = before == null ? null : before.sentence();
    pane.lead(
        new PlanLead.State(
            said != null ? said : state.sentence(),
            state.server(),
            state.step(),
            state.currentId(),
            before == null ? null : before.label(),
            movedOn));
  }

  /// The header state. With no plan matching the design yet (it is edited, being checked, has newer
  /// files or awaits a solve), the newest plan stands as the current one, so an older plan chosen
  /// in History still reads as earlier.
  static PlanLead.State leadState(
      PlanFreshness.CurrentDesignPlan current,
      @Nullable String server,
      @Nullable String step,
      @Nullable String newestPlan) {
    var currentId = current.id() != null ? current.id() : newestPlan;
    return new PlanLead.State(current.text(), server, step, currentId);
  }

  private void publishSnapshot(PlanFreshness.SnapshotSummary summary) {
    if (CommandFlow.PLAN.equals(summary.action())) {
      var blocked = commands.unavailableReason(CommandFlow.PLAN);
      if (blocked != null) summary = summary.createBlocked(blocked);
    }
    var action = summary.action();
    if (action != null
        && "language.restart".equals(action)
        && commands.unavailableReason(action) != null) action = null;
    pane.snapshot(summary.text(), action);
  }
}
