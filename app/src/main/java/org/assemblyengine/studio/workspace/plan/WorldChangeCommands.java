package org.assemblyengine.studio.workspace.plan;

import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.JDialog;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.CommandWindows;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.worldchange.RecoveryPanel;
import org.jspecify.annotations.Nullable;

/// The commands that change a world or prepare to: Apply, Roll back, the Apply dry run, Fetch
/// world, Recovery and Check receipt.
///
/// Each captures its plan or receipt when it is chosen. It owns the Recovery window: a second
/// request brings the open one forward, and once closed it opens no window again, so a late request
/// cannot leave one behind for a site that has gone.
public final class WorldChangeCommands {
  /// What Apply and Roll back say in a recorded sample, which replays a world and cannot change it.
  public static final String APPLY_IN_SAMPLE =
      "The sample can’t change a world. Open a local site to apply a plan.";

  public static final String ROLLBACK_IN_SAMPLE =
      "The sample can’t change a world. Open a local site to roll back an applied change.";

  private final CommandTargetCapture targets;
  private final PlanStanding standing;
  private final WorldChangeReview review;
  private final LocalCommandForms local;
  private final WorkspaceEngine engines;
  private final boolean demo;
  private final Supplier<@Nullable JDialog> recovery;
  private final Consumer<String> message;
  private final CommandWindows windows = new CommandWindows();
  private final CommandWindows.Slot<JDialog> recoveryDialog =
      windows.dialog(dialog -> ((RecoveryPanel) dialog.getContentPane()).close());

  /// @param recovery opens a Recovery window, whose content is a [RecoveryPanel]
  /// @param message says in the status bar why Check refused a receipt
  public WorldChangeCommands(
      CommandTargetCapture targets,
      PlanStanding standing,
      WorldChangeReview review,
      LocalCommandForms local,
      WorkspaceEngine engines,
      boolean demo,
      Supplier<@Nullable JDialog> recovery,
      Consumer<String> message) {
    this.targets = targets;
    this.standing = standing;
    this.review = review;
    this.local = local;
    this.engines = engines;
    this.demo = demo;
    this.recovery = recovery;
    this.message = message;
  }

  public void bind(CommandBindings commands) {
    commands.bindPlan(
        "server.apply",
        plan -> review(MutationReview.Mode.APPLY, plan),
        () -> worldChangeReason(MutationReview.Mode.APPLY),
        standing::applyReason);
    commands.bindReceipt(
        "server.rollback",
        receipt -> review(MutationReview.Mode.ROLLBACK, receipt),
        () -> worldChangeReason(MutationReview.Mode.ROLLBACK));
    commands.bindPlan(
        "server.apply-dry-run",
        plan -> open(CommandForm.DRY_RUN, plan),
        () -> demo ? "Apply dry run requires a local site." : null);
    commands.bind(
        "server.fetch-world",
        () -> open(CommandForm.FETCH, null),
        () -> demo ? "Fetching a world requires a local site." : null);
    commands.bind(
        "server.recovery",
        this::openRecovery,
        () -> demo ? "Open a local site to inspect an interrupted world command." : null);
    commands.bindReceipt(
        "server.check",
        this::openCheck,
        () -> demo ? "Checking an applied change requires a site folder." : null);
  }

  /// Why Check can't take the receipt `id`, beyond what its command binding says, or null.
  public @Nullable String checkRefusal(@Nullable String id) {
    return targets.checkRefusal(id);
  }

  /// Closes the Recovery window and what runs in it. Later requests open nothing.
  public void close() {
    windows.close();
  }

  /// Opens the review of the plan or receipt `id`, whose target is captured now.
  private void review(MutationReview.Mode mode, String id) {
    review.open(mode, targets.target(WorldChangeReview.form(mode), id));
  }

  private void open(CommandForm form, @Nullable String id) {
    local.open(form, targets.target(form, id));
  }

  private void openRecovery() {
    recoveryDialog.show(recovery, dialog -> {});
  }

  private void openCheck(String receipt) {
    var refusal = targets.checkRefusal(receipt);
    if (refusal == null) open(CommandForm.CHECK, receipt);
    else message.accept(refusal);
  }

  private @Nullable String worldChangeReason(MutationReview.Mode mode) {
    if (demo) return mode == MutationReview.Mode.ROLLBACK ? ROLLBACK_IN_SAMPLE : APPLY_IN_SAMPLE;
    if (engines.current().isPresent()) return null;
    if (engines.searching()) return "Studio is still looking for the engine.";
    return mode == MutationReview.Mode.ROLLBACK
        ? "Choose an engine before rolling back changes."
        : "Choose an engine before applying changes.";
  }
}
