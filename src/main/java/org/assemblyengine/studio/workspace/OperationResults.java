package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.theme.StudioTheme.px;

import java.util.List;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;

/// The report and its links use the same history selection, even when the workspace changes.
final class OperationResults extends DialogScaffold {
  private final DefaultListModel<State> history = new DefaultListModel<>();
  private final JList<State> runs;
  private final JTextArea report = new JTextArea(16, 0);
  private final JComboBox<ReceiptLink> receipts = new JComboBox<>();
  private final JButton showPlan = Buttons.secondary("Show plan");
  private final JButton openReceipt = Buttons.secondary("Open applied change");

  OperationResults(WorkspaceView owner, List<State> saved) {
    super(Width.COMPACT, Risk.ORDINARY);
    history.addAll(saved);
    runs = historyPicker();
    report.setName("operationReport");
    report.setEditable(false);
    report.setLineWrap(true);
    report.setWrapStyleWord(true);
    report.setFont(StudioTheme.font("ui-body"));
    report.setBorder(Ui.pad(px("space-8"), px("space-8"), px("space-8"), px("space-8")));
    report.getAccessibleContext().setAccessibleName("Verification report");
    receipts.setName("operationReceipts");
    var label = Ui.label("Applied change to open", "text-secondary");
    label.setLabelFor(receipts);
    var receiptRow = Ui.row(px("space-8"), label, receipts);
    var contents =
        Ui.stack(px("space-8"), new JScrollPane(runs), new JScrollPane(report), receiptRow);
    heading("Review saved operations").body(contents).initialFocus(runs).cancelByDefault();
    showPlan.setName("operationShowPlan");
    openReceipt.setName("operationOpenReceipt");
    secondary(showPlan, openReceipt);
    runs.addListSelectionListener(event -> {
      if (!event.getValueIsAdjusting()) showSelected();
    });
    showPlan.addActionListener(event -> {
      var selected = runs.getSelectedValue();
      if (selected == null || selected.operation().plan() == null || !owner.isDisplayable()) return;
      dismiss();
      // The normal inspector reads this exact ID and explains if its files are missing.
      owner.selectStoredPlan(selected.operation().plan());
    });
    openReceipt.addActionListener(event -> {
      if (!(receipts.getSelectedItem() instanceof ReceiptLink link) || !owner.isDisplayable())
        return;
      dismiss();
      owner.openReceipt(link.id());
    });
    if (!saved.isEmpty()) runs.setSelectedIndex(0);
    else showSelected();
  }

  private JList<State> historyPicker() {
    var list = new JList<>(history);
    list.setName("operationHistory");
    list.getAccessibleContext().setAccessibleName("World operations, newest first");
    list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    list.setVisibleRowCount(Math.min(4, history.size()));
    var renderer = new DefaultListCellRenderer();
    list.setCellRenderer((items, state, index, selected, focus) ->
        renderer.getListCellRendererComponent(
            items, OperationResultText.label(state.operation()), index, selected, focus));
    return list;
  }

  /// Only the newest run in the open list can still advance. Keep the selection and links stable.
  void update(State state) {
    if (history.isEmpty() || history.firstElement().operation() != state.operation()) return;
    history.set(0, state);
    if (runs.getSelectedIndex() == 0) showReport(state);
  }

  private void showSelected() {
    var selected = runs.getSelectedValue();
    receipts.removeAllItems();
    if (selected != null) putReceiptLinks(selected.operation());
    showReport(selected);
    boolean hasPlan = selected != null && selected.operation().plan() != null;
    showPlan.setEnabled(hasPlan);
    showPlan.setToolTipText(hasPlan ? null : "The saved result has no plan ID.");
    boolean hasReceipts = receipts.getItemCount() > 0;
    receipts.setEnabled(hasReceipts);
    openReceipt.setEnabled(hasReceipts);
    openReceipt.setToolTipText(
        hasReceipts ? null : "No saved record is available for this operation.");
  }

  private void showReport(State state) {
    if (state == null) report.setText("");
    else {
      String note =
          runs.getSelectedIndex() > 0 && OperationFollowThrough.pending(state)
              ? "The workspace retry applies to the newest run. This run shows its last saved status.\n\n"
              : "";
      report.setText(note + OperationResultText.verification(state));
    }
    report.setCaretPosition(0);
  }

  private void putReceiptLinks(Operation operation) {
    if (operation.reversals().isEmpty()) {
      for (String id : operation.receipts())
        receipts.addItem(new ReceiptLink(id, operation.apply() ? id : "Reversal · " + id));
    } else {
      for (var pair : operation.reversals()) {
        receipts.addItem(new ReceiptLink(pair.id(), "Reversal · " + pair.id()));
        receipts.addItem(new ReceiptLink(pair.rollsBack(), "Original Apply · " + pair.rollsBack()));
      }
    }
  }

  private record ReceiptLink(String id, String label) {
    @Override
    public String toString() {
      return label;
    }
  }
}
