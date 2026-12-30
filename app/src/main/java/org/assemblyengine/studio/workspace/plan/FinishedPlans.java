package org.assemblyengine.studio.workspace.plan;

import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.SiteArtifactReads;
import org.jspecify.annotations.Nullable;

/// What Studio shows once a plan run, a render or the reuse of a saved plan has finished and its
/// form has closed: the plan it made or chose, and a result in the status bar.
///
/// A result names the plan and the catalog generation it was said in, so a later catalog that
/// replaces or removes the plan retires it rather than leaving it to describe another version.
public final class FinishedPlans {
  private final ConfirmedPlan confirmed;
  private final SavedPlanDisplay display;
  private final SavedArtifactCatalog saved;
  private final SiteArtifactReads reads;
  private final StatusBar status;
  private final BiConsumer<String, String> showRender;
  private final Runnable focusPlan;

  /// @param saved the published catalog, which keeps each result while its plan is unchanged
  /// @param reads gives the generation of the catalog a result is said in
  /// @param showRender shows a saved render, by its view and image, in the preview's Render mode
  /// @param focusPlan moves keyboard focus to the Plan pane unless the builder has put it in
  ///   another pane since the form closed
  public FinishedPlans(
      ConfirmedPlan confirmed,
      SavedPlanDisplay display,
      SavedArtifactCatalog saved,
      SiteArtifactReads reads,
      StatusBar status,
      BiConsumer<String, String> showRender,
      Runnable focusPlan) {
    this.confirmed = confirmed;
    this.display = display;
    this.saved = saved;
    this.reads = reads;
    this.status = status;
    this.showRender = showRender;
    this.focusPlan = focusPlan;
  }

  /// Selects the plan a finished run made and says what came of it.
  ///
  /// @param note a sentence to add about the plan, or null
  public void planFinished(
      PlanEvents.Finished finished, SiteState.@Nullable Planned observed, @Nullable String note) {
    // The form's focus goes back to the control that opened it, often the toolbar's Create plan
    // step, which hides once a plan exists. The plan that just opened is the next thing to read.
    display.open(finished.planId(), focusPlan);
    // The form has closed, so warnings and cells already in place need a result here.
    int count = finished.problems().size();
    var version = observed == null ? null : observed.manifestFingerprint();
    String said = null;
    if (count > 0) said = "Plan created with " + (count == 1 ? "1 finding." : count + " findings.");
    else if (!finished.findings().isEmpty()) said = "Plan created. " + finished.counted();
    if (note != null) said = said == null ? note : said + " " + note;
    if (said != null) result(finished.planId(), version, said);
  }

  /// Says what a finished render drew and, when it names its plan and view, shows it.
  public void renderFinished(List<Invocation> renders) {
    var arguments = renders.getFirst().arguments();
    var said = renderSentence(renders);
    if (arguments.size() != 9) {
      status.result(said);
      return;
    }
    var id = arguments.get(2);
    result(id, null, said);
    display.open(id, () -> showRender.accept(arguments.get(6), arguments.get(8)));
  }

  /// Opens a saved plan the builder chose to reuse for the same inputs, once its files are read.
  void reused(SiteState.Planned confirmation, SiteArtifactReads.PlanDisplay read) {
    if (!confirmed.choose(confirmation)) return;
    // PlanOptions hands on a plan only with its manifest.
    var id = Objects.requireNonNull(read.plan().manifest()).planId();
    display.show(id, read);
    result(id, read.plan().version(), "Opened the saved plan with these inputs.");
  }

  /// What the status bar says once a render has finished and its form has closed: what was drawn,
  /// and where to see it.
  static String renderSentence(List<Invocation> renders) {
    var first = renders.getFirst().arguments();
    // Only a command of the form the selection beside reads names the plan and the view.
    if (first.size() != 9)
      return renders.size() == 1
          ? "Render finished. It shows in Render and under Renders in the Plan pane."
          : "Render finished: "
              + renders.size()
              + " views. They show in Render and under Renders in the Plan pane.";
    var plan = CommandDefaults.shortId(first.get(2));
    return renders.size() == 1
        ? "Render finished: the "
            + first.get(6)
            + " view of plan "
            + plan
            + ". It shows in Render and under Renders in the Plan pane."
        : "Render finished: "
            + renders.size()
            + " views of plan "
            + plan
            + ". They show in Render and under Renders in the Plan pane.";
  }

  private void result(String plan, @Nullable String version, String text) {
    status.result(saved.keepResult(plan, reads.generation(), version), text);
  }
}
