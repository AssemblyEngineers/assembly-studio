package org.assemblyengine.studio.workspace.plan;

import com.formdev.flatlaf.FlatClientProperties;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JTextField;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.PlanGeneration;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.LatestRead;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.command.SiteArtifactReads;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

public final class PlanGenerationPanel extends LocalCommandPanel {
  private static final String CREATE_PLAN_INTRO =
      "Create a plan from saved design files and the world snapshot. This saves local plan files and"
          + " protections without contacting a server or changing the world.";
  private static final String OPEN_PLAN_INTRO =
      "Keep these choices to verify and open the saved plan.";

  interface Run extends LocalCommandPanel.Run {}

  /// The inputs of a plan that was made, which Save and plan with last settings uses again.
  ///
  /// @param snapshot the world snapshot's digest
  /// @param registry the block list's digest
  /// @param stage the maximum cells per stage, or blank for one stage
  public record Settings(String snapshot, String registry, String stage) {
    CommandFlow.Inputs inputs() {
      return CommandFlow.Inputs.fromSelectors(snapshot, registry);
    }

    static Settings from(Invocation plan) {
      var arguments = plan.arguments();
      return new Settings(
          arguments.get(3),
          arguments.get(5),
          arguments.contains("--stage") ? arguments.getLast() : "");
    }

    public boolean matches(CommandDefaults available) {
      return snapshot.equals(available.snapshots().preferred())
          && registry.equals(available.registries().preferred());
    }
  }

  private BiConsumer<Settings, LocalCommandRuns.Entry> submitted = (settings, entry) -> {};
  private final LatestRead reuse = new LatestRead();
  private final Set<PlanOptions.Match> unavailableMatches = new HashSet<>();
  private PlanOptions.@Nullable Match offeredMatch;
  private @Nullable PlanOptions options;
  private @Nullable Function<Settings, PlanOptions.@Nullable Match> findMatch;
  private @Nullable Supplier<@Nullable String> stagingRefusal;
  private @Nullable BiConsumer<SiteState.Planned, SiteArtifactReads.PlanDisplay> openPlan;
  private @Nullable BooleanSupplier repeatAdmission;
  private @Nullable Supplier<@Nullable String> settlement;

  // The superclass constructor calls addFields, which sets these.
  @SuppressWarnings("NullAway.Init")
  private JTextField snapshot;

  @SuppressWarnings("NullAway.Init")
  private JTextField registry;

  @SuppressWarnings("NullAway.Init")
  private JTextField stage;

  private final JButton createPlan;

  @SuppressWarnings("NullAway.Init")
  private JButton openSaved;

  @SuppressWarnings("NullAway.Init")
  private Prose snapshotHint, registryHint, stageHint;

  PlanGenerationPanel(Path site, Supplier<Run> runs, Runnable closeDialog) {
    this(site, runs, closeDialog, 120_000);
  }

  PlanGenerationPanel(Path site, Runnable closeDialog) {
    this(SiteScope.legacy(site), closeDialog);
  }

  PlanGenerationPanel(SiteScope scope, Runnable closeDialog) {
    this(
        scope.root(),
        () -> {
          var plan = new PlanGeneration(scope.inspection());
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
        CREATE_PLAN_INTRO,
        "Create plan",
        "Cancel");
    // The superclass has made the Create plan button, which is its default.
    createPlan = Objects.requireNonNull(defaultButton());
  }

  @Override
  protected void addFields(FormLayout.Form form) {
    snapshot = choiceField(form, "World snapshot", "planGenerationSnapshot", "");
    registry = choiceField(form, "Block list", "planGenerationRegistry", "");
    stage = newField("planGenerationStage");
    stage.putClientProperty(FlatClientProperties.PLACEHOLDER_TEXT, "e.g. 25000");
    form.field("Maximum cells per stage (optional)", stage, "");
    // Each of the three rows was just added with a hint.
    snapshotHint = Objects.requireNonNull(form.hintAt(0, 0));
    registryHint = Objects.requireNonNull(form.hintAt(1, 0));
    stageHint = Objects.requireNonNull(form.hintAt(2, 0));
    snapshotHint.setName("planGenerationSnapshotHint");
    registryHint.setName("planGenerationRegistryHint");
    stageHint.setName("planGenerationStageHint");
    openSaved = Buttons.primary("Open saved plan");
    openSaved.setName("planGenerationOpenSaved");
    openSaved.addActionListener(e -> openSavedPlan());
  }

  @Override
  protected String effect(List<Invocation> frozen) {
    var text =
        "Studio will create a plan of the saved design in "
            + (scope().world() == null ? siteName() : scope().label())
            + ", using world snapshot "
            + shortSelector(snapshot.getText())
            + " and block list "
            + shortSelector(registry.getText())
            + (scope().world() == null
                ? ". The plan is saved in this site."
                : ". The plan is saved under .ae-world/plans.")
            + " No server is contacted and the world is not"
            + " changed.";
    return stage.getText().isBlank()
        ? text
        : text + " The plan is split into stages of at most " + stage.getText() + " cells.";
  }

  @Override
  protected void applyDefaults(CommandDefaults defaults) {
    pick(snapshot, defaults.snapshots());
    pick(registry, defaults.registries());
  }

  @Override
  protected @Nullable String inputProblem() {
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
    showPlanAction(savedMatch());
    if (snapshotProblem != null && registryProblem != null)
      return "Fetch a world snapshot and block list before planning.";
    if (snapshotProblem != null) return snapshotProblem;
    if (registryProblem != null) return registryProblem;
    if (badLimit) return "Correct the maximum cells per stage.";
    return offeredMatch != null ? "These choices match a saved plan." : null;
  }

  private PlanOptions.@Nullable Match savedMatch() {
    if (options == null || findMatch == null) return null;
    var match = findMatch.apply(settings());
    return unavailableMatches.contains(match) ? null : match;
  }

  private void showPlanAction(PlanOptions.@Nullable Match match) {
    if (options == null) return;
    if (!Objects.equals(offeredMatch, match)) reuse.cancel();
    offeredMatch = match;
    openSaved.setEnabled(!reuse.pending());
    var action = match == null ? createPlan : openSaved;
    if (defaultButton() == action) return;
    var intro = match == null ? CREATE_PLAN_INTRO : OPEN_PLAN_INTRO;
    var text = Objects.requireNonNull(introText()); // The constructor gave an intro.
    text.setText(intro);
    text.getAccessibleContext().setAccessibleName(intro);
    primary(action);
    var root = getRootPane();
    if (root != null) root.setDefaultButton(action);
  }

  private static @Nullable String digestProblem(JTextField field, String missing) {
    if (field.getText().isBlank()) return missing;
    return field.getText().matches("(?:sha256:)?[0-9a-f]{1,64}")
        ? null
        : "Enter the saved file’s digest.";
  }

  /// Calls `listener` with the inputs of each plan this form starts and its run.
  void settlement(Supplier<@Nullable String> reason) {
    settlement = reason;
  }

  void onSubmitted(BiConsumer<Settings, LocalCommandRuns.Entry> listener) {
    submitted = listener;
  }

  /// Fills the form with earlier settings and requests one submission of the shown command.
  ///
  /// @return whether the form had a command to submit
  public boolean repeat(Settings settings, BooleanSupplier admission) {
    fill(settings);
    repeatAdmission = admission;
    try {
      return startShown();
    } finally {
      repeatAdmission = null;
    }
  }

  void changeStaging(
      PlanOptions options,
      Function<Settings, PlanOptions.@Nullable Match> findMatch,
      Supplier<@Nullable String> refusal,
      BiConsumer<SiteState.Planned, SiteArtifactReads.PlanDisplay> open) {
    this.options = options;
    this.findMatch = findMatch;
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
    var match = offeredMatch;
    if (reuse.pending() || match == null || options == null || stagingRefusal == null) return;
    var refusal = stagingRefusal.get();
    if (refusal != null) {
      showInputProblem(refusal);
      return;
    }
    if (!match.equals(savedMatch())) {
      selectionChanged();
      return;
    }
    openSaved.setEnabled(false);
    var origin = options.target();
    reuse.start(
        () -> match.inspect(origin),
        plan -> finishReuse(match, plan),
        failure -> finishReuse(match, null));
  }

  private void finishReuse(PlanOptions.Match match, SiteArtifactReads.@Nullable PlanDisplay plan) {
    // openSavedPlan starts this read only with all that changeStaging sets.
    var refusal = Objects.requireNonNull(stagingRefusal).get();
    if (refusal == null && !match.equals(savedMatch())) refusal = PlanOptions.CHANGED;
    if (refusal != null) {
      selectionChanged();
      showInputProblem(refusal);
      return;
    }
    if (plan == null) {
      unavailableMatches.add(match);
      selectionChanged();
      showInputProblem(
          match.target().equals(Objects.requireNonNull(options).target())
              ? PlanOptions.CHANGED
              : "This saved plan could not be opened. Review the command to create a plan.");
      return;
    }
    dismiss();
    Objects.requireNonNull(openPlan).accept(match.confirmation(), plan);
  }

  void reuseDeliveryForTest(Consumer<Runnable> delivery) {
    reuse.deliveryForTest(delivery);
  }

  @Override
  protected LocalCommandRuns.Entry submit(List<Invocation> frozen) {
    var entry = options == null ? super.submit(frozen) : submit(frozen, this::recheckStagingTarget);
    if (entry != null) submitted.accept(Settings.from(frozen.getFirst()), entry);
    return entry;
  }

  @Override
  protected void prepareSubmission(
      List<Invocation> frozen,
      BiConsumer<LocalCommandRuns.@Nullable Entry, @Nullable PreparationProblem> done) {
    // Preparing the form can deliver Swing listeners. Check the live design after freezing the
    // command, while this submission still belongs to the original Repeat request.
    if (repeatAdmission != null && (!acceptingSubmission() || !repeatAdmission.getAsBoolean())) {
      dismiss();
      done.accept(null, null);
      return;
    }
    var refusal = settlement == null ? null : settlement.get();
    if (refusal == null && stagingRefusal != null) refusal = stagingRefusal.get();
    if (refusal == null) super.prepareSubmission(frozen, done);
    else done.accept(null, new PreparationProblem(refusal, null));
  }

  private @Nullable String recheckStagingTarget() {
    // submit passes this check only for a form that changes staging.
    var target = Objects.requireNonNull(options).target();
    return CommandForm.PLAN.recheck(target) == null ? null : PlanOptions.CHANGED;
  }

  @Override
  protected Invocation invocation() {
    var choices = settings();
    return PlanGeneration.invocation(
        executablePath(),
        site(),
        choices.snapshot(),
        choices.registry(),
        choices.stage(),
        scope().world());
  }

  @Override
  public void close() {
    reuse.close();
    super.close();
  }
}
