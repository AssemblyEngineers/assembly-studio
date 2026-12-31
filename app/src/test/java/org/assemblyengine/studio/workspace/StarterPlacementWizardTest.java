package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.contracts.SiteFile;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.plan.ArtifactBrowserTest;
import org.assemblyengine.studio.workspace.plan.PlanGenerationPanel;
import org.assemblyengine.studio.workspace.plan.PlanTestHooks;
import org.assemblyengine.studio.workspace.setup.StartHarness;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class StarterPlacementWizardTest {
  private static final Path AE = TestEngine.runtime().resolve("ae");
  private static final Path POST = Path.of("plots/post.ae");
  private static final Path CANOPY = Path.of("plots/east.ae");
  private static final int SIDE = 16;
  private static final int CELLS_PER_LAYER = SIDE * SIDE;
  private static final int GROUND = 63;
  private static final int LOG_TOP = 88;
  private static final String BOX = "{\"count_x\":1,\"count_z\":1,\"cx\":-1,\"cz\":-1}";
  private static final String GROUND_AND_AIR =
      """
      {"block":"minecraft:stone","properties":{}},{"block":"minecraft:air","properties":{}}
      """
          .strip();
  private static final String LOG =
      """
      {"block":"minecraft:oak_log","properties":{"axis":"y"}}
      """
          .strip();

  @TempDir Path temporary;

  @Test
  void aShortDimensionFitsTheCanopyAtItsCeiling() throws Exception {
    visit(new Terrain(0, 80, false), -3, -3, 79);
  }

  @Test
  void anObstructedCanopyGetsAnotherFootprintInTheSameRegion() throws Exception {
    visit(new Terrain(-64, 384, true), -6, -3, 88);
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({"placement-clear, 1", "placement-obstructed, 2", "placement-change-site, 1"})
  void theWizardProbesAgainOnTheSameConnectionOnlyIfTheSiteIsUnchanged(String mode, int probes)
      throws Exception {
    boolean changeSite = mode.equals("placement-change-site");
    var wizard = new StartHarness(temporary, true);
    try {
      fetch(wizard, new Terrain(-64, 384, !mode.equals("placement-clear")));
      var wire = useProbeFixture(wizard, mode);
      wizard.click("startAddExample");
      var note = changeSite ? "world changed" : "Added main/plots/post.ae";
      wizard.await("the placement decision", () -> wizard.shown("startExampleNote").contains(note));
      assertTrue(LiveLanguageServer.awaitClosed(Duration.ofSeconds(8)));
      var methods =
          Files.readAllLines(wire).stream()
              .map(Json::parse)
              .map(Json::object)
              .map(entry -> entry.get("method"))
              .filter(String.class::isInstance)
              .map(String.class::cast)
              .filter(method -> !method.equals("ae/elements"))
              .toList();
      var expected = new ArrayList<>(List.of("initialize", "initialized"));
      expected.addAll(Collections.nCopies(probes, "ae/scene/probeColumns"));
      expected.addAll(List.of("shutdown", "exit"));
      assertEquals(expected, methods);
      if (changeSite) assertTrue(Files.notExists(wizard.site().resolve("main/plots")));
      else assertTrue(Files.isRegularFile(wizard.site().resolve("main").resolve(CANOPY)));
    } finally {
      wizard.close();
    }
  }

  private Path useProbeFixture(StartHarness wizard, String mode) throws Exception {
    var folder = Files.createDirectory(temporary.resolve("probe"));
    var executable = folder.resolve("ae");
    try (var fixture = getClass().getResourceAsStream("setup/starter-probe-ae.py")) {
      Files.copy(fixture, executable);
    }
    assertTrue(executable.toFile().setExecutable(true));
    var source = Files.readString(executable);
    var end = source.indexOf('\n') + 1;
    Files.writeString(
        executable,
        source.substring(0, end)
            + "import os, sys\nif sys.argv[1:2] == ['world']:\n    os.execv('"
            + wizard.ae.executable()
            + "', ['ae'] + sys.argv[1:])\n"
            + source.substring(end));
    Files.writeString(folder.resolve("mode"), mode);
    StartHarness.onEdt(() -> wizard.useEngine(Engine.of(executable)));
    return folder.resolve("wire.jsonl");
  }

  @Test
  void anUnavailableProbeDoesNotMoveTheFixedHeightExampleIntoTheShortDimension() throws Exception {
    var wizard = new StartHarness(temporary, true);
    try {
      fetch(wizard, new Terrain(0, 80, false));
      StartHarness.onEdt(
          () -> wizard.failStarterProbe(() -> ServeError.of(-32601, "Method not found", Map.of())));
      wizard.click("startAddExample");
      wizard.await(
          "the older Engine limitation",
          () -> wizard.shown("startExampleNote").contains("cannot check"));
      assertFalse(
          StartHarness.onEdt(() -> wizard.find(JButton.class, "startAddExample").isVisible()));
      assertTrue(Files.notExists(wizard.site().resolve("main/plots")));
    } finally {
      wizard.close();
    }
  }

  private void visit(Terrain terrain, int x, int z, int roof) throws Exception {
    assumeTrue(Files.isExecutable(AE), "The packaged Engine is required");
    var wizard = new StartHarness(temporary, true);
    Inputs inputs;
    try {
      inputs = fetch(wizard, terrain);
      var legacy = wizard.site().resolveSibling("fixture");
      Files.writeString(
          legacy.resolve("site.ae"),
          SiteFile.forRegion(
              "harbor", "minecraft:overworld", terrain.minY(), terrain.height(), -1, -1, 1, 1));
      StartHarness.onEdt(() -> wizard.useLegacyProbe(legacy, Engine.of(AE)));
      var offered = wizard.text("startExampleNote");
      assertTrue(
          StartHarness.onEdt(() -> wizard.find(JButton.class, "startAddExample").isVisible()),
          offered);
      wizard.click("startAddExample");
      wizard.await(
          "the placement result",
          () -> StartHarness.pressable(wizard.find(JButton.class, "startNext")));
      var site = wizard.site();
      var note = wizard.text("startExampleNote");
      assertTrue(note.contains("Added main/plots/post.ae"), note);
      assertTrue(
          Files.readString(site.resolve("main").resolve(POST))
              .contains("min = [%d, 64, %d] max = [%d, %d, %d]".formatted(x, z, x, roof - 1, z)));
      assertTrue(
          Files.readString(site.resolve("main").resolve(CANOPY))
              .contains(
                  "min = [%d, %d, %d] max = [%d, %d, %d]"
                      .formatted(x, roof, z, x + 2, roof, z + 2)));
      wizard.click("startNext");
      assertEquals(List.of(site), wizard.opened);
    } finally {
      wizard.close();
    }
    var world = wizard.opened.getFirst();
    var legacy = world.resolveSibling("fixture");
    var stateDir = wizard.preferences.siteStatesDirectory();
    var state = SiteStateStore.open(wizard.worldSettings(), world).load();
    state =
        state.withTabs(
            new org.assemblyengine.studio.settings.SiteState.Tabs(
                List.of(
                    new org.assemblyengine.studio.settings.SiteState.OpenTab(POST.toString(), 1, 7),
                    new org.assemblyengine.studio.settings.SiteState.OpenTab(
                        CANOPY.toString(), 1, 7)),
                POST.toString()));
    SiteStateStore.open(stateDir, legacy).queueSave(state).get();
    wizard.preferences.setSiteTrust(legacy, true);
    Files.move(world.resolve("main/plots"), legacy.resolve("plots"));
    openAndPlan(wizard, DemoSite.openLocal(legacy), inputs);
  }

  private static Inputs fetch(StartHarness wizard, Terrain terrain) throws Exception {
    var bin = wizard.ae.executable().getParent();
    Files.writeString(
        bin.resolve("info.out"),
        """
        {"command":"info","event":"started","server":"main"}
        {"dimensions":[{"height":%d,"id":"minecraft:overworld","min_y":%d}],"event":"finished","game":"1.20.1","mod":"0.2.0","protocol":"0.2.0"}
        """
            .formatted(terrain.height(), terrain.minY()));
    wizard.goTo(3);
    wizard.set("startRegionX", "-1");
    wizard.set("startRegionZ", "-1");
    wizard.set("startRegionCountX", "1");
    wizard.set("startRegionCountZ", "1");
    wizard.click("startNext");
    wizard.click("startNext");
    var inputs = terrain.save(Files.createDirectory(wizard.site().resolveSibling("fixture")));
    Files.writeString(bin.resolve("snapshot.out"), fetchEvents("snapshot", inputs.snapshot()));
    Files.writeString(bin.resolve("registry.out"), fetchEvents("registry", inputs.registry()));
    wizard.click("startNext");
    wizard.await(
        "fetch completion",
        () -> "Open the world".equals(wizard.find(JButton.class, "startNext").getText()));
    try (var stores = Files.walk(wizard.site().resolveSibling("fixture/.ae"))) {
      for (var file : stores.filter(Files::isRegularFile).toList()) {
        var relative = wizard.site().resolveSibling("fixture/.ae").relativize(file);
        var target = wizard.site().resolve(".ae-world").resolve(relative);
        Files.createDirectories(target.getParent());
        Files.copy(file, target);
      }
    }
    return inputs;
  }

  private static String fetchEvents(String kind, Path saved) {
    return """
    {"command":"fetch %s","event":"started","server":"main"}
    {"event":"finished","path":"%s"}
    """
        .formatted(kind, saved.getParent().getParent().getParent().relativize(saved));
  }

  private static void openAndPlan(StartHarness wizard, DemoSite local, Inputs inputs)
      throws Exception {
    var view =
        StartHarness.onEdt(() -> {
          var mutations = new MutationRuns();
          return WorkspaceView.of(local)
              .changeTheme(theme -> {})
              .preferences(wizard.preferences)
              .mutationRuns(mutations)
              .engine(WorkspaceEngine.fixed(Engine.of(AE)))
              .build();
        });
    try {
      wizard.await("both saved design tabs", () -> view.editorPanel().openTabs().size() == 2);
      assertEquals(
          List.of(POST, CANOPY),
          StartHarness.onEdt(
              () -> view.editorPanel().openTabs().stream().map(tab -> tab.editor.file()).toList()));
      try {
        wizard.await(
            "the design check with saved inputs",
            () ->
                local.lsp().checkedWithChosenInputs()
                    && view.unavailableReason(CommandFlow.PLAN) == null);
      } catch (AssertionError timeout) {
        var reason = StartHarness.onEdt(() -> view.unavailableReason(CommandFlow.PLAN));
        throw new AssertionError(
            reason + " " + local.lsp().state() + " " + local.lsp().diagnostics(), timeout);
      }
      runPlan(wizard, view, local.root(), inputs);
    } finally {
      StartHarness.onEdt(view::dispose);
    }
  }

  private static void runPlan(StartHarness wizard, WorkspaceView view, Path site, Inputs inputs)
      throws Exception {
    var panel = new AtomicReference<PlanGenerationPanel>();
    StartHarness.onEdt(() -> {
      view.configurePlanPanel(path -> {
        var form = PlanTestHooks.planGenerationPanel(path, () -> {});
        panel.set(form);
        return form;
      });
      MenuBars.dispatch(view, CommandFlow.PLAN);
    });
    wizard.await("Create plan to open", () -> panel.get() != null);
    try {
      var run = ArtifactBrowserTest.named(panel.get(), JButton.class, "planGenerationRun");
      assertNotNull(run);
      wizard.await("saved plan inputs", run::isEnabled);
      StartHarness.onEdt(() -> run.doClick(0));
      wizard.await(
          "local plan",
          () ->
              view.commandRuns().history(site, "planGeneration").stream()
                  .anyMatch(entry -> !entry.running()));
      var entry = view.commandRuns().history(site, "planGeneration").getFirst();
      var report =
          assertInstanceOf(
              CommandReport.Plan.class, entry.report().observation(), entry.resultText());
      var plan = assertInstanceOf(PlanEvents.Finished.class, report.result(), entry.resultText());
      assertEquals(List.of(), plan.findings());
      assertTrue(Files.isRegularFile(site.resolve(plan.path()).resolve("manifest.json")));
      assertEquals(inputs.planArguments(), entry.invocation.arguments());
    } finally {
      StartHarness.onEdt(panel.get()::close);
    }
  }

  private record Inputs(Path snapshot, Path registry) {
    List<String> planArguments() {
      return List.of(
          "--json", "plan", "--snapshot", digest(snapshot), "--registry", digest(registry));
    }
  }

  private record Terrain(int minY, int height, boolean obstructed) {
    Inputs save(Path site) throws Exception {
      var palette = obstructed ? GROUND_AND_AIR + "," + LOG : GROUND_AND_AIR;
      var tile =
          store(
              site,
              "snapshots",
              """
              {"box":%s,"chunks":[{"chunk":[-1,-1],"palette":[%s],"runs":%s,"status":"ok"}],"dimension":"minecraft:overworld","height":%d,"min_y":%d,"tick":1}
              """
                  .formatted(BOX, palette, Json.encode(runs()), height, minY)
                  .strip());
      var manifest =
          store(
              site,
              "manifests",
              """
              {"dimension":"minecraft:overworld","height":%d,"min_y":%d,"tick":1,"tiles":[{"box":%s,"digest":"%s"}]}
              """
                  .formatted(height, minY, BOX, digest(tile))
                  .strip());
      var registry =
          store(
              site,
              "registry",
              """
              {"blocks":{"minecraft:air":{"mod":"minecraft","states":{"default":{},"properties":{}},"traits":{"block_entity":false}},"minecraft:glass":{"mod":"minecraft","states":{"default":{},"properties":{}},"traits":{"block_entity":false}},"minecraft:oak_log":{"mod":"minecraft","states":{"default":{"axis":"y"},"properties":{"axis":["x","y","z"]}},"traits":{"block_entity":false,"sturdy":[{"faces":["up"],"when":{"axis":"y"}}]}},"minecraft:stone":{"mod":"minecraft","states":{"default":{},"properties":{}},"traits":{"block_entity":false,"sturdy":[{"faces":["up"],"when":{}}]}}},"game":"1.20.1","mods":{"minecraft":"1.20.1"}}
              """
                  .strip());
      return new Inputs(manifest, registry);
    }

    private List<Integer> runs() {
      int solid = (GROUND + 1 - minY) * CELLS_PER_LAYER;
      int total = height * CELLS_PER_LAYER;
      if (!obstructed) return List.of(0, solid, 1, total - solid);
      // The run order is Y, Z, X. The trunk at local (13, 13) rises to the original canopy.
      int anchor = 13 * SIDE + 13;
      var runs = new ArrayList<>(List.of(0, solid, 1, anchor));
      for (int y = GROUND + 1; y < LOG_TOP; y++) runs.addAll(List.of(2, 1, 1, CELLS_PER_LAYER - 1));
      int top = (LOG_TOP - minY) * CELLS_PER_LAYER + anchor;
      runs.addAll(List.of(2, 1, 1, total - top - 1));
      return runs;
    }
  }

  private static String digest(Path stored) {
    return stored.getFileName().toString().replace(".json", "");
  }

  private static Path store(Path site, String kind, String value) throws Exception {
    var bytes = value.getBytes(StandardCharsets.UTF_8);
    var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    var directory = Files.createDirectories(site.resolve(".ae").resolve(kind));
    return Files.write(directory.resolve(digest + ".json"), bytes);
  }
}
