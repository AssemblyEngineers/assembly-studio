package org.assemblyengine.studio.workspace;

import static java.util.Objects.requireNonNull;

import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.workspace.agent.AgentPanel;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.jspecify.annotations.Nullable;

/// Review actions follow the open proposal. Diff navigation follows keyboard focus, which may be
/// inside a different comparison by the time an action is invoked.
final class ReviewCommands {
  private ReviewCommands() {}

  static void bind(CommandBindings commands, ProposalController proposals, AgentPanel agent) {
    commands.delegate(
        agent::run,
        agent::unavailableReason,
        "agent.start",
        "agent.configure",
        "agent.stop",
        "agent.new-conversation",
        "agent.choose-model",
        "agent.choose-thinking",
        "agent.choose-mode",
        "agent.about-turns",
        "agent.show-sent",
        "agent.send",
        "agent.retry-review-send",
        "agent.dismiss-review-send",
        "agent.attach-annotation",
        "agent.remove-annotation",
        "agent.check-receipts",
        "agent.cancel",
        "agent.allow",
        "agent.allow-always",
        "agent.reject",
        "agent.previous-message",
        "agent.next-message",
        "agent.copy-message",
        "agent.copy-command");
    commands.delegate(
        proposals::run,
        proposals::unavailableReason,
        "job.preview-result",
        "proposal.review",
        "proposal.review-files",
        "proposal.open-kit",
        "proposal.open-conflicting-file",
        "proposal.refresh",
        "proposal.accept",
        "proposal.cancel-accept",
        "proposal.accept-file",
        "proposal.reject-file",
        "checkpoint.save",
        "proposal.send-back",
        "proposal.reject",
        "proposal.undo-accept",
        "review.reveal-change",
        "review.accept-change",
        "review.reject-change",
        ProposalController.UNDO_KEEP,
        ProposalController.REDO_KEEP,
        ProposalController.CLOSE_UNCHANGED,
        ProposalController.SAVE_COPIES,
        "review.return-to-chat",
        "checkpoint.recover");
    commands.bind(
        ProposalController.TOGGLE_PREVIEW, proposals::togglePreview, proposals::previewUnavailable);
    commands.bind("diff.next-change", () -> focusedDiff().nextChange(), ReviewCommands::nextReason);
    commands.bind(
        "diff.prev-change", () -> focusedDiff().previousChange(), ReviewCommands::previousReason);
  }

  private static final String FOCUS = "Focus a file comparison to move between its changes.";

  /// The commands run only while their reason is null, which needs a focused comparison.
  private static DiffView focusedDiff() {
    return requireNonNull(DiffView.focused());
  }

  private static @Nullable String nextReason() {
    var diff = DiffView.focused();
    if (diff == null) return FOCUS;
    return diff.canGoToNextChange() ? null : "No later change in this comparison.";
  }

  private static @Nullable String previousReason() {
    var diff = DiffView.focused();
    if (diff == null) return FOCUS;
    return diff.canGoToPreviousChange() ? null : "No earlier change in this comparison.";
  }
}
