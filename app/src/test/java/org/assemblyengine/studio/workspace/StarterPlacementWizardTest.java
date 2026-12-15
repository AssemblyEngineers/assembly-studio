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
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.ServeError;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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

  @Test
  void aSiteChangeAfterAnObstructionStopsTheNextRead() throws Exception {
    assumeTrue(Files.isExecutable(AE), "The packaged Engine is required");
    var wizard = new StartHarness(temporary, true);
    try {
      fetch(wizard, new Terrain(-64, 384, true));
      var reads = new AtomicInteger();
      var local = StarterProbe.local();
      StartHarness.onEdt(() ->
          wizard.journey.starterProbe =
              (engine, site, query) -> {
                var result = local.read(Engine.of(AE), site, query);
                if (reads.incrementAndGet() == 1)
                  Files.writeString(site.resolve("site.ae"), "# Edited\n");
                return result;
              });
      wizard.click("startAddExample");
      wizard.await(
          "the site change", () -> wizard.shown("startExampleNote").contains("site changed"));
      assertEquals(1, reads.get());
      assertTrue(Files.notExists(wizard.site().resolve("plots")));
    } finally {
      wizard.close();
    }
  }

  @Test
  void anUnavailableProbeDoesNotMoveTheFixedHeightExampleIntoTheShortDimension() throws Exception {
    var wizard = new StartHarness(temporary, true);
    try {
      fetch(wizard, new Terrain(0, 80, false));
      StartHarness.onEdt(() ->
          wizard.journey.starterProbe =
              (engine, site, query) -> {
                throw ServeError.of(-32601, "Method not found", Map.of());
              });
      wizard.click("startAddExample");
      wizard.await(
          "the older Engine limitation",
          () -> wizard.shown("startExampleNote").contains("cannot check"));
      assertFalse(
          StartHarness.onEdt(() -> wizard.find(JButton.class, "startAddExample").isVisible()));
      assertTrue(Files.notExists(wizard.site().resolve("plots")));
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
      var reads = new AtomicInteger();
      var local = StarterProbe.local();
      StartHarness.onEdt(() ->
          wizard.journey.starterProbe =
              (engine, site, query) -> {
                reads.incrementAndGet();
                return local.read(Engine.of(AE), site, query);
              });
      var offered = wizard.text("startExampleNote");
      assertTrue(
          StartHarness.onEdt(() -> wizard.find(JButton.class, "startAddExample").isVisible()),
          offered);
      wizard.click("startAddExample");
      wizard.await(
          "the placement result", () -> wizard.find(JButton.class, "startNext").isEnabled());
      var site = wizard.site();
      var note = wizard.text("startExampleNote");
      assertTrue(note.contains("Added plots/post.ae"), note);
      assertEquals(terrain.obstructed() ? 2 : 1, reads.get());
      assertTrue(
          Files.readString(site.resolve(POST))
              .contains("min = [%d, 64, %d] max = [%d, %d, %d]".formatted(x, z, x, roof - 1, z)));
      assertTrue(
          Files.readString(site.resolve(CANOPY))
              .contains(
                  "min = [%d, %d, %d] max = [%d, %d, %d]"
                      .formatted(x, roof, z, x + 2, roof, z + 2)));
      wizard.click("startNext");
      assertEquals(List.of(site), wizard.opened);
    } finally {
      wizard.close();
    }
    openAndPlan(wizard, DemoSite.openLocal(wizard.opened.getFirst()), inputs);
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
    var inputs = terrain.save(wizard.site());
    Files.writeString(bin.resolve("snapshot.out"), fetchEvents("snapshot", inputs.snapshot()));
    Files.writeString(bin.resolve("registry.out"), fetchEvents("registry", inputs.registry()));
    wizard.click("startNext");
    wizard.await(
        "fetch completion",
        () -> "Open the site".equals(wizard.find(JButton.class, "startNext").getText()));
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
          return new WorkspaceView(
              local,
              path -> {},
              theme -> {},
              null,
              wizard.preferences,
              mutations,
              new LocalCommandRuns(mutations.ownership()),
              new SessionOperations(),
              LanguageStartup::forWorkspace,
              WorkspaceEngine.fixed(Engine.of(AE)));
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
        var form = new PlanGenerationPanel(path, () -> {});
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
