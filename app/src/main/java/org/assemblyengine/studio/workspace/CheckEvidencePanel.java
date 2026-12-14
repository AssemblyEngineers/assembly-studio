package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;
import javax.swing.JDialog;
import javax.swing.JTextField;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.cli.CheckEvidence;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.ui.FormLayout;

final class CheckEvidencePanel extends LocalCommandPanel {
  interface Run extends LocalCommandPanel.Run {}

  private JTextField receipt;
  private JTextField snapshot;
  private CommandDefaults defaults;

  static JDialog show(
      Component parent,
      Path site,
      LocalCommandRuns owner,
      WorkspaceEngine engines,
      CommandForm.Selection selection) {
    return showDialog(
        parent,
        "Check receipt",
        withEngine(
            withOwner(withSelection(new CheckEvidencePanel(site, () -> {}), selection), owner),
            engines));
  }

  CheckEvidencePanel(Path site, Supplier<Run> runs, Runnable closeDialog) {
    this(site, runs, closeDialog, 120_000);
  }

  CheckEvidencePanel(Path site, Runnable closeDialog) {
    this(
        site,
        () -> {
          var check = new CheckEvidence();
          return new Run() {
            public CommandReport run(Invocation invocation) {
              return check.run(invocation);
            }

            public void cancel() {
              check.cancel();
            }
          };
        },
        closeDialog);
  }

  CheckEvidencePanel(Path site, Supplier<Run> runs, Runnable closeDialog, int deadlineMillis) {
    super(
        Risk.ORDINARY,
        site,
        runs,
        closeDialog,
        deadlineMillis,
        "checkEvidence",
        "Check this receipt against a later world snapshot.",
        "Compare the receipt with a world snapshot fetched after Apply, covering the same area. This reads saved files only, so it cannot confirm the server's current state.",
        "Check receipt",
        "Cancel");
  }

  @Override
  protected void addFields(FormLayout.Form form) {
    receipt = targetField(form, "Receipt", "checkEvidenceReceipt");
    snapshot = choiceField(form, "World snapshot fetched after Apply", "checkEvidenceSnapshot");
  }

  @Override
  protected void applyDefaults(CommandDefaults defaults) {
    this.defaults = defaults;
    targetPicker(receipt, defaults.receipts().forCheck());
    pick(snapshot, defaults.snapshots());
  }

  @Override
  protected String inputProblem() {
    if (receipt == null || defaults == null) return null;
    String chosen = receipt.getText().strip();
    if (chosen.isEmpty() || defaults.receipts().checkable(chosen)) return null;
    return CommandDefaults.shortId(chosen)
        + " is a rollback receipt. "
        + CommandDefaults.NOT_CHECKABLE;
  }

  @Override
  protected Invocation invocation() {
    if (receipt.getText().isBlank())
      throw new IllegalArgumentException("Choose a receipt to check.");
    if (snapshot.getText().isBlank())
      throw new IllegalArgumentException("Choose a world snapshot fetched after Apply.");
    return CheckEvidence.invocation(
        executablePath(), site(), receipt.getText(), snapshot.getText());
  }

  @Override
  protected LocalCommandRuns.Entry submit(List<Invocation> frozen) {
    var selected = selectedArtifact();
    if (selected.version() == null) return super.submit(frozen);
    return submit(
        frozen,
        () -> {
          var current = ReceiptInspection.inspect(selected.site(), selected.id());
          return selected.changed(current.version())
              ? CommandForm.CHECK.selectionChangedReason()
              : null;
        });
  }
}
