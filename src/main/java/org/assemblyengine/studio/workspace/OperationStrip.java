package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.theme.StudioTheme.px;
import static org.assemblyengine.studio.workspace.StudioKit.Command;
import static org.assemblyengine.studio.workspace.StudioKit.command;

import java.awt.BorderLayout;
import java.util.ArrayList;
import java.util.Objects;
import javax.swing.DefaultListModel;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;
import org.assemblyengine.studio.actions.SiteActions.SiteAction;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// Holds the completed write apart from its follow-up reads. Opening a saved result is read-only.
final class OperationStrip extends StudioPanel {
  private final WorkspaceView owner;
  private final Prose title = Prose.small("", "text-primary");
  private final Command retry, details;
  private OperationFollowThrough.State current;
  private final java.util.List<OperationFollowThrough.State> history = new ArrayList<>();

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
    retry = command(owner, "operation.verify", "Check completed operation", "go-to");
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
    if (current != null && current.operation() == state.operation()) history.removeFirst();
    history.addFirst(state);
    current = state;
    title.setText(state.text());
    title.getAccessibleContext().setAccessibleName(state.text());
    title.setToolTipText(Html.literal(state.text()));
    boolean offer =
        OperationFollowThrough.pending(state)
            && state.phase() != OperationFollowThrough.Phase.REFRESHING
            && state.phase() != OperationFollowThrough.Phase.VERIFYING;
    retry.setVisible(offer);
    if (offer) retry.refresh();
    setVisible(true);
    revalidate();
  }

  private void results() {
    if (history.isEmpty()) return;
    var saved = java.util.List.copyOf(history);
    var results = new DefaultListModel<String>();
    for (var state : saved)
      results.addElement(
          Html.literal(
              (state.operation().apply() ? "Apply" : "Roll back")
                  + " · "
                  + state.operation().server()
                  + " · "
                  + Objects.toString(state.operation().plan(), "Saved receipts")));
    var pick = new JList<>(results);
    pick.getAccessibleContext().setAccessibleName("World operations, newest first");
    pick.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    pick.setVisibleRowCount(Math.min(4, saved.size()));
    var text = new JTextArea(8, 42);
    text.setEditable(false);
    text.setLineWrap(true);
    text.setWrapStyleWord(true);
    text.getAccessibleContext().setAccessibleName("Verification result");
    var receipt = new JComboBox<String>();
    Runnable fill =
        () -> {
          int at = pick.getSelectedIndex();
          if (at < 0) return;
          var record = saved.get(at);
          var op = record.operation();
          receipt.removeAllItems();
          var report = new StringBuilder(record.text());
          if (record.snapshot() != null)
            report.append("\n\nWorld snapshot\n").append(record.snapshot());
          if (!op.receipts().isEmpty()) report.append("\n\nReceipts");
          for (String id : op.receipts()) {
            receipt.addItem(id);
            report.append("\n").append(id);
            if (!op.apply()) report.append("  Roll back");
            else if (record.differences().contains(id)) report.append("  Differences");
            else if (record.unchecked().contains(id) || record.snapshot() == null)
              report.append("  Not checked");
            else report.append("  Matches snapshot");
          }
          text.setText(report.toString());
          text.setCaretPosition(0);
        };
    receipt.getAccessibleContext().setAccessibleName("Receipt to open");
    pick.addListSelectionListener(event -> {
      if (!event.getValueIsAdjusting()) fill.run();
    });
    pick.setSelectedIndex(0);
    var body = Ui.stack(px("space-8"), new JScrollPane(pick), new JScrollPane(text), receipt);
    var dialog = new DialogScaffold(DialogScaffold.Width.WIDE, DialogScaffold.Risk.ORDINARY);
    dialog.heading("Review plans and receipts").body(body).initialFocus(pick).cancelByDefault();
    var plan = Buttons.secondary("Show plan");
    var open = Buttons.secondary("Open receipt");
    dialog.secondary(plan, open);
    plan.addActionListener(event -> {
      int index = pick.getSelectedIndex();
      if (index < 0 || !owner.isDisplayable()) return;
      var id = saved.get(index).operation().plan();
      dialog.dismiss();
      if (id == null) owner.status("The saved result has no plan ID.");
      else owner.selectStoredPlan(id);
    });
    open.addActionListener(event -> {
      if (pick.getSelectedIndex() < 0 || !owner.isDisplayable()) return;
      var selected = receipt.getSelectedItem();
      dialog.dismiss();
      if (selected instanceof String id) owner.openReceipt(id);
      else owner.status("No saved receipt is available for this operation.");
    });
    dialog.showModal(owner, "World operation results");
  }
}
