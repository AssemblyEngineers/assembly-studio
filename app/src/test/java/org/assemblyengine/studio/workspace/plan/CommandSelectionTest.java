package org.assemblyengine.studio.workspace.plan;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitEnabled;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.command.CommandRunTestSignals.awaitCompletion;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.ReceiptInspection.RecordedStatus;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.cli.CheckEvents;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.ApplyReceiptFixture;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandFixture;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTarget;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.worldchange.MutationPanel;
import org.assemblyengine.studio.workspace.worldchange.WorldChangeTestHooks;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class CommandSelectionTest {
  private static final String PLAN = "p-836225ac7523cf23";
  private static final String RECEIPT = "r-000000000001";
  private static final String OTHER_RECEIPT = "r-000000000002";
  private static final String SNAPSHOT = "sha256:abc123";

  @TempDir Path temporary;
  private Path site;
  private Path configuration;
  private Path executable;
  private WorkspaceEngine engines;

  @BeforeEach
  void setup() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
    Path root = temporary.toRealPath();
    site = Files.createDirectory(root.resolve("site"));
    configuration = root.resolve("servers.json");
    Files.writeString(
        configuration,
        "{\"sandbox\":{\"key\":\"test-key\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    executable = Files.writeString(root.resolve("ae"), "engine fixture");
    assertTrue(executable.toFile().setExecutable(true));
    engines = WorkspaceEngine.fixed(new Engine(executable));
  }

  private static final class CountingRun
      implements CommandTestHooks.NoteRun, WorldChangeTestHooks.DryRun {
    private final AtomicInteger calls = new AtomicInteger();

    @Override
    public CommandReport run(Invocation invocation) {
      assertFalse(SwingUtilities.isEventDispatchThread());
      calls.incrementAndGet();
      return new CommandReport("Finished", "", "");
    }

    @Override
    public void cancel() {}
  }

  @ParameterizedTest
  @EnumSource(
      value = CommandForm.class,
      names = {"NOTE", "DRY_RUN"})
  void aReplacedPlanCannotBeNotedOrSentToADryRun(CommandForm form) throws Exception {
    var manifest = savePlan();
    var image = ".ae/plans/" + PLAN + "/renders/iso.change.png";
    Files.createDirectories(site.resolve(image).getParent());
    Files.writeString(site.resolve(image), "render from the selected plan");
    var selection = inspect(form, PLAN, defaults().renders(Map.of(PLAN, List.of(image))).build());
    var owner = new LocalCommandRuns();
    var adapter = new CountingRun();
    String operation = form == CommandForm.NOTE ? "receiptNote" : "applyDryRun";
    var panel =
        onEdt(() -> {
          LocalCommandPanel commands =
              form == CommandForm.NOTE
                  ? CommandTestHooks.notePanel(site, () -> adapter, () -> {})
                  : WorldChangeTestHooks.dryRunPanel(site, () -> adapter, () -> {}, 6000);
          LocalCommandPanel.withOwner(commands, owner);
          LocalCommandPanel.withEngine(commands, engines);
          CommandTestHooks.applySelection(commands, selection);
          if (form == CommandForm.NOTE) {
            named(commands, "receiptNoteRememberBy", JCheckBox.class).setSelected(false);
            named(commands, "receiptNoteAvailableRenders", JList.class).setSelectedIndex(0);
          }
          return commands;
        });
    try {
      var start = onEdt(() -> button(panel, operation + "Run"));
      awaitEnabled(start);
      // In one event, so the panel cannot notice the new file and disable the button first.
      onEdt(() -> {
        assertTrue(Buttons.acts(start), "Start is available for the reviewed plan");
        replaceManifest(manifest);
        start.doClick(0);
        return null;
      });
      var entry = owner.history(site, operation).getFirst();
      awaitCompletion(entry);
      assertEquals(0, adapter.calls.get(), entry.resultText());
      assertTrue(entry.resultText().contains("plan changed"), entry.resultText());
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  @Test
  void renderKeepsInspectedPlanUntilThePickerStartsANewSelection() throws Exception {
    var manifest = savePlan();
    var defaults = defaults().build();
    var selection = inspect(CommandForm.RENDER, PLAN, defaults);
    replaceManifest(manifest);
    var panel = onEdt(() -> openRender(selection, new LocalCommandRuns()));
    try {
      var load = onEdt(() -> button(panel, "renderAllLoad"));
      awaitEnabled(load);
      assertRenderRefused(panel);
      SwingUtilities.invokeAndWait(() -> {
        panel.refreshDefaults(defaults);
        load.doClick();
      });
      awaitEnabled(load);
      assertRenderRefused(panel);
      var render =
          onEdt(() -> {
            choose(panel, "renderAllPlanPicker", PLAN);
            return button(panel, "renderAllRun");
          });
      awaitEnabled(render);
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  @Test
  void renderLaunchRequiresTheVersionThatSuppliedTheReviewedViews() throws Exception {
    var manifest = savePlan();
    var owner = new LocalCommandRuns();
    var selection = inspect(CommandForm.RENDER, PLAN, defaults().build());
    var panel = onEdt(() -> openRender(selection, owner));
    try {
      var render = onEdt(() -> button(panel, "renderAllRun"));
      awaitEnabled(render);
      // In one event, so the panel cannot notice the new file and disable the button first.
      onEdt(() -> {
        assertTrue(Buttons.acts(render), "Render is available for the reviewed plan");
        replaceManifest(manifest);
        render.doClick();
        return null;
      });
      var entry = owner.history(site, "renderAll").getFirst();
      awaitCompletion(entry);
      assertTrue(
          entry.batchReport().children().stream()
              .allMatch(child -> child.status() == RenderBatch.Status.NOT_STARTED));
      assertTrue(entry.resultText().contains("saved plan changed"), entry.resultText());
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  @Test
  void checkLaunchRefusesAReplacementUntilAnotherReceiptIsChosen() throws Exception {
    saveReceipt(RECEIPT);
    saveReceipt(OTHER_RECEIPT);
    var defaults = defaults().build();
    var selection =
        CommandTestHooks.readTarget(
            CommandForm.CHECK, new CommandTarget(site, RECEIPT, null), defaults);
    assertNull(selection.refusal());
    var calls = new AtomicInteger();
    var launched = new AtomicReference<Invocation>();
    var owner = new LocalCommandRuns();
    var panel = onEdt(() -> openCheck(selection, owner, calls, launched));
    try {
      var run = onEdt(() -> button(panel, "checkEvidenceRun"));
      assertTrue(onEdt(() -> Buttons.acts(run)));
      replaceReceipt(RECEIPT);
      SwingUtilities.invokeAndWait(() -> {
        panel.refreshDefaults(defaults);
        run.doClick();
      });
      var entry = owner.history(site, "checkEvidence").getFirst();
      awaitCompletion(entry);
      assertEquals(0, calls.get(), entry.resultText());
      assertTrue(
          entry.resultText().contains("recording this change was modified"), entry.resultText());
      awaitEnabled(run);
      SwingUtilities.invokeAndWait(() -> {
        choose(panel, "checkEvidenceReceiptPicker", OTHER_RECEIPT);
        run.doClick();
      });
      var retry = owner.history(site, "checkEvidence").getLast();
      assertNotSame(entry, retry, "The second receipt must start a new check.");
      awaitCompletion(retry);
      assertEquals(1, calls.get(), retry.resultText());
      assertEquals(
          List.of("--json", "check", OTHER_RECEIPT, "--snapshot", SNAPSHOT),
          launched.get().arguments());
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  @Test
  void checkPreflightReadsAReceiptChosenInThePickerAgain() throws Exception {
    saveReceipt(RECEIPT);
    var record = saveReceipt(OTHER_RECEIPT);
    var defaults = defaults().build();
    var selection = inspect(CommandForm.CHECK, RECEIPT, defaults);
    var calls = new AtomicInteger();
    var owner = new LocalCommandRuns();
    var panel = onEdt(() -> openCheck(selection, owner, calls, new AtomicReference<>()));
    try {
      SwingUtilities.invokeAndWait(
          () -> choose(panel, "checkEvidenceReceiptPicker", OTHER_RECEIPT));
      Files.writeString(record, rolledBack(record));
      SwingUtilities.invokeAndWait(() -> {
        var run = button(panel, "checkEvidenceRun");
        assertTrue(Buttons.acts(run), "The picker still shows the original reading");
        run.doClick(0);
      });
      var entry = owner.history(site, "checkEvidence").getFirst();
      awaitCompletion(entry);
      assertEquals(OTHER_RECEIPT, entry.invocation.arguments().get(2));
      assertEquals(0, calls.get(), entry.resultText());
      assertTrue(
          entry.resultText().contains(CommandTestHooks.CHECK_ROLLED_BACK), entry.resultText());
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  @Test
  void checkReportsTheEngineRefusalWhenAReceiptChangesAfterPreflight() throws Exception {
    var ae = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(ae), "An installed Engine is required");
    var resources = TestEngine.projectRoot().resolve("app/src/test/resources");
    var source = resources.resolve("contracts/plan-directory/one-box");
    for (var path : List.of("site.ae", "floor.ae", ".ae/snapshots", ".ae/registry"))
      copyTree(source.resolve(path), site.resolve(path));
    WorldServeFixture.convert(ae, site);
    var scope = WorldServeFixture.scope(ae, site);
    var entries = Path.of(".ae-world/history/entries");
    var history = resources.resolve("contracts/receipt-store");
    copyReceipts(scope.world(), history.resolve("applied"), site.resolve(entries));
    copyReceipts(scope.world(), history.resolve("rolled-back"), site.resolve("rolled-back"));
    var choices = CommandTestHooks.loadDefaults(scope, null, null, null, Set.of(CommandForm.CHECK));
    var snapshot = choices.snapshots().ids().getFirst();
    var receipt = ReceiptInspection.inspect(scope.world(), RECEIPT);
    assertEquals(ReceiptInspection.Status.UNVERIFIED, receipt.status(), receipt.reason());
    var selection =
        CommandTestHooks.readTarget(
            CommandForm.CHECK, new CommandTarget(scope, RECEIPT, receipt.version()), choices);
    assertNull(selection.refusal());
    var launcher = changeReceiptOnCheck(ae, entries);
    var owner = new LocalCommandRuns();
    var panel =
        onEdt(() -> {
          var check = new CheckEvidencePanel(site, () -> {});
          LocalCommandPanel.withEngine(check, WorkspaceEngine.fixed(new Engine(launcher)));
          LocalCommandPanel.withOwner(check, owner);
          LocalCommandPanel.withDefaults(check, choices);
          return CommandTestHooks.withSelection(check, selection);
        });
    try {
      SwingUtilities.invokeAndWait(() -> button(panel, "checkEvidenceRun").doClick(0));
      var entry = owner.history(site, "checkEvidence").getFirst();
      awaitCompletion(entry);
      assertEquals(
          List.of("--json", "check", RECEIPT, "--snapshot", snapshot),
          entry.invocation.arguments());
      var checked =
          assertInstanceOf(
              CommandReport.Check.class, entry.report().observation(), entry.resultText());
      var refused = assertInstanceOf(CheckEvents.NotChecked.class, checked.result());
      assertEquals("not_done", refused.findings().getFirst().cause(), entry::resultText);
      awaitState(
          () ->
              named(panel, "checkEvidenceSummary", JTextComponent.class)
                  .getText()
                  .startsWith("This applied change could not be checked."),
          "the Engine refusal in the Check form");
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private static void copyReceipts(WorldFormat world, Path fixture, Path entries)
      throws IOException {
    copyTree(fixture.resolve("receipts"), entries);
    try (var receipts = Files.list(entries)) {
      for (var directory : receipts.toList()) {
        var record = directory.resolve("receipt.json");
        var data = new TreeMap<>(Json.object(Json.read(record)));
        data.put("world", world.world());
        data.put("assembly", world.assembly());
        data.put("format", 2L);
        Files.writeString(record, Json.encode(data));
      }
    }
  }

  private Path changeReceiptOnCheck(Path ae, Path entries) throws IOException {
    // Change the receipt after Studio has rechecked its target, at the actual Engine boundary.
    var quotedEngine = "'" + ae.toString().replace("'", "'\\''") + "'";
    var launcher =
        Files.writeString(
            executable,
            """
            #!/bin/sh
            export AE_LOG=off
            if [ "$2" = check ]; then
              cp -R rolled-back/. "%s" || exit 1
            fi
            exec %s "$@"
            """
                .formatted(entries, quotedEngine));
    return launcher;
  }

  @ParameterizedTest
  @EnumSource(
      value = MutationReview.Mode.class,
      names = {"APPLY", "ROLLBACK"})
  void mutationReviewRefusesReplacementAndAllowsReselection(MutationReview.Mode mode)
      throws Exception {
    boolean apply = mode == MutationReview.Mode.APPLY;
    var record = apply ? savePlan() : copyRollbackSite();
    var form = apply ? CommandForm.APPLY : CommandForm.ROLLBACK;
    var id = apply ? PLAN : RECEIPT;
    var defaults = defaults().build();
    var selection = inspect(form, id, defaults);
    if (apply) replaceManifest(record);
    else replaceRollbackReceipt(record);
    var runs = new MutationRuns();
    var panel = onEdt(() -> openMutation(mode, runs, selection, MutationReview::capture));
    try {
      var review = onEdt(() -> button(panel, "mutationReview"));
      var submit = onEdt(() -> WorldChangeTestHooks.button(panel, "mutationSubmit"));
      awaitState(() -> review.isEnabled() || submit.isVisible(), "review outcome");
      assertFalse(onEdt(submit::isVisible), "A replacement reached confirmation");
      var details = onEdt(() -> named(panel, "mutationArguments", JTextArea.class).getText());
      assertTrue(
          details.contains(apply ? "plan changed" : "recording this change was modified"), details);
      SwingUtilities.invokeAndWait(() -> {
        panel.refreshDefaults(defaults);
        choose(panel, "mutationArtifactPicker", id);
        review.doClick();
      });
      awaitState(submit::isVisible, "confirmation after choosing the replacement");
      assertTrue(runs.history(site).isEmpty());
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  @Test
  void applyReviewCannotCaptureAReplacementThenMatchTheRestoredPlan() throws Exception {
    var manifest = savePlan();
    var original = Files.readString(manifest);
    var selection = inspect(CommandForm.APPLY, PLAN, defaults().build());
    var panel =
        onEdt(() ->
            openMutation(
                MutationReview.Mode.APPLY,
                new MutationRuns(),
                selection,
                (mode, engine, root, config, server, id) -> {
                  assertFalse(SwingUtilities.isEventDispatchThread());
                  replaceManifest(manifest);
                  var captured = MutationReview.capture(mode, engine, root, config, server, id);
                  Files.writeString(manifest, original);
                  return captured;
                }));
    try {
      var review = onEdt(() -> button(panel, "mutationReview"));
      var submit = onEdt(() -> WorldChangeTestHooks.button(panel, "mutationSubmit"));
      awaitState(() -> review.isEnabled() || submit.isVisible(), "review outcome");
      assertFalse(onEdt(submit::isVisible), "A replacement reached confirmation");
      var details = onEdt(() -> named(panel, "mutationArguments", JTextArea.class).getText());
      assertTrue(details.contains("A file changed while Studio was preparing"), details);
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private MutationPanel openMutation(
      MutationReview.Mode mode,
      MutationRuns runs,
      CommandForm.Selection selection,
      MutationPanel.Capture capture) {
    var review = new MutationPanel(site, runs, mode, engines, capture);
    review.openSelection(selection);
    return review;
  }

  private RenderAllPanel openRender(CommandForm.Selection selection, LocalCommandRuns owner) {
    var panel =
        new RenderAllPanel(
            site,
            () -> {},
            (root, id) -> {
              assertFalse(SwingUtilities.isEventDispatchThread());
              return PlanInspection.inspect(root, id);
            },
            CommandSelectionTest::unexpectedRender);
    LocalCommandPanel.withOwner(panel, owner);
    LocalCommandPanel.withEngine(panel, engines);
    return CommandTestHooks.withSelection(panel, selection);
  }

  private static LocalCommandRuns.BatchRun unexpectedRender(List<Invocation> commands) {
    return new LocalCommandRuns.BatchRun() {
      public List<Invocation> invocations() {
        return commands;
      }

      public RenderBatch.Result run(LocalCommandRuns.Entry progress) {
        throw new AssertionError("A changed render plan reached launch");
      }

      public void cancel() {}
    };
  }

  private static void assertRenderRefused(RenderAllPanel panel) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var discovery = named(panel, "renderAllDiscovery", JTextComponent.class).getText();
      BlockedButtons.assertInert(button(panel, "renderAllRun"));
      assertTrue(discovery.contains("plan changed"), discovery);
    });
  }

  private CheckEvidencePanel openCheck(
      CommandForm.Selection selection,
      LocalCommandRuns owner,
      AtomicInteger calls,
      AtomicReference<Invocation> launched) {
    var panel =
        new CheckEvidencePanel(
            site,
            () ->
                new CheckEvidencePanel.Run() {
                  public CommandReport run(Invocation invocation) {
                    assertFalse(SwingUtilities.isEventDispatchThread());
                    calls.incrementAndGet();
                    launched.set(invocation);
                    return new CommandReport("Checked", "", "");
                  }

                  public void cancel() {}
                },
            () -> {});
    LocalCommandPanel.withOwner(panel, owner);
    LocalCommandPanel.withEngine(panel, engines);
    return CommandTestHooks.withSelection(panel, selection);
  }

  private CommandFixture defaults() {
    return new CommandFixture(site)
        .plans(List.of(PLAN), PLAN)
        .receipts(List.of(RECEIPT, OTHER_RECEIPT), OTHER_RECEIPT)
        .receiptStatuses(
            Map.of(
                RECEIPT,
                new RecordedStatus("apply", "done"),
                OTHER_RECEIPT,
                new RecordedStatus("apply", "done")))
        .rollback(List.of(RECEIPT))
        .snapshots(List.of(SNAPSHOT), SNAPSHOT)
        .servers(configuration, List.of("sandbox"), "sandbox")
        .archive(site.resolve("assets.zip").toString());
  }

  private CommandForm.Selection inspect(CommandForm form, String id, CommandDefaults defaults) {
    var version =
        form.usesPlan()
            ? PlanInspection.inspect(site, id).version()
            : ReceiptInspection.inspect(site, id).version();
    var selection =
        CommandTestHooks.readTarget(form, new CommandTarget(site, id, version), defaults);
    assertNull(selection.refusal());
    return selection;
  }

  private Path savePlan() throws IOException {
    var path = Path.of(".ae", "plans", PLAN);
    var fixture = Path.of("src/test/resources/contracts/plan-directory/views").resolve(path);
    var destination = site.resolve(path);
    copyTree(fixture, destination);
    return destination.resolve("manifest.json");
  }

  private Path copyRollbackSite() throws IOException {
    copyTree(Path.of("src/test/resources/ownership-index/merged-claim"), site);
    return site.resolve("receipts").resolve(RECEIPT).resolve("receipt.json");
  }

  private static void copyTree(Path fixture, Path destination) throws IOException {
    try (var files = Files.walk(fixture)) {
      for (var file : files.toList()) {
        var copy = destination.resolve(fixture.relativize(file));
        if (Files.isDirectory(file)) Files.createDirectories(copy);
        else Files.copy(file, copy, StandardCopyOption.REPLACE_EXISTING);
      }
    }
  }

  private void replaceManifest(Path manifest) throws IOException {
    var before = PlanInspection.inspect(site, PLAN);
    var changed = new TreeMap<>(Json.object(Json.read(manifest)));
    Json.object(changed.get("info")).put("snapshot", "sha256:" + "f".repeat(64));
    Files.writeString(manifest, Json.encode(changed));
    var after = PlanInspection.inspect(site, PLAN);
    assertEquals(PlanInspection.Status.UNVERIFIED, after.status(), after.reason());
    assertEquals(before.manifest().views(), after.manifest().views());
    assertNotEquals(before.version(), after.version());
  }

  private void replaceRollbackReceipt(Path path) throws IOException {
    var before = ReceiptInspection.inspect(site, RECEIPT);
    var changed = new TreeMap<>(Json.object(Json.read(path)));
    var result = Json.object(changed.get("result"));
    result.put("finished_tick", (long) result.get("finished_tick") + 1);
    Files.writeString(path, Json.encode(changed));
    var after = ReceiptInspection.inspect(site, RECEIPT);
    assertEquals(ReceiptInspection.Status.UNVERIFIED, after.status(), after.reason());
    assertNotEquals(before.version(), after.version());
  }

  private Path saveReceipt(String id) throws IOException {
    return new ApplyReceiptFixture(id, PLAN, "sandbox").save(site);
  }

  private static String rolledBack(Path file) throws IOException {
    var changed = new TreeMap<>(Json.object(Json.read(file)));
    changed.put("state", "rolled_back");
    return Json.encode(changed);
  }

  private void replaceReceipt(String id) throws IOException {
    var before = ReceiptInspection.inspect(site, id);
    new ApplyReceiptFixture(id, PLAN, "other").save(site);
    var after = ReceiptInspection.inspect(site, id);
    assertEquals(ReceiptInspection.Status.UNVERIFIED, after.status(), after.reason());
    assertNotEquals(before.version(), after.version());
  }

  private static void choose(Container panel, String picker, String id) {
    named(panel, picker, JComboBox.class).setSelectedItem(id);
  }

  private static JButton button(Container panel, String name) {
    if (panel instanceof MutationPanel mutation) {
      var action = WorldChangeTestHooks.button(mutation, name);
      if (action != null) return action;
    }
    return named(panel, name, JButton.class);
  }

  private static <T extends Component> T named(Container panel, String name, Class<T> type) {
    for (var component : panel.getComponents()) {
      if (name.equals(component.getName())) return type.cast(component);
      if (component instanceof Container nested) {
        var found = named(nested, name, type);
        if (found != null) return found;
      }
    }
    return null;
  }
}
