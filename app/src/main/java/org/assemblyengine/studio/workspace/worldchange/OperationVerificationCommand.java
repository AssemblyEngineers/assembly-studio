package org.assemblyengine.studio.workspace.worldchange;

import java.awt.Component;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.cli.MutationRuns.Run;
import org.assemblyengine.studio.ui.Messages;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;

/// The registered check and its confirmation, shared by the workspace and command review on the
/// event thread.
public final class OperationVerificationCommand {
  static final String ID = "operation.verify";

  /// The right to offer a check is scoped to both the run and its pending verification revision.
  record Offer(Run run, State state) {}

  private final SiteOperationVerification verification;
  private final boolean localSite;
  private final BiPredicate<Component, String> confirm;

  /// @param answer a test's answer to whether the owed reads should run, or null to ask in a dialog
  public OperationVerificationCommand(
      SiteOperationVerification verification, boolean localSite, Predicate<String> answer) {
    this.verification = verification;
    this.localSite = localSite;
    confirm =
        answer == null
            ? (parent, text) -> Messages.confirm(parent, Actions.get(ID).name(), text, "Read world")
            : (parent, text) -> answer.test(text);
  }

  /// Binds the check of the last world change, whose confirmation opens over `parent`.
  public void bind(CommandBindings commands, Component parent) {
    commands.bind(ID, () -> run(parent), this::unavailableReason);
  }

  String unavailableReason() {
    return localSite
        ? verification.unavailableReason()
        : "Open a local site to check a completed operation.";
  }

  String unavailableReason(Run run) {
    return owns(run) ? unavailableReason() : null;
  }

  /// Where this run's check stands, finished or not, or null when a later command replaced it.
  State state(Run run) {
    return owns(run) ? verification.state() : null;
  }

  Offer offer(Run run) {
    var state = state(run);
    return state != null && unavailableReason() == null ? new Offer(run, state) : null;
  }

  void run(Component parent) {
    run(verification.state(), parent, () -> true);
  }

  void run(Offer offer, Component parent, BooleanSupplier displayed) {
    run(offer.state(), parent, () -> displayed.getAsBoolean() && owns(offer.run()));
  }

  private boolean owns(Run run) {
    return !run.running()
        && verification.ownsSettlement(run.review().site(), run.settlementOrder());
  }

  private boolean eligible(State state, BooleanSupplier target) {
    return state != null
        && target.getAsBoolean()
        && verification.isCurrent(state)
        && unavailableReason() == null;
  }

  private void run(State state, Component parent, BooleanSupplier target) {
    if (!eligible(state, target)) return;
    var owed = FollowUpReads.Outstanding.of(state);
    var reads = owed.reads();
    if (owed.any()
        && !confirm.test(
            parent,
            (owed.blockListOnly() ? "Read only the missing block list on " : "Read the world on ")
                + state.operation().server()
                + " again?\nThese are the reads shown with the "
                + (state.operation().apply() ? "Apply" : "Roll back")
                + ". They change nothing in the world.\n\n"
                + CommandConfirmation.commands(reads))) return;
    // A modal prompt can deliver a new settlement or retire the displayed result before consent.
    if (eligible(state, target)) verification.resume(state);
  }
}
