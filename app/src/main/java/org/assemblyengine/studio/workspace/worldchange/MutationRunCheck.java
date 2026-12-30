package org.assemblyengine.studio.workspace.worldchange;

import java.util.function.Predicate;
import javax.swing.JButton;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.cli.MutationRuns.Run;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.worldchange.OperationVerificationCommand.Offer;
import org.jspecify.annotations.Nullable;

/// Holds the action offered by one displayed verification revision.
final class MutationRunCheck {
  private final Predicate<Run> displaying;
  private @Nullable OperationVerificationCommand command;
  private @Nullable Offer offered;
  private @Nullable JButton button;

  MutationRunCheck(Predicate<Run> displaying) {
    this.displaying = displaying;
  }

  void use(@Nullable OperationVerificationCommand command) {
    if (this.command != command) clear();
    this.command = command;
  }

  @Nullable String unavailableReason(Run run) {
    return command == null ? null : command.unavailableReason(run);
  }

  /// Where this run's check stands, or null when a later command replaced it.
  OperationFollowThrough.@Nullable State verification(@Nullable Run run) {
    return command == null || run == null ? null : command.state(run);
  }

  /// The button for the check on offer, or null when none is.
  @Nullable JButton button() {
    return button;
  }

  boolean present(@Nullable Run run) {
    var command = this.command;
    if (command == null || run == null) return clear();
    var offer = command.offer(run);
    return offer == null ? clear() : showOffer(command, offer);
  }

  private boolean clear() {
    if (offered == null) return false;
    offered = null;
    button = null;
    return true;
  }

  private boolean showOffer(OperationVerificationCommand command, Offer offer) {
    if (offered != null && offer.run() == offered.run() && offer.state() == offered.state())
      return false;
    offered = offer;
    // Each button carries its own offer. Delayed activation and approval must both belong to the
    // same display, even if a builder leaves this result and then selects it again.
    var verify = Buttons.primary(Actions.get(OperationVerificationCommand.ID).name());
    verify.setName("mutationVerify");
    verify.setDefaultCapable(false);
    verify.putClientProperty("studio.actionId", OperationVerificationCommand.ID);
    verify.addActionListener(event ->
        command.run(offer, verify, () -> offered == offer && displaying.test(offer.run())));
    button = verify;
    return true;
  }
}
