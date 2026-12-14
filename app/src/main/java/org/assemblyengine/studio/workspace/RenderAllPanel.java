package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.event.KeyEvent;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;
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

final class RenderAllPanel extends LocalCommandPanel {
  private JTextField plan, assets;
  private JComboBox<String> image;
  private JComboBox<String> view;
  private boolean archivePickerInstalled;
  private boolean autoLoad;
  private CommandDefaults defaults;
  private JButton load;
  private Prose discovery;
  private Prose archiveHint, outputFiles;
  private PlanInspection.Manifest prepared;
  private long generation;
  private boolean disposed;
  private final BiFunction<Path, String, PlanInspection.Result> inspect;
  private final Function<List<Invocation>, LocalCommandRuns.BatchRun> batches;

  static JDialog show(
      Component parent,
      Path site,
      LocalCommandRuns owner,
      WorkspaceEngine engines,
      CommandDefaults defaults) {
    return showDialog(
        parent,
        "Render",
        withEngine(
            withOwner(withDefaults(new RenderAllPanel(site, () -> {}), defaults), owner), engines));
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
        "Create images of one saved view or all views in this plan. Rendering saves local files without contacting a server or changing the world.",
        "Render",
        "Cancel render");
    this.inspect = java.util.Objects.requireNonNull(inspect);
    this.batches = java.util.Objects.requireNonNull(batches);
  }

  @Override
  protected void addFields(FormLayout.Form form) {
    plan = choiceField(form, "Plan", "renderAllPlan");
    assets = newField("renderAllAssets");
    form.field("Asset archive", CommandPickers.fileField(assets), "");
    archiveHint = form.hintAt(1, 0);
    archiveHint.setName("renderAllArchiveHint");
    view = new JComboBox<>(new String[] {"All views"});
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
    generation++;
    prepared = null;
    discovery.setText("Load views from the saved plan.");
    selectionChanged();
    if (autoLoad)
      SwingUtilities.invokeLater(() -> {
        if (!disposed && plan.getText().matches("p-[0-9a-f]{16}")) loadViews();
      });
  }

  private void loadViews() {
    if (disposed || !load.isEnabled()) return;
    String selected = plan.getText();
    if (!selected.matches("p-[0-9a-f]{16}")) {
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
          PlanInspection.Result observation;
          try {
            observation = inspect.apply(site(), selected);
          } catch (RuntimeException failure) {
            observation =
                new PlanInspection.Result(
                    PlanInspection.Status.UNREADABLE, "Could not inspect saved views.", null);
          }
          var result = observation;
          SwingUtilities.invokeLater(() -> {
            if (disposed) return;
            load.setEnabled(true);
            if (generation != request || !plan.getText().equals(selected)) {
              if (autoLoad && plan.getText().matches("p-[0-9a-f]{16}")) loadViews();
              return;
            }
            if (result != null
                && result.status() == PlanInspection.Status.UNVERIFIED
                && result.manifest().planId().equals(selected)
                && !result.manifest().views().isEmpty()
                && result.manifest().views().size() <= 64) {
              prepared = result.manifest();
              var selectedView = view.getSelectedItem();
              var choices = new java.util.ArrayList<String>();
              choices.add("All views");
              choices.addAll(prepared.views());
              view.setModel(new DefaultComboBoxModel<>(choices.toArray(String[]::new)));
              if (choices.contains(selectedView)) view.setSelectedItem(selectedView);
              discovery.setText(prepared.views().size() + " saved views.");
            } else {
              discovery.setText(
                  result != null
                          && result.manifest() != null
                          && result.manifest().views().size() > 64
                      ? "More than 64 views; use Render view for individual renders."
                      : "Views unavailable. Inspect the plan before retrying.");
            }
            selectionChanged();
          });
        });
  }

  @Override
  protected String commandName(Invocation invocation) {
    return "Render " + invocation.arguments().get(6);
  }

  @Override
  protected String inputProblem() {
    boolean missing = assets.getText().isBlank();
    boolean invalid = false;
    if (!missing) {
      try {
        Path.of(assets.getText());
      } catch (java.nio.file.InvalidPathException badPath) {
        invalid = true;
      }
    }
    inputHint(
        archiveHint,
        assets,
        missing
            ? "Render draws the plan with the game's textures, so it needs that version's asset"
                + " archive (.zip). Choose one here; the 3D view can go on without it."
            : invalid ? "Choose a valid path to the asset archive." : null,
        invalid);
    if (missing || invalid) return "Choose an asset archive before rendering.";
    if (plan.getText().isBlank()) return "Choose a saved plan.";
    return prepared == null ? "Load views from the selected saved plan." : null;
  }

  @Override
  protected void describeCommands(List<Invocation> frozen) {
    outputFiles.setVisible(!frozen.isEmpty());
    if (frozen.isEmpty()) return;
    var first = frozen.getFirst().arguments();
    outputFiles.setText(
        ".ae/plans/"
            + first.get(2)
            + "/renders/\n"
            + frozen.stream()
                .map(run -> run.arguments().get(6) + "." + run.arguments().get(8) + ".png")
                .collect(java.util.stream.Collectors.joining(", ")));
  }

  @Override
  protected List<Invocation> invocations() {
    if (prepared == null || !prepared.planId().equals(plan.getText()))
      throw new IllegalArgumentException("Load views from the selected saved plan before running.");
    var frozen =
        prepared.views().stream()
            .filter(name ->
                "All views".equals(view.getSelectedItem()) || name.equals(view.getSelectedItem()))
            .map(view ->
                RenderGeneration.invocation(
                    executablePath(),
                    site(),
                    prepared.planId(),
                    assets.getText(),
                    view,
                    (String) image.getSelectedItem()))
            .toList();
    new RenderBatch(frozen);
    return frozen;
  }

  @Override
  protected LocalCommandRuns.Entry submit(List<Invocation> frozen) {
    var selection = prepared;
    return submitBatch(
        frozen,
        batches.apply(frozen),
        () -> {
          var current = inspect.apply(site(), selection.planId());
          return current != null
                  && current.status() == PlanInspection.Status.UNVERIFIED
                  && selection.equals(current.manifest())
              ? null
              : "The saved plan changed or could not be inspected. Load views and review commands again.";
        });
  }

  @Override
  JComponent failureBody(LocalCommandRuns.Entry entry) {
    var findings = entry.renderFindings();
    var report = entry.renderFailureReport();
    var form =
        FormLayout.form().full(new Banner(Banner.Kind.ERROR, "Render failed", "", null, null));
    boolean noCells = findings.size() == 1 && findings.getFirst().cause().equals("no_cells");
    boolean stopped =
        report != null
            && report.observation() instanceof org.assemblyengine.studio.cli.CommandReport.Stopped;
    String recovery =
        stopped
            ? org.assemblyengine.studio.cli.CommandReport.Stopped.FACT
                + " Read its error output below before rendering again."
            : noCells
                ? "The plan has no cells to draw. Check its findings, then create a plan with cells before rendering again."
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
                  .collect(java.util.stream.Collectors.joining("\n\n"));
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
  void close() {
    disposed = true;
    generation++;
    super.close();
  }

  void choosePlan(String id, CommandDefaults defaults) {
    if (defaults.plans().contains(id)
        && plan.getClientProperty("commandPicker") instanceof JComboBox<?> picker
        && picker.isEnabled()) {
      refreshDefaults(defaults);
      picker.setSelectedItem(id);
    }
  }

  @Override
  protected void applyDefaults(CommandDefaults defaults) {
    this.defaults = defaults;
    pick(plan, defaults.plans(), defaults.plan());
    if (assets.getText().isBlank()) assets.setText(defaults.archive());
    if (!archivePickerInstalled) {
      archivePickerInstalled = true;
      autoLoad = true;
      registerInput(
          CommandPickers.file(
              assets,
              "Choose asset archive",
              "Use asset archive",
              "zip",
              path -> {
                try {
                  this.defaults.archives().save(path);
                } catch (java.io.IOException failure) {
                  showInputProblem(
                      "Studio could not save this asset archive choice.", failure.toString());
                }
              }));
    }
    if (prepared == null && plan.getText().matches("p-[0-9a-f]{16}")) loadViews();
  }
}
