package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// What a turn left behind: the files it edited, what review still has to decide, and the one way
/// into the existing review.
///
/// It decides nothing. Keep and Undo stay in Review, and the decisions text is the review's own
/// account, set as it changes, so this row never states a count the review does not.
final class AgentTurnSummary extends StudioPanel {
  /// Files listed before the rest are counted in one line.
  private static final int LISTED = 5;

  private final Prose edited = Prose.small("", "text-primary");
  private final Prose decisions = Prose.small("", "text-primary");
  private final JButton route = Buttons.secondary("Review changes", Buttons.Height.COMPACT);
  private final Prose where = Prose.small("Keep and Undo are in Review.", "text-secondary");
  private final boolean offersRoute;

  /// @param files the files the turn edited, as the agent named them, already safe to show
  /// @param simulated says the files are part of a recorded sample and nothing was edited
  AgentTurnSummary(List<String> files, String simulated, Runnable review) {
    super(new BorderLayout());
    setOpaque(false);
    setName("agentTurnSummary");
    // A recorded sample edited nothing, so it has no changes to open.
    offersRoute = !files.isEmpty() && simulated.isEmpty();
    int pad = StudioTheme.px("space-8");
    setBorder(
        BorderFactory.createCompoundBorder(
            Ui.pad(0, 0, StudioTheme.px("space-12"), 0),
            BorderFactory.createCompoundBorder(
                Ui.outline("border-control", StudioTheme.px("stroke-hairline"), true),
                Ui.pad(pad, pad, pad, pad))));
    edited.setName("agentTurnSummaryFiles");
    decisions.setName("agentPendingReview");
    route.setName("agentReviewEdits");
    route.putClientProperty("studio.actionId", ProposalController.REVIEW);
    route.addActionListener(event -> review.run());
    var lines = new StringBuilder();
    if (!simulated.isEmpty()) lines.append(simulated).append('\n');
    String edit = simulated.isEmpty() ? "Edited " : "Edit in the recording: ";
    if (!files.isEmpty())
      lines.append(edit).append(files.size()).append(files.size() == 1 ? " file" : " files");
    edited.setText(lines.toString());
    edited.setVisible(!lines.isEmpty());
    var list = new StringBuilder();
    for (int i = 0; i < Math.min(LISTED, files.size()); i++)
      list.append(i == 0 ? "" : "\n").append(files.get(i));
    if (files.size() > LISTED) list.append("\nand ").append(files.size() - LISTED).append(" more");
    var names = Prose.small(list.toString(), "text-primary");
    names.setFont(StudioTheme.font("code-small"));
    names.setName("agentTurnSummaryNames");
    // The files are the agent's words, so they sit where its words always sit.
    var namesBlock = AgentThread.agents(names);
    namesBlock.setVisible(!files.isEmpty());
    decisions.setVisible(false);
    add(
        Ui.stack(StudioTheme.px("space-4"), edited, namesBlock, decisions, Ui.row(0, route), where),
        BorderLayout.CENTER);
    getAccessibleContext().setAccessibleName("Changes from this turn");
  }

  /// Shows what review still has to decide, in the review's words, and whether the route is open.
  ///
  /// @param notice what review says is outstanding, or an empty text when nothing is
  /// @param blocked why review cannot be opened now, or null when it can
  void review(String notice, String blocked) {
    if (!notice.equals(decisions.getText())) decisions.setText(notice);
    decisions.setVisible(!notice.isEmpty());
    route.setEnabled(blocked == null);
    route.setToolTipText(blocked);
    route.getAccessibleContext().setAccessibleDescription(blocked);
    route.setVisible(offersRoute || !notice.isEmpty());
    where.setVisible(route.isVisible());
  }

  /// Whether the route is offered.
  boolean routeShown() {
    return route.isVisible();
  }

  /// Leaves only the record of the files once a later turn has its own summary.
  void supersede() {
    route.setVisible(false);
    decisions.setVisible(false);
    where.setVisible(false);
  }
}
