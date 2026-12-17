package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.util.function.Predicate;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.cli.MutationRuns.Run;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.workspace.OperationVerificationCommand.Offer;

/// Holds the action offered by one displayed verification revision.
final class MutationRunCheck extends StudioPanel {
  private final Predicate<Run> displaying;
  private OperationVerificationCommand command;
  private Offer offered;

  MutationRunCheck(Predicate<Run> displaying) {
    super(new BorderLayout());
    this.displaying = displaying;
    setOpaque(false);
    setVisible(false);
  }

  void use(OperationVerificationCommand command) {
    if (this.command != command) clear();
    this.command = command;
  }

  String unavailableReason(Run run) {
    return command == null ? null : command.unavailableReason(run);
  }

  /// Where this run's follow-through stands, or null when it is not on offer here. Only a
  /// follow-through that can still be resumed is offered, so a finished check is not seen.
  OperationFollowThrough.State verification(Run run) {
    var offer = command == null || run == null ? null : command.offer(run);
    return offer == null ? null : offer.state();
  }

  boolean present(Run run) {
    var offer = command == null || run == null ? null : command.offer(run);
    return offer == null ? clear() : showOffer(command, offer);
  }

  private boolean clear() {
    if (offered == null) return false;
    offered = null;
    removeAll();
    setVisible(false);
    return true;
  }

  private boolean showOffer(OperationVerificationCommand command, Offer offer) {
    if (offered != null && offer.run() == offered.run() && offer.state() == offered.state())
      return false;
    offered = offer;
    removeAll();
    // Each button carries its own offer. Delayed activation and approval must both belong to the
    // same display, even if a builder leaves this result and then selects it again.
    var button = Buttons.secondary(Actions.get(OperationVerificationCommand.ID).name());
    button.setName("mutationVerify");
    button.setDefaultCapable(false);
    button.putClientProperty("studio.actionId", OperationVerificationCommand.ID);
    button.addActionListener(
        event -> command.run(offer, this, () -> offered == offer && displaying.test(offer.run())));
    add(button, BorderLayout.CENTER);
    setVisible(true);
    return true;
  }
}
