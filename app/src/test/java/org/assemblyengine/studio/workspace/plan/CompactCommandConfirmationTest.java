package org.assemblyengine.studio.workspace.plan;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitEnabled;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.formdev.flatlaf.ui.FlatComboBoxUI;
import java.awt.Component;
import java.awt.Container;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.CellRendererPane;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.ProcessLifecycleFixtures;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.workspace.command.AssetArchiveStore;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.worldchange.MutationPanel;
import org.assemblyengine.studio.workspace.worldchange.WorldChangeTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CompactCommandConfirmationTest {
  private static final Path FIXTURE = Path.of("src/test/resources/contracts/command-live");
  private static final String SNAPSHOT =
      "10bcb49543e5848a6de4dacc6c52726c33b0da16d19b366f7d5c5054e6af7595";
  private static final String REGISTRY =
      "48098cc59c49d36195f4988719fa7fb487378eb5559c9213c2b2874927a255de";
  private static final String PLAN = "p-1ff8f4e3e445f169";
  private static final String RECEIPT_SERVER =
      "north-switchyard-secondary-maintenance-and-verification-server";
  private static final Instant SAVED = Instant.parse("2026-11-17T10:00:00Z");
  @TempDir Path temporary;

  private Path copyPlanInputs() throws Exception {
    Path site = Files.createDirectories(temporary.resolve("Gate 4 world")).toRealPath();
    try (var paths = Files.walk(FIXTURE.resolve(".ae"))) {
      for (Path source : paths.toList()) {
        Path target = site.resolve(".ae").resolve(FIXTURE.resolve(".ae").relativize(source));
        if (Files.isDirectory(source)) Files.createDirectories(target);
        else {
          Files.copy(source, target);
          Files.setLastModifiedTime(target, FileTime.from(SAVED));
        }
      }
    }
    Files.createDirectories(site.resolve(".ae/registry"));
    Files.copy(
        site.resolve(".ae/plans/" + PLAN + "/registry.json"),
        site.resolve(".ae/registry/" + REGISTRY + ".json"));
    Files.setLastModifiedTime(
        site.resolve(".ae/registry/" + REGISTRY + ".json"), FileTime.from(SAVED));
    return site;
  }

  private CommandDefaults defaults() throws Exception {
    var site = copyPlanInputs();
    Path renders =
        Path.of("src/test/resources/contracts/render-live").resolve(PLAN).resolve("renders");
    try (var files = Files.walk(renders)) {
      for (var file : files.toList()) {
        Path target =
            site.resolve(".ae/plans")
                .resolve(PLAN)
                .resolve("renders")
                .resolve(renders.relativize(file));
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
    Path receipts = Files.createDirectories(site.resolve("receipts/r-000000000001"));
    for (var filename : List.of("receipt.json", "request.json"))
      Files.copy(
          Path.of("src/test/resources/contracts/receipt/live-gate4").resolve(filename),
          receipts.resolve(filename));
    var receipt = receipts.resolve("receipt.json");
    Files.writeString(
        receipt,
        Files.readString(receipt)
            .replace("\"server\":\"sandbox\"", "\"server\":\"" + RECEIPT_SERVER + "\""));
    Files.writeString(
        site.resolve("site.ae"),
        "site gate4 {\n  dimension = \"minecraft:overworld\"\n  bounds = {\n"
            + "    min = [768, -64, 768]\n    max = [831, 319, 831]\n  }\n}\n");
    // Studio's configuration folder, where a site that remembers no servers file looks. A servers
    // file in the site is never read.
    Files.writeString(
        temporary.resolve("servers.json"),
        "{\"sandbox\":{\"key\":\"local-test-credential\",\"port\":25565,\"sandbox\":true,\"sites\":[\""
            + site
            + "\"]}}");
    var preferences = new StudioPreferences(temporary.resolve("preferences.properties"));
    AssetArchiveStore.forSite(preferences, site, site.getFileName().toString())
        .save(temporary.resolve("Minecraft assets.zip"));
    return CommandTestHooks.loadDefaults(site, preferences, null, PLAN, null, null);
  }

  private WorkspaceEngine engines() {
    return WorkspaceEngine.fixed(new Engine(temporary.resolve("Assembly Engine runtime/ae")));
  }

  @Test
  void populatedFormsUseTheirContentSizeAndFriendlyClosedIdentitiesInEveryTheme() throws Exception {
    var defaults = defaults();
    assertFriendlyDefaultLabels(defaults);
    for (var theme : Theme.values()) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        capturePlanConfirmation(defaults, theme);
        captureDryRunAndEvidenceCheck(defaults, theme);
        captureReceiptNote(defaults, theme);
        captureFetchConfirmation(defaults, theme);
        captureMutationConfirmations(defaults, theme);
      });
      captureRenderConfirmation(defaults, theme);
    }
  }

  private static void assertFriendlyDefaultLabels(CommandDefaults defaults) {
    assertEquals(List.of("iso", "top"), CommandTestHooks.planViews(defaults).get(PLAN));
    assertTrue(defaults.labels().get(SNAPSHOT).contains("Whole site"));
    assertTrue(defaults.labels().get(SNAPSHOT).contains("17 Nov 2026"));
    assertTrue(defaults.labels().get(REGISTRY).endsWith(" · 48098cc5"));
    assertEquals(
        "Apply recorded locally",
        CommandTestHooks.planLabels(defaults).get(PLAN).receipts().state());
    assertEquals(List.of("r-000000000001"), defaults.receipts().all().ids());
    assertTrue(defaults.labels().get("r-000000000001").endsWith(" · r-1"));
    assertNotEquals(
        CommandDefaults.shortId("r-000000000001"), CommandDefaults.shortId("r-000000000002"));
    assertTrue(defaults.labels().values().stream().anyMatch(label -> label.contains("Tile")));
  }

  private void capturePlanConfirmation(CommandDefaults defaults, Theme theme) {
    var plan = prepared(new PlanGenerationPanel(defaults.site(), () -> {}), defaults);
    assertClosedSnapshotPicker((JComboBox<?>) named(plan, "planGenerationSnapshotPicker"));
    assertTrue(area(plan, "planGenerationPreview").getText().contains(SNAPSHOT));
    assertTrue(area(plan, "planGenerationArguments").getText().contains("Environment:"));
    assertFalse(visible(named(plan, "planGenerationArguments"), plan));
    assertFalse(visible(named(plan, "planGenerationResult"), plan));
    assertTrue(plan.getPreferredSize().height < 520);
    screenshot(plan, "plan", theme);
    plan.close();
  }

  private static <E> void assertClosedSnapshotPicker(JComboBox<E> picker) {
    assertFalse(picker.isEditable());
    assertEquals(SNAPSHOT, picker.getSelectedItem());
    assertEquals(SNAPSHOT, picker.getToolTipText());
    E snapshot = picker.getItemAt(picker.getSelectedIndex());
    var rendered =
        (JLabel)
            picker
                .getRenderer()
                .getListCellRendererComponent(new JList<E>(), snapshot, -1, false, false);
    assertTrue(rendered.getText().contains("Whole site"));
    assertFalse(rendered.getText().contains(SNAPSHOT));
  }

  private void captureDryRunAndEvidenceCheck(CommandDefaults defaults, Theme theme) {
    var dry = prepared(WorldChangeTestHooks.dryRunPanel(defaults.site(), null, () -> {}), defaults);
    screenshot(dry, "dry-run", theme);
    assertSelectedPlanFits(dry, "applyDryRunPlanPicker", "Apply recorded locally");
    dry.close();
    var check = prepared(new CheckEvidencePanel(defaults.site(), () -> {}), defaults);
    assertEquals("r-000000000001", field(check, "checkEvidenceReceipt").getText());
    assertTrue(Buttons.acts((JButton) named(check, "checkEvidenceRun")));
    screenshot(check, "check", theme);
    check.close();
  }

  private void captureReceiptNote(CommandDefaults defaults, Theme theme) {
    var note = prepared(CommandTestHooks.notePanel(defaults.site(), () -> {}), defaults);
    var by = field(note, "receiptNoteBy");
    var picker = (JComboBox<?>) named(note, "receiptNoteByPicker");
    assertTrue(picker.isEditable());
    var record = (JButton) named(note, "receiptNoteRun");
    by.setText("Fixture review");
    BlockedButtons.assertInert(record);
    assertEquals("Select at least one render you inspected.", record.getToolTipText());
    var help = area(note, "receiptNoteByHint");
    assertTrue(visible(help, note));
    assertTrue(help.getText().contains("fixture-review"));
    assertTrue(help.getText().contains("site_lead2"));
    assertEquals(help.getText(), by.getAccessibleContext().getAccessibleDescription());
    assertEquals(help.getText(), picker.getAccessibleContext().getAccessibleDescription());
    screenshot(note, "note", theme);
    assertSelectedPlanFits(note, "receiptNotePlanPicker", "Apply recorded locally");
    var inspected = (JList<?>) named(note, "receiptNoteAvailableRenders");
    assertEquals(2, inspected.getModel().getSize());
    assertTrue(inspected.isSelectionEmpty());
    inspected.setSelectedIndex(1);
    BlockedButtons.assertInert(record);
    assertEquals("Enter a valid name in By.", record.getToolTipText());
    assertNull(named(note, "receiptNoteInputProblemDetailsOutput"));
    screenshot(note, "note-invalid-name", theme);
    by.setText("fixture-review");
    assertTrue(Buttons.acts(record));
    assertTrue(area(note, "receiptNotePreview").getText().contains("top.change.png"));
    assertTrue(area(note, "receiptNoteArguments").getText().contains("fixture-review"));
    screenshot(note, "note-ready", theme);
    note.close();
  }

  private void captureFetchConfirmation(CommandDefaults defaults, Theme theme) {
    var fetch =
        prepared(
            new FetchWorldPanel(
                defaults.site(),
                null,
                () -> {},
                frozen -> {
                  throw new AssertionError("A screenshot must not fetch");
                }),
            defaults);
    screenshot(fetch, "fetch", theme);
    fetch.close();
  }

  private void captureMutationConfirmations(CommandDefaults defaults, Theme theme) {
    for (var mode : List.of(MutationReview.Mode.APPLY, MutationReview.Mode.ROLLBACK)) {
      var mutation =
          new MutationPanel(
              defaults.site(), null, new MutationRuns(), mode, engines(), MutationReview::capture);
      mutation.refreshDefaults(defaults);
      assertFalse(((JComboBox<?>) named(mutation, "mutationArtifactPicker")).isEditable());
      assertEquals(
          mode == MutationReview.Mode.APPLY ? PLAN : "r-000000000001",
          field(mutation, "mutationArtifact").getText());
      assertFalse(visible(named(mutation, "mutationHistory"), mutation));
      assertFalse(visible(named(mutation, "mutationArguments"), mutation));
      screenshot(mutation, mode == MutationReview.Mode.APPLY ? "apply" : "rollback", theme);
      if (mode == MutationReview.Mode.APPLY) {
        assertSelectedPlanFits(mutation, "mutationArtifactPicker", "Apply recorded locally");
        var picker = (JComboBox<?>) named(mutation, "mutationArtifactPicker");
        assertEquals("sandbox", field(mutation, "mutationServer").getText());
        var description = picker.getAccessibleContext().getAccessibleDescription();
        assertTrue(description.contains("Local receipt history across servers"), description);
        assertTrue(description.contains(RECEIPT_SERVER), description);
        assertTrue(picker.getToolTipText().contains(RECEIPT_SERVER));
      }
      mutation.close();
    }
  }

  private void captureRenderConfirmation(CommandDefaults defaults, Theme theme) throws Exception {
    var render = onEdt(() -> prepared(new RenderAllPanel(defaults.site(), () -> {}), defaults));
    try {
      awaitState(
          () -> Buttons.acts(button(render, "renderAllRun")), "render confirmation to be ready");
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(render.getPreferredSize().height < 650);
        screenshot(render, "render", theme);
        assertSelectedPlanFits(render, "renderAllPlanPicker", "Apply recorded locally");
        button(render, "renderAllFullCommand").doClick(0);
        button(render, "renderAllCommand2FullCommand").doClick(0);
        assertSelectedPlanFits(render, "renderAllPlanPicker", "Apply recorded locally");
        field(render, "renderAllAssets").setText("");
        BlockedButtons.assertInert(button(render, "renderAllRun"));
        screenshot(render, "render-missing-archive", theme);
      });
    } finally {
      SwingUtilities.invokeAndWait(render::close);
    }
  }

  @Test
  void confirmedPlanWithoutAnApplyReceiptFitsTheRenderCommandAsItResizes() throws Exception {
    var site = copyPlanInputs();
    var version = PlanInspection.inspect(site, PLAN).version();
    var state =
        SiteState.empty()
            .withPlanned(
                new SiteState.Planned(
                    PLAN, null, SAVED.plusSeconds(60).toEpochMilli(), null, null, version));
    var defaults = CommandTestHooks.loadDefaults(site, null, null, PLAN, null, state);
    for (var theme : Theme.values()) {
      var render =
          onEdt(() -> {
            StudioTheme.install(theme);
            return prepared(new RenderAllPanel(site, () -> {}), defaults);
          });
      try {
        awaitEnabled(onEdt(() -> button(render, "renderAllLoad")));
        SwingUtilities.invokeAndWait(() -> capturePlanWithoutApply(render, theme));
      } finally {
        SwingUtilities.invokeAndWait(render::close);
      }
    }
  }

  private static void capturePlanWithoutApply(RenderAllPanel render, Theme theme) {
    screenshot(render, "render-without-apply", theme);
    var picker = (JComboBox<?>) named(render, "renderAllPlanPicker");
    var probe = new PaintedPlanValue();
    picker.setUI(probe);
    var summary = PLAN + " · No local Apply receipt";
    var date = "Confirmed " + Dates.format(SAVED.plusSeconds(60));
    var datedSummary = summary + " · " + date;

    // Render opens at the scaffold's minimum width. The date fits there with some platform fonts.
    int minimumWidth = render.getMinimumSize().width;
    assertEquals(minimumWidth, render.getWidth());
    var minimum = probe.paintValue();
    assertEquals(
        minimum.fits(datedSummary) ? datedSummary : summary, minimum.text(), minimum::toString);

    resize(render, StudioTheme.px("dialog-width-wide"));
    assertEquals(datedSummary, probe.paintValue().text());

    // Keep the space the layout reserves and give the label exactly one summary's worth of room.
    int compactWidth = minimumWidth - minimum.availableWidth() + minimum.widthOf(summary);
    resize(render, compactWidth);
    var compact = probe.paintValue();
    assertFalse(compact.fits(datedSummary), compact::toString);
    assertEquals(summary, compact.text());
    assertEquals(PLAN, picker.getSelectedItem());
    assertEquals(PLAN, field(render, "renderAllPlan").getText());
    assertTrue(picker.getToolTipText().contains("Plan " + PLAN + "<br>" + date));
    var option = probe.selectedPopupRow();
    assertEquals("<html>" + summary + "<br>" + date + "</html>", option.getText());
    assertTrue(option.getPreferredSize().width <= picker.getWidth(), option.getText());
  }

  private static void resize(JComponent panel, int width) {
    panel.setSize(width, panel.getHeight());
    layout(panel);
  }

  private static void assertSelectedPlanFits(Container form, String name, String state) {
    var picker = (JComboBox<?>) named(form, name);
    var probe = new PaintedPlanValue();
    picker.setUI(probe);
    var value = probe.paintValue();
    assertEquals(PLAN, picker.getSelectedItem());
    assertTrue(value.text().startsWith(PLAN + " · " + state), value.text());
    assertTrue(picker.getToolTipText().contains(PLAN));
  }

  private record PlanValue(String text, FontMetrics metrics, int availableWidth) {
    int widthOf(String candidate) {
      return metrics.stringWidth(candidate);
    }

    boolean fits(String candidate) {
      return widthOf(candidate) <= availableWidth;
    }
  }

  /// The delegate reserves the arrow before painting and installs its padding on the renderer only
  /// for the duration of the paint.
  private static final class PaintedPlanValue extends FlatComboBoxUI {
    private PlanValue value;

    @Override
    protected void installComponents() {
      currentValuePane =
          new CellRendererPane() {
            @Override
            public void paintComponent(
                Graphics graphics,
                Component component,
                Container parent,
                int x,
                int y,
                int width,
                int height,
                boolean validate) {
              super.paintComponent(graphics, component, parent, x, y, width, height, validate);
              var label = (JLabel) component;
              var insets = label.getInsets();
              value =
                  new PlanValue(
                      label.getText(),
                      label.getFontMetrics(label.getFont()),
                      width - insets.left - insets.right);
              assertTrue(label.getPreferredSize().width <= width, value::toString);
            }
          };
      super.installComponents();
    }

    private PlanValue paintValue() {
      value = null;
      comboBox.doLayout();
      var image =
          new BufferedImage(comboBox.getWidth(), comboBox.getHeight(), BufferedImage.TYPE_INT_ARGB);
      var graphics = image.createGraphics();
      try {
        comboBox.paint(graphics);
      } finally {
        graphics.dispose();
      }
      return Objects.requireNonNull(value, "The combo box must paint its selected value");
    }

    private JLabel selectedPopupRow() {
      return (JLabel)
          listBox
              .getCellRenderer()
              .getListCellRendererComponent(
                  listBox, comboBox.getSelectedItem(), comboBox.getSelectedIndex(), true, false);
    }
  }

  private static JButton button(Container root, String name) {
    return (JButton) named(root, name);
  }

  @Test
  void compactCommandKeepsWhitespaceAndApostrophesInsideOneArgument() {
    var invocation =
        new Invocation(
            Path.of("/Engine tools/ae"),
            Path.of("/Site folder"),
            List.of(
                "--json",
                "render",
                PLAN,
                "--assets",
                "/Game assets/a'b.zip",
                "--view",
                "iso",
                "--image",
                "change"));
    assertEquals(
        "'/Engine tools/ae' --json render "
            + PLAN
            + " --assets '/Game assets/a'\\''b.zip' --view iso --image change",
        CommandConfirmation.commands(List.of(invocation)));
    assertEquals("/Game assets/a'b.zip", invocation.arguments().get(4));
  }

  @Test
  void planResultKeepsExactArgumentsAndOffersTheCreatedPlanOnlyAfterSuccess() throws Exception {
    var defaults = defaults();
    var parsed =
        PlanEvents.parse(Files.readString(FIXTURE.resolve("plan.jsonl")), 0, SNAPSHOT, REGISTRY);
    var finished = assertInstanceOf(PlanEvents.Finished.class, parsed);
    var captured = new AtomicReference<Invocation>();
    var callback = new AtomicReference<LocalCommandRuns.Entry>();
    var owner = new LocalCommandRuns();
    var panel = new AtomicReference<PlanGenerationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      panel.set(
          prepared(
              new PlanGenerationPanel(
                  defaults.site(),
                  () ->
                      new PlanGenerationPanel.Run() {
                        public CommandReport run(Invocation invocation) {
                          captured.set(invocation);
                          return new CommandReport(
                              "Plan created.",
                              "recorded stdout",
                              "",
                              ProcessLifecycleFixtures.exited(),
                              new CommandReport.Plan(finished));
                        }

                        public void cancel() {}
                      },
                  () -> {}),
              defaults));
      CommandTestHooks.attachOwner(panel.get(), owner);
      panel.get().bindResultAction(callback::set);
      assertFalse(named(panel.get(), "planGenerationResultAction").isVisible());
      ((JButton) named(panel.get(), "planGenerationRun")).doClick();
    });
    await(() -> callback.get() != null);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(
          List.of("--json", "plan", "--snapshot", SNAPSHOT, "--registry", REGISTRY),
          captured.get().arguments());
      assertEquals(
          engines().current().orElseThrow().environment(), captured.get().engine().environment());
      assertEquals(
          PLAN,
          ((PlanEvents.Finished)
                  ((CommandReport.Plan) callback.get().report().observation()).result())
              .planId());
      assertFalse(visible(named(panel.get(), "planGenerationHistory"), panel.get()));
      assertFalse(visible(named(panel.get(), "planGenerationResult"), panel.get()));
      panel.get().close();
      var reopened = prepared(new PlanGenerationPanel(defaults.site(), () -> {}), defaults);
      CommandTestHooks.attachOwner(reopened, owner);
      assertFalse(visible(named(reopened, "planGenerationSummary"), reopened));
      assertFalse(visible(named(reopened, "planGenerationHistory"), reopened));
      ((AbstractButton) named(reopened, "planGenerationEarlierRuns")).doClick();
      assertTrue(visible(named(reopened, "planGenerationSummary"), reopened));
      assertTrue(visible(named(reopened, "planGenerationHistory"), reopened));
      reopened.close();
    });
  }

  /// Findings on a created plan are warnings: the form closes and the new plan is selected. A
  /// refused plan keeps the form open with its findings.
  @Test
  void createPlanClosesOnACreatedPlanWithWarningsAndStaysOpenWhenRefused() throws Exception {
    var defaults = defaults();
    var warning =
        new org.assemblyengine.studio.contracts.EngineFinding(
            "AE5007",
            "sets_no_cells",
            "pad wrote nothing: sets_no_cells.",
            "pad.ae",
            1L,
            11L,
            "pad",
            null);
    for (PlanEvents.Result result :
        List.<PlanEvents.Result>of(
            new PlanEvents.Finished(PLAN, ".ae/plans/" + PLAN, List.of(warning)),
            new PlanEvents.Refused(List.of(warning), false))) {
      boolean created = result instanceof PlanEvents.Finished;
      var callback = new AtomicReference<LocalCommandRuns.Entry>();
      var closed = new AtomicBoolean();
      var panel = new AtomicReference<PlanGenerationPanel>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        panel.set(
            prepared(
                new PlanGenerationPanel(
                    defaults.site(),
                    () ->
                        new PlanGenerationPanel.Run() {
                          public CommandReport run(Invocation invocation) {
                            return new CommandReport(
                                created ? "Plan created." : "Plan refused.",
                                "recorded stdout",
                                "",
                                ProcessLifecycleFixtures.exited(),
                                new CommandReport.Plan(result));
                          }

                          public void cancel() {}
                        },
                    () -> closed.set(true)),
                defaults));
        CommandTestHooks.attachOwner(panel.get(), new LocalCommandRuns());
        panel.get().bindResultAction(callback::set);
        ((JButton) named(panel.get(), "planGenerationRun")).doClick();
      });
      if (created) {
        await(() -> callback.get() != null);
        assertTrue(closed.get(), "a created plan closes the form");
        assertEquals(
            PLAN,
            ((PlanEvents.Finished)
                    ((CommandReport.Plan) callback.get().report().observation()).result())
                .planId());
      } else {
        var summary = (JTextArea) named(panel.get(), "planGenerationSummary");
        await(() -> summary.isVisible() && summary.getText().startsWith("No plan created."));
        assertFalse(closed.get(), "a refused plan keeps the form open");
        assertNull(callback.get());
        SwingUtilities.invokeAndWait(panel.get()::close);
      }
    }
  }

  @Test
  void renderResultCountsOnlyCreatedRendersAndBindsShowRenders() throws Exception {
    var defaults = defaults();
    var callback = new AtomicReference<LocalCommandRuns.Entry>();
    var panel = new AtomicReference<RenderAllPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          prepared(
              new RenderAllPanel(
                  defaults.site(),
                  () -> {},
                  org.assemblyengine.studio.artifacts.PlanInspection::inspect,
                  frozen ->
                      new LocalCommandRuns.BatchRun() {
                        public List<Invocation> invocations() {
                          return frozen;
                        }

                        public RenderBatch.Result run(LocalCommandRuns.Entry progress) {
                          return new RenderBatch.Result(
                              frozen.stream()
                                  .map(invocation ->
                                      new RenderBatch.Child(
                                          invocation,
                                          RenderBatch.Status.RENDERED,
                                          new CommandReport(
                                              "Rendered.",
                                              "",
                                              "",
                                              ProcessLifecycleFixtures.exited())))
                                  .toList(),
                              false,
                              false);
                        }

                        public void cancel() {}
                      }),
              defaults));
      panel.get().bindResultAction(callback::set);
    });
    await(() -> Buttons.acts((JButton) named(panel.get(), "renderAllRun")));
    SwingUtilities.invokeAndWait(() -> ((JButton) named(panel.get(), "renderAllRun")).doClick());
    await(() -> callback.get() != null);
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(callback.get().succeeded());
      assertEquals(2, callback.get().invocations.size());
      for (var invocation : callback.get().invocations)
        assertEquals(PLAN, invocation.arguments().get(2));
      panel.get().close();
    });
  }

  private <T extends LocalCommandPanel> T prepared(T panel, CommandDefaults defaults) {
    return LocalCommandPanel.withDefaults(LocalCommandPanel.withEngine(panel, engines()), defaults);
  }

  private static void screenshot(JComponent panel, String state, Theme theme) {
    try {
      var size = panel.getPreferredSize();
      assertEquals(StudioTheme.px("dialog-width-compact"), size.width);
      assertTrue(size.height < 720, state + " should fit its content, not a fixed tall window");
      panel.setSize(size);
      layout(panel);
      var image = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB);
      var graphics = image.createGraphics();
      panel.printAll(graphics);
      graphics.dispose();
      Path output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
      Files.createDirectories(output);
      ImageIO.write(
          image,
          "png",
          output.resolve("command-compact-" + state + "-" + theme.id() + ".png").toFile());
    } catch (java.io.IOException failure) {
      throw new AssertionError(failure);
    }
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  private static boolean visible(Component child, Component root) {
    for (var current = child; current != root; current = current.getParent())
      if (!current.isVisible()) return false;
    return true;
  }

  private static JTextArea area(Container root, String name) {
    return (JTextArea) named(root, name);
  }

  private static JTextField field(Container root, String name) {
    return (JTextField) named(root, name);
  }

  private static Component named(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested) {
        var found = named(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static void await(java.util.function.BooleanSupplier condition) throws Exception {
    awaitState(condition, "command result", 10);
  }
}
