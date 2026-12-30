package org.assemblyengine.studio.workspace.plan;

import java.awt.Component;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;
import javax.swing.JDialog;
import javax.swing.JTextField;
import org.assemblyengine.studio.cli.CheckEvidence;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.jspecify.annotations.Nullable;

final class CheckEvidencePanel extends LocalCommandPanel {
  interface Run extends LocalCommandPanel.Run {}

  // The superclass constructor calls addFields, which sets these.
  @SuppressWarnings("NullAway.Init")
  private JTextField receipt, snapshot;

  private @Nullable CommandDefaults defaults;

  static JDialog show(
      Component parent,
      Path site,
      LocalCommandRuns owner,
      WorkspaceEngine engines,
      CommandForm.Selection selection) {
    return showDialog(
        parent,
        "Check applied change",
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
        "Check a completed Apply against a later world snapshot.",
        "Compare the applied change with a world snapshot fetched after Apply, covering the same area. This reads saved files only, so it cannot confirm the server’s current state.",
        "Check applied change",
        "Cancel");
  }

  @Override
  protected void addFields(FormLayout.Form form) {
    receipt = targetField(form, "Applied change", "checkEvidenceReceipt");
    snapshot = choiceField(form, "World snapshot fetched after Apply", "checkEvidenceSnapshot");
  }

  @Override
  protected void applyDefaults(CommandDefaults defaults) {
    this.defaults = defaults;
    targetPicker(receipt, defaults.receipts().forCheck());
    pick(snapshot, defaults.snapshots());
  }

  @Override
  protected @Nullable String inputProblem() {
    if (receipt == null || defaults == null) return null;
    return defaults.receipts().checkRefusal(receipt.getText());
  }

  @Override
  protected String effect(List<Invocation> frozen) {
    return "Studio will compare applied change "
        + CommandDefaults.shortId(receipt.getText())
        + " with world snapshot "
        + shortSelector(snapshot.getText())
        + (scope().world() == null ? "" : " in " + scope().label())
        + ". It reads saved files only and does not contact a server.";
  }

  @Override
  protected Invocation invocation() {
    if (receipt.getText().isBlank())
      throw new IllegalArgumentException("Choose an applied change to check.");
    if (snapshot.getText().isBlank())
      throw new IllegalArgumentException("Choose a world snapshot fetched after Apply.");
    return CheckEvidence.invocation(executablePath(), site(), receipt.getText(), snapshot.getText())
        .inWorld(scope().inspection());
  }

  @Override
  protected LocalCommandRuns.Entry submit(List<Invocation> frozen) {
    var selected = selectedArtifact();
    if (!selected.id().equals(frozen.getFirst().arguments().get(2)))
      throw new IllegalArgumentException(CommandForm.CHECK.selectionChangedReason());
    return submit(frozen, () -> CommandForm.CHECK.recheck(selected));
  }
}
