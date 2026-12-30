package org.assemblyengine.studio.workspace.agent;

import java.awt.BorderLayout;
import java.util.List;
import javax.swing.JButton;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.ui.WrapRow;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.jspecify.annotations.Nullable;

/// What a turn left behind: the one way into the existing review, and what review still has to
/// decide.
///
/// The files the turn edited are steps of the thread above it, so this row only counts them on the
/// button. It decides nothing. Keep and Undo stay in Review, and the decisions text is the review's
/// own account, set as it changes, so this row never states a count the review does not.
final class AgentTurnSummary extends StudioPanel {
  /// Said beside the button: Studio takes the checkpoint before a turn that can edit files.
  static final String CHECKPOINT = "Checkpoint taken before this turn";

  private final Prose edited = Prose.small("", "text-primary");
  private final Prose decisions = Prose.small("", "text-primary");
  private final JButton route;
  private final Prose checkpoint = Prose.small(CHECKPOINT, "text-secondary");
  private final WrapRow routeRow;
  private final boolean offersRoute;

  /// @param files the files the turn edited, as the agent named them, already safe to show
  /// @param simulated says the files are part of a recorded sample and nothing was edited
  AgentTurnSummary(List<String> files, String simulated, Runnable review) {
    super(new BorderLayout());
    setOpaque(false);
    setName("agentTurnSummary");
    // A recorded sample edited nothing, so it has no changes to open and took no checkpoint.
    offersRoute = !files.isEmpty() && simulated.isEmpty();
    // The summary sits under the steps, in line with the text of their rows.
    setBorder(
        Ui.pad(
            StudioTheme.px("space-4"),
            StudioTheme.px("icon-md") + StudioTheme.px("space-8"),
            StudioTheme.px("space-12"),
            0));
    route =
        Buttons.secondary(
            files.isEmpty()
                ? "Review changes"
                : "Review " + files.size() + (files.size() == 1 ? " file" : " files"),
            Buttons.Height.COMPACT);
    route.setToolTipText("Keep and Undo are in Review.");
    edited.setName("agentTurnSummaryFiles");
    decisions.setName("agentPendingReview");
    checkpoint.setName("agentTurnCheckpoint");
    route.setName("agentReviewEdits");
    route.putClientProperty("studio.actionId", ProposalController.REVIEW);
    route.addActionListener(event -> review.run());
    edited.setText(simulated);
    edited.setVisible(!simulated.isEmpty());
    decisions.setVisible(false);
    checkpoint.setVisible(offersRoute);
    routeRow = new WrapRow(StudioTheme.px("space-8"), route, checkpoint);
    add(Ui.stack(StudioTheme.px("space-4"), edited, decisions, routeRow), BorderLayout.CENTER);
    getAccessibleContext().setAccessibleName("Changes from this turn");
  }

  /// Shows what review still has to decide, in the review's words, and whether the route is open.
  ///
  /// @param notice what review says is outstanding, or an empty text when nothing is
  /// @param blocked why review cannot be opened now, or null when it can
  void review(String notice, @Nullable String blocked) {
    if (!notice.equals(decisions.getText())) decisions.setText(notice);
    decisions.setVisible(!notice.isEmpty());
    Buttons.block(route, blocked);
    route.setVisible(offersRoute || !notice.isEmpty());
    routeRow.setVisible(route.isVisible());
  }

  /// Whether the route is offered.
  boolean routeShown() {
    return route.isVisible();
  }

  /// Leaves nothing once a later turn has its own summary: the files are steps of the thread.
  void supersede() {
    route.setVisible(false);
    decisions.setVisible(false);
    routeRow.setVisible(false);
    edited.setVisible(false);
  }
}
