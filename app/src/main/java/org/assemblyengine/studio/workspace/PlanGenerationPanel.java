package org.assemblyengine.studio.workspace;

import com.formdev.flatlaf.FlatClientProperties;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JTextField;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.PlanGeneration;
import org.assemblyengine.studio.ui.Buttons;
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
    CommandFlow.Inputs inputs() {
      return CommandFlow.Inputs.fromSelectors(snapshot, registry);
    }

    static Settings from(Invocation plan) {
      var arguments = plan.arguments();
      return new Settings(
          arguments.get(3), arguments.get(5), arguments.size() == 8 ? arguments.get(7) : "");
    }

    boolean matches(CommandDefaults available) {
      return snapshot.equals(available.snapshots().preferred())
          && registry.equals(available.registries().preferred());
    }
  }

  private BiConsumer<Settings, LocalCommandRuns.Entry> submitted = (settings, entry) -> {};
  private final LatestRead reuse = new LatestRead();
  private PlanOptions options;
  private Supplier<String> stagingRefusal;
  private Consumer<SiteArtifactReads.PlanDisplay> openPlan;

  private JTextField snapshot;
  private JTextField registry;
  private JTextField stage;
  private final JButton createPlan;
  private JButton openSaved;
  private Prose snapshotHint, registryHint, stageHint;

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
    createPlan = defaultButton();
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
    openSaved = Buttons.primary("Open saved plan");
    openSaved.setName("planGenerationOpenSaved");
    openSaved.addActionListener(e -> openSavedPlan());
  }

  @Override
  protected void applyDefaults(CommandDefaults defaults) {
    pick(snapshot, defaults.snapshots());
    pick(registry, defaults.registries());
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
    boolean matching = options != null && options.matches(settings());
    showPlanAction(matching);
    if (snapshotProblem != null && registryProblem != null)
      return "Fetch a world snapshot and block list before planning.";
    if (snapshotProblem != null) return snapshotProblem;
    if (registryProblem != null) return registryProblem;
    if (badLimit) return "Correct the maximum cells per stage.";
    return matching ? "A saved plan already uses these inputs." : null;
  }

  private void showPlanAction(boolean matching) {
    if (options == null) return;
    if (!matching) reuse.cancel();
    openSaved.setEnabled(!reuse.pending());
    var action = matching ? openSaved : createPlan;
    if (defaultButton() == action) return;
    primary(action);
    var root = getRootPane();
    if (root != null) root.setDefaultButton(action);
  }

  private static String digestProblem(JTextField field, String missing) {
    if (field.getText().isBlank()) return missing;
    return field.getText().matches("(?:sha256:)?[0-9a-f]{1,64}")
        ? null
        : "Enter the saved file's digest.";
  }

  /// Calls `listener` with the inputs of each plan this form starts and its run.
  void onSubmitted(BiConsumer<Settings, LocalCommandRuns.Entry> listener) {
    submitted = listener;
  }

  /// Fills the form with earlier settings and starts the plan when they make a command.
  ///
  /// @return whether the plan was started; when not, the form says why
  boolean repeat(Settings settings) {
    fill(settings);
    return startShown();
  }

  void changeStaging(
      PlanOptions options, Supplier<String> refusal, Consumer<SiteArtifactReads.PlanDisplay> open) {
    this.options = options;
    stagingRefusal = refusal;
    openPlan = open;
    heading("Choose the maximum cells per stage.");
    initialFocus(stage);
    fill(options.defaults());
  }

  private void fill(Settings settings) {
    snapshot.setText(settings.snapshot());
    registry.setText(settings.registry());
    stage.setText(settings.stage());
  }

  private Settings settings() {
    var limit = stage.getText();
    return new Settings(snapshot.getText(), registry.getText(), limit.isBlank() ? "" : limit);
  }

  private void openSavedPlan() {
    if (reuse.pending() || !options.matches(settings())) return;
    var refusal = stagingRefusal.get();
    if (refusal != null) {
      showInputProblem(refusal);
      return;
    }
    openSaved.setEnabled(false);
    reuse.start(options::inspectMatch, this::finishReuse, failure -> finishReuse(null));
  }

  private void finishReuse(SiteArtifactReads.PlanDisplay plan) {
    openSaved.setEnabled(true);
    var refusal = plan == null ? PlanOptions.CHANGED : stagingRefusal.get();
    if (refusal != null) {
      showInputProblem(refusal);
      return;
    }
    dismiss();
    openPlan.accept(plan);
  }

  @Override
  protected LocalCommandRuns.Entry submit(List<Invocation> frozen) {
    var entry = options == null ? super.submit(frozen) : submit(frozen, this::recheckStagingTarget);
    if (entry != null) submitted.accept(Settings.from(frozen.getFirst()), entry);
    return entry;
  }

  @Override
  protected void prepareSubmission(
      List<Invocation> frozen, BiConsumer<LocalCommandRuns.Entry, PreparationProblem> done) {
    var refusal = options == null ? null : stagingRefusal.get();
    if (refusal == null) super.prepareSubmission(frozen, done);
    else done.accept(null, new PreparationProblem(refusal, null));
  }

  private String recheckStagingTarget() {
    return CommandForm.PLAN.recheck(options.target()) == null ? null : PlanOptions.CHANGED;
  }

  @Override
  protected Invocation invocation() {
    var choices = settings();
    return PlanGeneration.invocation(
        executablePath(), site(), choices.snapshot(), choices.registry(), choices.stage());
  }

  @Override
  void close() {
    reuse.close();
    super.close();
  }
}
