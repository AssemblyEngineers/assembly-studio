package org.assemblyengine.studio.workspace;

import com.formdev.flatlaf.FlatClientProperties;
import java.awt.Component;
import java.nio.file.Path;
import java.util.function.Supplier;
import javax.swing.JDialog;
import javax.swing.JTextField;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.PlanGeneration;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Prose;

final class PlanGenerationPanel extends LocalCommandPanel {
  interface Run extends LocalCommandPanel.Run {}

  /// The inputs of a plan that was made, which Save and plan with last settings uses again.
  ///
  /// @param snapshot the world snapshot's digest
  /// @param registry the block list's digest
  /// @param stage the maximum cells per stage, or blank for one stage
  record Settings(String snapshot, String registry, String stage) {
    boolean matches(CommandDefaults available) {
      return snapshot.equals(available.snapshot()) && registry.equals(available.registry());
    }
  }

  private java.util.function.BiConsumer<Settings, LocalCommandRuns.Entry> submitted =
      (settings, entry) -> {};

  private JTextField snapshot;
  private JTextField registry;
  private JTextField stage;
  private Prose snapshotHint, registryHint, stageHint;

  static JDialog show(
      Component parent,
      Path site,
      LocalCommandRuns owner,
      WorkspaceEngine engines,
      CommandDefaults defaults) {
    return showDialog(
        parent,
        "Create plan",
        withEngine(
            withOwner(withDefaults(new PlanGenerationPanel(site, () -> {}), defaults), owner),
            engines));
  }

  PlanGenerationPanel(Path site, Supplier<Run> runs, Runnable closeDialog) {
    this(site, runs, closeDialog, 120_000);
  }

  PlanGenerationPanel(Path site, Runnable closeDialog) {
    this(
        site,
        () -> {
          var plan = new PlanGeneration();
          return new Run() {
            public CommandReport run(Invocation invocation) {
              return plan.run(invocation);
            }

            public void cancel() {
              plan.cancel();
            }
          };
        },
        closeDialog);
  }

  PlanGenerationPanel(Path site, Supplier<Run> runs, Runnable closeDialog, int deadlineMillis) {
    super(
        Risk.ORDINARY,
        site,
        runs,
        closeDialog,
        deadlineMillis,
        "planGeneration",
        "Choose the world data for the new plan.",
        "Create a plan from saved design files and the world snapshot. This saves local plan files and protections without contacting a server or changing the world.",
        "Create plan",
        "Cancel");
  }

  @Override
  protected void addFields(FormLayout.Form form) {
    snapshot = choiceField(form, "World snapshot", "planGenerationSnapshot", "");
    registry = choiceField(form, "Block list", "planGenerationRegistry", "");
    stage = newField("planGenerationStage");
    stage.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, "e.g. 25000");
    form.field("Maximum cells per stage (optional)", stage, "");
    snapshotHint = form.hintAt(0, 0);
    registryHint = form.hintAt(1, 0);
    stageHint = form.hintAt(2, 0);
    snapshotHint.setName("planGenerationSnapshotHint");
    registryHint.setName("planGenerationRegistryHint");
    stageHint.setName("planGenerationStageHint");
  }

  @Override
  protected void applyDefaults(CommandDefaults defaults) {
    pick(snapshot, defaults.snapshots(), defaults.snapshot());
    pick(registry, defaults.registries(), defaults.registry());
  }

  @Override
  protected String inputProblem() {
    String snapshotProblem = digestProblem(snapshot, "Fetch a world snapshot first.");
    String registryProblem = digestProblem(registry, "Fetch a block list first.");
    var limit = stage.getText();
    boolean badLimit =
        !limit.isBlank()
            && (!limit.matches("[1-9][0-9]{0,6}") || Long.parseLong(limit) > 2_000_000);
    inputHint(
        snapshotHint,
        snapshot,
        snapshotProblem,
        !snapshot.getText().isBlank() && snapshotProblem != null);
    inputHint(
        registryHint,
        registry,
        registryProblem,
        !registry.getText().isBlank() && registryProblem != null);
    inputHint(
        stageHint,
        stage,
        badLimit
            ? "Enter a whole number from 1 to 2,000,000 without commas."
            : "Enter 1 to 2,000,000 cells without commas. Leave blank for a single stage.",
        badLimit);
    if (snapshotProblem != null && registryProblem != null)
      return "Fetch a world snapshot and block list before planning.";
    if (snapshotProblem != null) return snapshotProblem;
    if (registryProblem != null) return registryProblem;
    return badLimit ? "Correct the maximum cells per stage." : null;
  }

  private static String digestProblem(JTextField field, String missing) {
    if (field.getText().isBlank()) return missing;
    return field.getText().matches("(?:sha256:)?[0-9a-f]{1,64}")
        ? null
        : "Enter the saved file's digest.";
  }

  /// Calls `listener` with the inputs of each plan this form starts and its run.
  void onSubmitted(java.util.function.BiConsumer<Settings, LocalCommandRuns.Entry> listener) {
    submitted = listener;
  }

  /// Fills the form with earlier settings and starts the plan when they make a command.
  ///
  /// @return whether the plan was started; when not, the form says why
  boolean repeat(Settings settings) {
    snapshot.setText(settings.snapshot());
    registry.setText(settings.registry());
    stage.setText(settings.stage());
    return startShown();
  }

  @Override
  protected LocalCommandRuns.Entry submit(java.util.List<Invocation> frozen) {
    var entry = super.submit(frozen);
    if (entry != null)
      submitted.accept(
          new Settings(snapshot.getText(), registry.getText(), stage.getText().strip()), entry);
    return entry;
  }

  @Override
  protected Invocation invocation() {
    return PlanGeneration.invocation(
        executablePath(), site(), snapshot.getText(), registry.getText(), stage.getText());
  }
}
