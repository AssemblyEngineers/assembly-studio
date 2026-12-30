package org.assemblyengine.studio.workspace.plan;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.event.KeyEvent;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.cli.RenderGeneration;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Banner;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.command.ArchiveSelection;
import org.assemblyengine.studio.workspace.command.ArchiveSelection.Checked;
import org.assemblyengine.studio.workspace.command.ArchiveSelection.Decision;
import org.assemblyengine.studio.workspace.command.ArchiveSelection.Eligibility;
import org.assemblyengine.studio.workspace.command.ArchiveSelection.Surface;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandPickers;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.assemblyengine.studio.workspace.command.FileBrowser;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.preview.SceneAssets;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.jspecify.annotations.Nullable;

final class RenderAllPanel extends LocalCommandPanel {
  private static final Pattern PLAN_ID = Pattern.compile("p-[0-9a-f]{16}");
  private static final String ALL_VIEWS = "All views";
  // Each saved view contributes one command to a batch.
  private static final int MAX_SAVED_VIEWS = 64;

  private record PreparedViews(
      PlanInspection.Manifest manifest, @Nullable String version, @Nullable String game) {
    boolean matches(PlanInspection.@Nullable Result current) {
      return current != null
          && manifest.equals(current.manifest())
          && Objects.equals(version, current.version());
    }
  }

  private record ReviewedArchive(String argument, Checked archive) {}

  // The superclass constructor calls addFields, which sets these and the widgets marked below.
  @SuppressWarnings("NullAway.Init")
  private JTextField plan, assets;

  @SuppressWarnings("NullAway.Init")
  private JComboBox<String> image;

  @SuppressWarnings("NullAway.Init")
  private JComboBox<String> view;

  private FileBrowser archiveBrowser = FileBrowser.CHOOSERS;
  private @Nullable SceneAssets archiveChoices;
  private boolean standaloneArchives;
  private Runnable unsubscribeArchives = () -> {};
  private Runnable cancelArchiveCheck = () -> {};
  private boolean checkingArchive;
  private @Nullable Decision archiveDecision;
  private @Nullable ReviewedArchive reviewedArchive;
  private SceneAssets.@Nullable WriteProblem shownArchiveProblem;

  @SuppressWarnings("NullAway.Init")
  private StudioPanel archiveSaveNotice;

  private boolean autoLoad;

  @SuppressWarnings("NullAway.Init")
  private JButton load;

  @SuppressWarnings("NullAway.Init")
  private Prose discovery;

  @SuppressWarnings("NullAway.Init")
  private Prose archiveHint, outputFiles;

  private @Nullable PreparedViews prepared;
  private long generation;
  private boolean disposed;
  private final BiFunction<Path, String, PlanInspection.Result> inspect;
  private final Function<List<Invocation>, LocalCommandRuns.BatchRun> batches;

  static JDialog show(
      Component parent,
      Path site,
      LocalCommandRuns owner,
      WorkspaceEngine engines,
      CommandForm.Selection selection,
      @Nullable SceneAssets siteArchives) {
    var panel = new RenderAllPanel(site, () -> {});
    if (siteArchives != null) panel.shareArchiveChoice(siteArchives);
    return showDialog(
        parent, "Render", withEngine(withOwner(withSelection(panel, selection), owner), engines));
  }

  RenderAllPanel(Path site, Runnable closeDialog) {
    this(
        site,
        closeDialog,
        PlanInspection::inspect,
        frozen -> {
          var batch = new RenderBatch(frozen);
          return new LocalCommandRuns.BatchRun() {
            public List<Invocation> invocations() {
              return frozen;
            }

            public RenderBatch.Result run(LocalCommandRuns.Entry progress) {
              return batch.run(progress::renderProgress);
            }

            public void cancel() {
              batch.cancel();
            }
          };
        });
  }

  RenderAllPanel(
      Path site,
      Runnable closeDialog,
      BiFunction<Path, String, PlanInspection.Result> inspect,
      Function<List<Invocation>, LocalCommandRuns.BatchRun> batches) {
    super(
        Risk.ORDINARY,
        site,
        () -> {
          throw new IllegalStateException("Batch runner required.");
        },
        closeDialog,
        120_000,
        "renderAll",
        "Choose the plan and views to render.",
        "Create images of one saved view or all views in this plan. Rendering saves local files"
            + " without contacting a server or changing the world.",
        "Render",
        "Cancel render");
    this.inspect = Objects.requireNonNull(inspect);
    this.batches = Objects.requireNonNull(batches);
  }

  @Override
  protected void addFields(FormLayout.Form form) {
    plan = targetField(form, "Plan", "renderAllPlan");
    assets = newField("renderAllAssets");
    var archiveLabel = "Asset archive";
    form.field(archiveLabel, CommandPickers.fileField(assets, archiveLabel), "");
    archiveHint = Objects.requireNonNull(form.hintAt(1, 0)); // Its hint is empty.
    archiveHint.setName("renderAllArchiveHint");
    archiveSaveNotice = new StudioPanel(new BorderLayout());
    archiveSaveNotice.setOpaque(false);
    archiveSaveNotice.setVisible(false);
    form.full(archiveSaveNotice);
    view = new JComboBox<>(new String[] {ALL_VIEWS});
    view.setName("renderAllView");
    registerInput(view);
    load = Buttons.secondary("Refresh views");
    load.setName("renderAllLoad");
    load.setMnemonic(KeyEvent.VK_L);
    load.addActionListener(event -> loadViews());
    registerInput(load);
    form.field("View", FormLayout.inline(view, load));
    discovery = Prose.small("Choose a saved plan.", "text-secondary");
    discovery.setName("renderAllDiscovery");
    discovery.getAccessibleContext().setAccessibleName("Saved views");
    form.full(discovery);
    image = new JComboBox<>(new String[] {"change", "before", "after"});
    image.setName("renderAllImage");
    registerInput(image);
    form.field("Image", image);
    outputFiles = Prose.mono("", "text-primary");
    outputFiles.setFont(StudioTheme.font("code-small"));
    outputFiles.setName("renderAllOutputs");
    outputFiles.getAccessibleContext().setAccessibleName("Render output files");
    form.field("Render output files", outputFiles);
    CommandPickers.onTargetVersionChanged(plan, this::invalidateViews);
    plan.getDocument()
        .addDocumentListener(
            new DocumentListener() {
              public void insertUpdate(DocumentEvent event) {
                invalidateViews();
              }

              public void removeUpdate(DocumentEvent event) {
                invalidateViews();
              }

              public void changedUpdate(DocumentEvent event) {
                invalidateViews();
              }
            });
  }

  private void invalidateViews() {
    if (checkingArchive) {
      cancelArchiveCheck.run();
      checkingArchive = false;
      archiveDecision = Decision.refuse("The selected plan changed. Choose the archive again.");
    }
    generation++;
    prepared = null;
    discovery.setText("Load views from the saved plan.");
    selectionChanged();
    if (autoLoad)
      SwingUtilities.invokeLater(() -> {
        if (!disposed && hasPlanId(plan.getText())) loadViews();
      });
  }

  private void loadViews() {
    if (disposed || !load.isEnabled()) return;
    var selected = selectedArtifact();
    if (!hasPlanId(selected.id())) {
      invalidateViews();
      discovery.setText("Choose a saved plan.");
      return;
    }
    long request = ++generation;
    prepared = null;
    load.setEnabled(false);
    discovery.setText("Loading saved views…");
    selectionChanged();
    Thread.ofVirtual()
        .name("studio-render-views")
        .start(() -> {
          var result = inspectViews(selected.id());
          SwingUtilities.invokeLater(() -> publishViews(request, selected, result));
        });
  }

  private PlanInspection.@Nullable Result inspectPlan(String selected) {
    var world = scope().world();
    return world == null
        ? inspect.apply(site(), selected)
        : PlanInspection.inspect(world, selected);
  }

  private @Nullable PreparedViews inspectViews(String selected) {
    try {
      var result = inspectPlan(selected);
      if (result == null || result.manifest() == null) return null;
      var manifest = result.manifest();
      var world = scope().world();
      var game =
          (world == null
                  ? PlanInspection.registryGame(site(), manifest)
                  : PlanInspection.registryGame(world, manifest))
              .orElse(null);
      var provenance = manifest.provenance();
      if (game == null && provenance != null && provenance.registry() != null) return null;
      return new PreparedViews(manifest, result.version(), game);
    } catch (RuntimeException failure) {
      return null;
    }
  }

  private void publishViews(long request, CommandTarget selected, @Nullable PreparedViews result) {
    if (disposed) return;
    // A changed selection can start a new read only after the previous one releases the loader.
    load.setEnabled(true);
    if (generation != request || !selected.equals(selectedArtifact())) {
      if (autoLoad && hasPlanId(plan.getText())) loadViews();
      return;
    }
    var manifest = result == null ? null : result.manifest();
    if (selected.changed(result == null ? null : result.version()))
      discovery.setText(CommandForm.RENDER.selectionChangedReason());
    else if (result != null && hasUsableViews(selected.id(), manifest)) showViewChoices(result);
    else discovery.setText(unavailableViews(manifest));
    selectionChanged();
  }

  private static boolean hasPlanId(String text) {
    return PLAN_ID.matcher(text).matches();
  }

  private static boolean hasUsableViews(
      String selected, PlanInspection.@Nullable Manifest manifest) {
    return manifest != null
        && manifest.planId().equals(selected)
        && !manifest.views().isEmpty()
        && manifest.views().size() <= MAX_SAVED_VIEWS;
  }

  private static String unavailableViews(PlanInspection.@Nullable Manifest manifest) {
    return manifest != null && manifest.views().size() > MAX_SAVED_VIEWS
        ? "More than " + MAX_SAVED_VIEWS + " views; use Render view for individual renders."
        : "Views unavailable. Inspect the plan before retrying.";
  }

  private void showViewChoices(PreparedViews result) {
    var manifest = result.manifest();
    // Picker events need the reviewed manifest before publication, without retaining its cells.
    prepared = result;
    var selectedView = view.getSelectedItem();
    var choices = new ArrayList<String>();
    choices.add(ALL_VIEWS);
    choices.addAll(manifest.views());
    view.setModel(new DefaultComboBoxModel<>(choices.toArray(String[]::new)));
    if (choices.contains(selectedView)) view.setSelectedItem(selectedView);
    discovery.setText(manifest.views().size() + " saved views.");
  }

  @Override
  protected String commandName(Invocation invocation) {
    return "Render " + invocation.arguments().get(6);
  }

  @Override
  protected @Nullable String inputProblem() {
    var problem = archiveInputProblem();
    if (problem != null) return problem;
    if (plan.getText().isBlank()) return "Choose a saved plan.";
    return prepared == null ? "Load views from the selected saved plan." : null;
  }

  private @Nullable String archiveInputProblem() {
    if (checkingArchive) {
      inputHint(archiveHint, assets, "Checking the selected asset archive…", false);
      return "Wait for the archive check to finish.";
    }
    boolean missing = assets.getText().isBlank();
    boolean invalid = false;
    if (!missing) {
      try {
        Path.of(assets.getText());
      } catch (InvalidPathException badPath) {
        invalid = true;
      }
    }
    var archive = reviewedArchive(assets.getText());
    var mismatch = ArchiveSelection.planGameProblem(archive, planGame());
    String hint = mismatch == null ? archiveHint(missing, invalid) : mismatch;
    boolean refused =
        archiveDecision != null && archiveDecision.eligibility() == Eligibility.REFUSED;
    inputHint(archiveHint, assets, hint, invalid || mismatch != null || (refused && missing));
    if (mismatch != null) return "Choose an archive for the saved plan’s game version.";
    return missing || invalid ? "Choose an asset archive before rendering." : null;
  }

  private @Nullable String planGame() {
    return prepared == null ? null : prepared.game();
  }

  private @Nullable String archiveHint(boolean missing, boolean invalid) {
    if (invalid) return "Choose a valid path to the asset archive.";
    if (archiveDecision != null && archiveDecision.message() != null) {
      if (archiveDecision.eligibility() == Eligibility.RENDER_ONLY)
        return archiveDecision.message() + " This choice applies only to this render form.";
      return archiveDecision.message();
    }
    var archive = reviewedArchive(assets.getText());
    if (archive != null && archive.game() == null && planGame() != null)
      return "This asset archive does not report a game version.";
    return missing
        ? "Choose the game’s asset archive (.zip) to use its textures in the render."
            + " The 3D view works without it."
        : null;
  }

  @Override
  protected void describeCommands(List<Invocation> frozen) {
    outputFiles.setVisible(!frozen.isEmpty());
    if (frozen.isEmpty()) return;
    var first = frozen.getFirst().arguments();
    outputFiles.setText(
        (scope().world() == null
                ? ".ae/plans/" + first.get(2) + "/renders/"
                : Objects.requireNonNull(prepared).manifest().worldRenderDirectory())
            + "\n"
            + frozen.stream()
                .map(run -> run.arguments().get(6) + "." + run.arguments().get(8) + ".png")
                .collect(Collectors.joining(", ")));
  }

  @Override
  protected String effect(List<Invocation> frozen) {
    var views = frozen.stream().map(run -> run.arguments().get(6)).collect(Collectors.toList());
    return "Studio will render "
        + counted(views.size(), "view")
        + " of plan "
        + CommandDefaults.shortId(frozen.getFirst().arguments().get(2))
        + ": "
        + String.join(", ", views)
        + (scope().world() == null
            ? ". The images are saved in this site."
            : ". The images are saved in " + scope().label() + ".")
        + " No server is contacted and the world is not"
        + " changed.";
  }

  @Override
  protected List<Invocation> invocations() {
    var manifest = prepared == null ? null : prepared.manifest();
    if (manifest == null || !manifest.planId().equals(plan.getText()))
      throw new IllegalArgumentException("Load views from the selected saved plan before running.");
    var frozen =
        manifest.views().stream()
            .filter(name ->
                ALL_VIEWS.equals(view.getSelectedItem()) || name.equals(view.getSelectedItem()))
            .map(view ->
                RenderGeneration.invocation(
                        executablePath(),
                        site(),
                        manifest.planId(),
                        assets.getText(),
                        view,
                        (String) image.getSelectedItem())
                    .inWorld(scope().inspection()))
            .toList();
    new RenderBatch(frozen);
    return frozen;
  }

  @Override
  protected LocalCommandRuns.Entry submit(List<Invocation> frozen) {
    var selection = prepared;
    var archive = reviewedArchive(frozen.getFirst().arguments().get(4));
    return submitBatch(
        frozen,
        batches.apply(frozen),
        () -> {
          if (selection == null || !selection.matches(inspectPlan(selection.manifest().planId())))
            return "The saved plan changed or could not be inspected. Load views and review"
                + " commands again.";
          if (archive != null && !archive.stillAvailable())
            return "The asset archive changed or could not be read. Choose it and review the"
                + " commands again.";
          return null;
        });
  }

  @Override
  protected JComponent failureBody(LocalCommandRuns.Entry entry) {
    var findings = entry.renderFindings();
    var report = entry.renderFailureReport();
    var form =
        FormLayout.form().full(new Banner(Banner.Kind.ERROR, "Render failed", "", null, null));
    boolean noCells = findings.size() == 1 && findings.getFirst().cause().equals("no_cells");
    boolean stopped = report != null && report.observation() instanceof CommandReport.Stopped;
    String recovery =
        stopped
            ? CommandReport.Stopped.FACT + " Read its error output below before rendering again."
            : noCells
                ? "The plan has no cells to draw. Check its findings, then create a plan with cells"
                    + " before rendering again."
                : findings.isEmpty()
                    ? "Read the result before rendering again."
                    : "Check the findings before rendering again.";
    form.full(Prose.of(recovery, "text-primary"));
    if (!findings.isEmpty()) {
      String messages =
          findings.size() == 1
              ? findings.getFirst().message()
              : findings.stream()
                  .map(finding -> finding.code() + "\n" + finding.message())
                  .collect(Collectors.joining("\n\n"));
      form.full(
          failureOutput(
              "Engine output", findings.size() == 1 ? findings.getFirst().code() : "", messages));
    } else if (report != null) {
      if (!report.stdout().isEmpty())
        form.full(failureOutput("Engine output", "", report.stdout()));
      if (!report.stderr().isEmpty())
        form.full(failureOutput("Standard error", "", report.stderr()));
      if (report.stdout().isEmpty() && report.stderr().isEmpty())
        form.full(failureOutput("Result", "", report.summary()));
    }
    return form;
  }

  private static JComponent failureOutput(String title, String code, String message) {
    var header = new StudioPanel(new BorderLayout());
    header.setOpaque(false);
    header.add(Ui.title(title), BorderLayout.LINE_START);
    var identifier = Ui.small(code, "text-primary");
    identifier.setFont(StudioTheme.font("code-small"));
    header.add(identifier, BorderLayout.LINE_END);

    int rows = Math.max(1, (int) message.lines().limit(CommandBlock.MAX_LINES).count());
    var text = CommandConfirmation.text("renderAllEngineOutput", rows, true);
    text.setText(message);
    text.setCaretPosition(0);
    text.getAccessibleContext().setAccessibleName(title);
    StudioTheme.bg(text, "surface-editor");
    StudioTheme.fg(text, "text-primary");
    var scroll = new JScrollPane(text);
    scroll.setBorder(BorderFactory.createEmptyBorder());
    scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    StudioTheme.bg(scroll.getViewport(), "surface-editor");
    var block = new StudioPanel(new BorderLayout(0, StudioTheme.px("space-4")));
    StudioTheme.bg(block, "surface-editor");
    int pad = StudioTheme.px("space-8");
    block.setBorder(Ui.pad(pad, pad, pad, pad));
    block.add(header, BorderLayout.NORTH);
    block.add(scroll, BorderLayout.CENTER);
    return block;
  }

  @Override
  public void close() {
    disposed = true;
    generation++;
    cancelArchiveCheck.run();
    unsubscribeArchives.run();
    if (standaloneArchives && archiveChoices != null) archiveChoices.close();
    super.close();
  }

  void archiveBrowser(FileBrowser browser) {
    archiveBrowser = Objects.requireNonNull(browser);
  }

  @Override
  protected void applyDefaults(CommandDefaults defaults) {
    targetPicker(plan, defaults.plans());
    if (archiveChoices == null) {
      standaloneArchives = true;
      shareArchiveChoice(SceneAssets.standaloneRender(site(), defaults.files().archives()));
    }
    if (standaloneArchives && !checkingArchive && assets.getText().isBlank())
      assets.setText(defaults.files().archive());
    if (!autoLoad) {
      autoLoad = true;
      registerInput(
          CommandPickers.fileChoice(
              assets,
              "Choose asset archive",
              "Use asset archive",
              "zip",
              () -> archiveBrowser,
              this::chooseArchive));
    }
    if (prepared == null && hasPlanId(plan.getText())) loadViews();
  }

  void shareArchiveChoice(SceneAssets choices) {
    archiveChoices = choices;
    unsubscribeArchives = choices.onRenderArchiveChange(this::archiveChoiceChanged);
    archiveChoiceChanged();
  }

  private void archiveChoiceChanged() {
    if (disposed) return;
    // shareArchiveChoice sets the choices before it subscribes.
    var choices = Objects.requireNonNull(archiveChoices);
    showArchiveWriteProblem(choices.archiveWriteProblem());
    // The archive already shown in the form is a review input. Only its own chooser can
    // replace it, even if another surface changes or clears the site's choice.
    if (!checkingArchive && assets.getText().isBlank()) {
      choices
          .renderArchive()
          .ifPresent(archive -> {
            archiveDecision = null;
            reviewArchive(archive.path(), archive);
          });
    }
  }

  private void chooseArchive(Path path) {
    if (disposed) return;
    cancelArchiveCheck.run();
    checkingArchive = true;
    archiveDecision = null;
    selectionChanged();
    // applyDefaults shares a choice before it installs the chooser.
    var choices = Objects.requireNonNull(archiveChoices);
    cancelArchiveCheck =
        choices.pick(
            path,
            Surface.RENDER,
            planGame(),
            decision -> {
              if (disposed) return;
              checkingArchive = false;
              archiveDecision = decision;
              if (decision.eligibility() != Eligibility.REFUSED) // Only a refusal has no archive.
              reviewArchive(path, Objects.requireNonNull(decision.archive()));
              selectionChanged();
            });
  }

  private @Nullable Checked reviewedArchive(String argument) {
    return reviewedArchive != null && reviewedArchive.argument().equals(argument)
        ? reviewedArchive.archive()
        : null;
  }

  private void reviewArchive(Path path, Checked archive) {
    reviewedArchive = new ReviewedArchive(path.toString(), archive);
    assets.setText(reviewedArchive.argument());
  }

  private void showArchiveWriteProblem(SceneAssets.@Nullable WriteProblem problem) {
    if (shownArchiveProblem == problem) return;
    shownArchiveProblem = problem;
    archiveSaveNotice.removeAll();
    archiveSaveNotice.setVisible(problem != null);
    if (problem != null) {
      var retry = Buttons.secondary("Retry save");
      retry.setName("renderAllRetryArchiveSave");
      retry.addActionListener(event -> problem.retry().run());
      archiveSaveNotice.add(Banner.inline(Banner.Kind.WARN, problem.message(), null, retry));
    }
    fit();
  }
}
