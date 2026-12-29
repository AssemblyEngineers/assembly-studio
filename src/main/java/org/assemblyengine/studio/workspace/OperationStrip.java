package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.theme.StudioTheme.px;
import static org.assemblyengine.studio.workspace.StudioKit.Command;
import static org.assemblyengine.studio.workspace.StudioKit.command;

import java.awt.BorderLayout;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.studio.actions.SiteActions.SiteAction;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough;
import org.jspecify.annotations.Nullable;

/// Holds the completed write apart from its follow-up reads. Opening a saved result is read-only.
final class OperationStrip extends StudioPanel {
  private final WorkspaceView owner;
  private final Prose title = Prose.small("", "text-primary");
  private final Command retry, details;
  private final List<OperationFollowThrough.State> history = new ArrayList<>();
  private @Nullable OperationResults openResults;

  OperationStrip(WorkspaceView owner) {
    super(new BorderLayout());
    this.owner = owner;
    setVisible(false);
    setName("operationProgress");
    title.setFocusable(false);
    title.setName("operationSummary");
    title.setWidthHint(px("layout-preview-compact-min-width"));
    var actions = owner.siteActions();
    actions.register(
        SiteAction.of("studio.results", "Show world operation results", this::results)
            .inMenu("View")
            .availableWhen(() -> history.isEmpty() ? "No world operations to show." : null));
    actions.register(
        SiteAction.of("studio.dismiss-result", "Hide operation result", () -> setVisible(false))
            .availableWhen(() -> isVisible() ? null : "The result is hidden."));
    retry = command(owner, "operation.verify", "Verify last operation", "go-to");
    details = command(owner, "studio.results", "Results", "receipt");
    var hide = command(owner, "studio.dismiss-result", "Hide", "close");
    var links =
        Ui.row(px("space-4"), retry, details, command(owner, "view.runs", "Run", "command"), hide);
    add(links, BorderLayout.EAST);
    add(title);
    setBorder(Ui.pad(px("space-4"), px("space-12"), px("space-4"), px("space-8")));
    StudioTheme.bg(this, "surface-panel");
  }

  void update(OperationFollowThrough.State state) {
    if (!history.isEmpty() && history.getFirst().operation() == state.operation())
      history.set(0, state);
    else history.addFirst(state);
    if (openResults != null) openResults.update(state);
    title.setText(state.text());
    title.getAccessibleContext().setAccessibleName(state.text());
    title.setToolTipText(Html.literal(state.text()));
    boolean offer =
        OperationFollowThrough.pending(state)
            && state.phase() != OperationFollowThrough.Phase.REFRESHING
            && state.phase() != OperationFollowThrough.Phase.VERIFYING;
    retry.setVisible(offer);
    if (offer) {
      String label = state.retryLabel();
      retry.setText(Html.literal(label));
      retry.getAccessibleContext().setAccessibleName(label);
      retry.describe(label);
      retry.refresh();
    }
    setVisible(true);
    revalidate();
  }

  private void results() {
    if (history.isEmpty() || openResults != null) return;
    openResults = resultsDialog();
    try {
      openResults.showModal(owner, "World operation results");
    } finally {
      openResults = null;
    }
  }

  OperationResults resultsDialog() {
    return new OperationResults(owner, List.copyOf(history));
  }
}
