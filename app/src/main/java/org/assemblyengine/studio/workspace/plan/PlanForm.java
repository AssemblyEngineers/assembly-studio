package org.assemblyengine.studio.workspace.plan;

import java.awt.Component;
import java.nio.file.Path;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.jspecify.annotations.Nullable;

/// The site's one Create plan form: reading what it offers, and showing it for a new plan or for a
/// changed stage limit. Whoever opens the form says where its submitted run is reported, so the
/// form holds no one who asks for a plan.
public final class PlanForm {
  /// Where a submitted run is reported, with the settings it was submitted with.
  public interface Submitted
      extends BiConsumer<PlanGenerationPanel.Settings, LocalCommandRuns.Entry> {}

  private final FormSlots slots;
  private final Path root;
  private final LocalCommandRuns runs;
  private final WorkspaceEngine engines;
  private final Component parent;
  private final ActionContext actions;
  private final Consumer<LocalCommandRuns.Entry> results;
  private @Nullable Supplier<@Nullable String> settlement;
  private @Nullable BiConsumer<CommandForm, CommandDefaults> openerForTest;
  private @Nullable Function<Path, PlanGenerationPanel> panelForTest;

  /// @param slots where the form's read waits and its window is kept
  /// @param parent what the form opens over
  /// @param results opens what a finished run made, as the run list does
  public PlanForm(
      FormSlots slots,
      Path root,
      LocalCommandRuns runs,
      WorkspaceEngine engines,
      Component parent,
      ActionContext actions,
      Consumer<LocalCommandRuns.Entry> results) {
    this.slots = slots;
    this.root = root;
    this.runs = runs;
    this.engines = engines;
    this.parent = parent;
    this.actions = actions;
    this.results = results;
  }

  public void settlement(Supplier<@Nullable String> reason) {
    settlement = reason;
  }

  /// Brings an open plan form forward, and says whether there was one.
  public boolean raise() {
    return slots.raise(CommandForm.PLAN);
  }

  /// Opens the form with what the site's saved files offer, or brings an open one forward.
  public void open(Submitted submitted) {
    if (raise()) return;
    // A disposed peer may still have a windowClosed event queued for this slot.
    slots.forgetClosed(CommandForm.PLAN);
    slots.request(
        CommandForm.PLAN,
        null,
        selection -> {
          if (openerForTest == null) show(selection.choices(), submitted);
          else openerForTest.accept(CommandForm.PLAN, selection.choices());
        });
  }

  /// Reads what the form would offer, without opening it.
  public void readDefaults(Consumer<CommandDefaults> use) {
    // A closing form's queued window event must not cancel this new read.
    slots.forgetClosed(CommandForm.PLAN);
    slots.request(CommandForm.PLAN, null, selection -> use.accept(selection.choices()));
  }

  /// Reads the saved plan `target` for a change to its stage limit.
  void readStaged(CommandTarget target, Consumer<CommandForm.Selection> show) {
    slots.request(CommandForm.PLAN, target, show);
  }

  /// Shows the form for a new plan.
  public PlanGenerationPanel show(CommandDefaults defaults, Submitted submitted) {
    return show(defaults, "Create plan", panel -> {}, submitted);
  }

  /// Shows the form for a saved plan's stage limit.
  ///
  /// @param staging gives the form the plan's stage options before it takes its defaults
  PlanGenerationPanel showStaged(
      CommandDefaults defaults, Consumer<PlanGenerationPanel> staging, Submitted submitted) {
    return show(defaults, "Change stage limit", staging, submitted);
  }

  private PlanGenerationPanel show(
      CommandDefaults defaults,
      String title,
      Consumer<PlanGenerationPanel> staging,
      Submitted submitted) {
    var panel =
        panelForTest == null
            ? new PlanGenerationPanel(defaults.scope(), () -> {})
            : panelForTest.apply(root);
    LocalCommandPanel.withOwner(panel, runs);
    LocalCommandPanel.withEngine(panel, engines);
    if (settlement != null) panel.settlement(settlement);
    staging.accept(panel);
    LocalCommandPanel.withDefaults(panel, defaults);
    panel.attachActions(actions);
    panel.onSubmitted(submitted);
    panel.bindResultAction(results);
    if (panelForTest == null)
      slots.track(
          CommandForm.PLAN,
          FormSlots.Shown.of(LocalCommandPanel.showDialog(parent, title, panel)),
          () -> {});
    return panel;
  }

  public void openerForTest(BiConsumer<CommandForm, CommandDefaults> opener) {
    openerForTest = opener;
  }

  /// Builds the form's panel in place of a window, which a test cannot show.
  public void panelForTest(Function<Path, PlanGenerationPanel> factory) {
    panelForTest = factory;
  }
}
