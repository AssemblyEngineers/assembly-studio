package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import javax.swing.JButton;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.UrbanInfrastructureSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.PlanGeneration;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Snow that falls on posts after their solve stops the plan and leaves nothing out of date, so
/// only a solve of the posts by name takes the snow along. Against the pinned engine, on Urban
/// Infrastructure's fixture site with a design and a flat world of this test's own. No window
/// opens.
class RealSnowAfterSolveTest {
  private static final Path DESIGN = Path.of("bay/bridge.ae");
  private static final String ACTION = "extension.urban-infrastructure.action.solve-posts";
  private static final String FENCE = "minecraft:dark_oak_fence";

  private static final int MIN_Y = -64;
  private static final int HEIGHT = 384;
  private static final int GROUND = -61;
  private static final List<Integer> ROW = List.of(2, 6, 10, 14);

  @TempDir Path temporary;
  private WorkspaceView view;
  private LanguageServer engine;
  private Path ae;
  private Path site;
  private WorldInspection.World world;

  private record Cell(int x, int y, int z) {}

  @AfterEach
  void dispose() throws Exception {
    if (view != null)
      edt(() -> {
        view.dispose();
        return null;
      });
  }

  @Test
  void solveStartsFromStudioOverSnowOnBuiltPostsAndTheNextPlanHasNoneOfIt() throws Exception {
    open();
    var registry = registry();
    var bank = new LinkedHashMap<Cell, Map<String, Object>>();
    for (int z = ROW.getFirst(); z <= ROW.getLast(); z++)
      bank.put(new Cell(2, GROUND + 1, z), block("minecraft:dirt", Map.of()));
    var ground = snapshot(bank);
    choose(ground, registry);
    solveEverything();

    // The plan of the first posts, taken as built, and then the move.
    var built = new LinkedHashMap<>(bank);
    var first = plan(ground, registry);
    assertEquals(List.of(), codes(first), first.toString());
    var posts = fences(first);
    assertEquals(ROW.size(), posts.size(), posts.toString());
    built.putAll(posts);
    var standing = snapshot(built);
    choose(standing, registry);
    Files.writeString(site.resolve(DESIGN), row(4));
    until("see the move", () -> pending() == 1);
    solveEverything();

    var snow = new LinkedHashMap<>(built);
    for (var post : posts.keySet())
      snow.put(new Cell(post.x(), post.y() + 1, post.z()), snowLayer());
    for (var at : bank.keySet()) snow.put(new Cell(at.x(), at.y() + 1, at.z()), snowLayer());
    var snowed = snapshot(snow);
    choose(snowed, registry);
    until("find the snow", () -> !errors().isEmpty());
    assertEquals(List.of("AE5004"), errors());
    assertEquals(0, pending(), "nothing is out of date");
    assertEquals(List.of("AE5004"), codes(plan(snowed, registry)));

    selectPosts();
    edt(() -> {
      offerSolve();
      return null;
    });
    until("offer Solve", () -> solve().isEnabled());
    assertEquals(ACTION, edt(() -> solve().getClientProperty("studio.actionId")));
    edt(() -> {
      solve().doClick(0);
      return null;
    });
    reviewAndAccept();

    var after = plan(snowed, registry);
    assertFalse(codes(after).contains("AE5004"), after.toString());
    assertEquals(List.of(), codes(after));
  }

  /// Urban Infrastructure publishes no solve status of its own, so the test publishes one for it,
  /// with the request that its Solve button makes. That puts the run widget's Solve on the posts.
  private void offerSolve() {
    var module =
        view.extensionSession().loadedModules().stream()
            .filter(loaded -> loaded.name().equals("urban_infrastructure"))
            .findFirst()
            .orElseThrow()
            .context();
    module.action(
        new Contributions.Action(
            "solve-posts",
            "Solve posts",
            "Propose the blocks of posts.",
            Optional.empty(),
            Optional.empty(),
            Optional::empty,
            () -> module.jobs().start(Jobs.Request.forElement("fixtures", "bay.posts", true))));
    module.publishSolveStatus(
        Optional.of(
            new Contributions.SolveStatus(
                "bay.posts",
                Contributions.SolveStanding.SOLVED,
                Optional.of("solve-posts"),
                Optional.empty(),
                Optional.empty())));
    module.refreshActionAvailability();
  }

  private boolean loaded() {
    return view.extensionSession().loadedModules().stream()
        .anyMatch(module -> module.name().equals("urban_infrastructure"));
  }

  private void open() throws Exception {
    ae = TestEngine.runtime().resolve("ae").toAbsolutePath().normalize();
    assumeTrue(Files.isExecutable(ae), "pinned runtime absent at " + ae);
    var fixture = UrbanInfrastructureSite.copyTo(temporary.resolve("site"));
    site = fixture.site().toRealPath();
    // The fixture's own elements have nothing to do with these posts.
    try (var files = Files.list(site)) {
      for (var file : files.toList()) {
        var name = file.getFileName().toString();
        if (Files.isRegularFile(file)
            && name.endsWith(".ae")
            && !name.equals("site.ae")
            && !name.equals("settings.ae")) Files.delete(file);
      }
    }
    Files.createDirectories(site.resolve("data/kits"));
    Files.writeString(site.resolve("data/kits/posts.aekit"), KIT);
    Files.writeString(site.resolve(DESIGN.getFileName()), row(3));
    WorldServeFixture.convert(ae, site);
    world = WorldServeFixture.scope(ae, site).inspection();
    var model = DemoSite.openWorld(world);
    engine = model.lsp();
    var preferences = fixture.consentedPreferences(temporary.resolve("state"));
    preferences.setSiteTrust(model.root(), true);
    preferences.setEnginePath(ae);
    view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(model).changeTheme(t -> {}).preferences(preferences).build();
        });
    WorkspaceTestSupport.awaitLoaded(view);
    until(
        "start the engine",
        () ->
            engine.state() == LanguageServer.State.READY
                || engine.state() == LanguageServer.State.PAUSED);
    until("load the module", this::loaded);
  }

  /// The posts' own kit, so the site's block list only has to hold what the posts are made of.
  private static final String KIT =
      """
      kit posts {
        version = 1
        roles = {
          lamp_post = "minecraft:dark_oak_fence"
        }
        legend = {}
      }

      part bollard {
        cells = [
          { at = [0, 0, 0] role = lamp_post }
        ]
      }
      """;

  private static String row(int x) {
    return "fixtures posts {\n  path = [["
        + x
        + ", "
        + GROUND
        + ", "
        + ROW.getFirst()
        + "], ["
        + x
        + ", "
        + GROUND
        + ", "
        + ROW.getLast()
        + "]]\n  kit = \"kits/posts.aekit\"\n  part = bollard\n  every = 4\n}\n";
  }

  private void choose(String snapshot, String registry) throws Exception {
    engine
        .setContext(
            LanguageContext.Change.select(snapshot.substring(0, 12)),
            LanguageContext.Change.select(registry.substring(0, 12)))
        .get(60, TimeUnit.SECONDS);
    until(
        "check against the snapshot",
        () ->
            olderFixture()
                || engine.designCurrent()
                    && engine.checkedWithChosenInputs()
                    && engine
                        .chosenContext()
                        .map(chosen ->
                            chosen.snapshot().selector().startsWith(snapshot.substring(0, 12)))
                        .orElse(false));
    assumeTrue(
        !olderFixture(), "the Urban Infrastructure fixture was built before its fixtures kind");
  }

  private boolean olderFixture() {
    return engine.diagnostics().stream()
        .anyMatch(d -> d.code().equals("AE2002") && "fixtures".equals(d.namedPart()));
  }

  private void solveEverything() throws Exception {
    until("offer Solve all", () -> view.unavailableReason("solve.out-of-date") == null);
    edt(() -> {
      view.run("solve.out-of-date");
      return null;
    });
    reviewAndAccept();
    until("both current", () -> pending() == 0);
  }

  private void reviewAndAccept() throws Exception {
    until("show the command", () -> SolvePreviewSteps.showing(view).isPresent());
    SolvePreviewSteps.start(view);
    until("open the review", () -> view.unavailableReason("proposal.accept") == null);
    edt(() -> {
      view.run("proposal.accept");
      return null;
    });
    until(
        "accept the result",
        () ->
            (named(view, "solveAcceptanceComplete") != null || !view.proposals().isOpen())
                && view.unavailableReason("proposal.accept") != null
                && !view.editorPanel().isBusy());
  }

  private void selectPosts() throws Exception {
    until(
        "name the posts",
        () -> engine.elements().stream().anyMatch(e -> e.name().equals("bay.posts")));
    edt(() -> {
      view.editorPanel().open(DESIGN);
      view.reveal("bay.posts");
      return null;
    });
    until("read the posts", () -> !view.extensionHost().solveElementLoading());
  }

  private JButton solve() {
    return (JButton) named(view, "workspaceSolve");
  }

  private int pending() {
    return engine.pendingSolveCount().orElse(-1);
  }

  private List<String> errors() {
    return engine.diagnostics().stream()
        .filter(SolveStanding::designError)
        .map(LanguageServer.Diagnostic::code)
        .distinct()
        .toList();
  }

  private PlanEvents.Finished plan(String snapshot, String registry) throws IOException {
    var report =
        new PlanGeneration(world)
            .run(PlanGeneration.invocation(ae, site, snapshot, registry, "", world.format()));
    if (report.observation() instanceof CommandReport.Plan(var result)
        && result instanceof PlanEvents.Finished finished) return finished;
    return fail("No plan was made: " + report);
  }

  private static List<String> codes(PlanEvents.Finished plan) {
    return plan.findings().stream().map(finding -> finding.code()).distinct().toList();
  }

  /// The posts a plan writes, by position.
  private Map<Cell, Map<String, Object>> fences(PlanEvents.Finished plan) throws IOException {
    var found = new LinkedHashMap<Cell, Map<String, Object>>();
    try (var pages = Files.list(site.resolve(plan.path()).resolve("cells"))) {
      for (var page : pages.sorted().toList())
        for (var row : Json.array(Json.read(page))) {
          var cell = Json.object(row);
          var to = cell.get("to") == null ? null : Json.object(cell.get("to"));
          if (to == null || !FENCE.equals(to.get("block"))) continue;
          var at = Json.array(cell.get("at"));
          found.put(
              new Cell(number(at.get(0)), number(at.get(1)), number(at.get(2))),
              block(FENCE, Json.object(to.get("properties"))));
        }
    }
    return found;
  }

  private static int number(Object value) {
    return Math.toIntExact((Long) value);
  }

  private static Map<String, Object> block(String name, Map<String, Object> properties) {
    return sorted("block", name, "properties", new TreeMap<>(properties));
  }

  private static Map<String, Object> snowLayer() {
    return block("minecraft:snow", Map.of("layers", "1"));
  }

  /// A block list with what the posts and the snow need. Snow and nothing else here leans on the
  /// block under it.
  private String registry() throws Exception {
    var blocks = new TreeMap<String, Object>();
    blocks.put("minecraft:air", family(sorted(), sorted(), false));
    blocks.put("minecraft:dirt", family(sorted(), sorted(), true));
    blocks.put("minecraft:stone", family(sorted(), sorted(), true));
    var sides = new TreeMap<String, Object>();
    var closed = new TreeMap<String, Object>();
    for (var side : List.of("east", "north", "south", "waterlogged", "west")) {
      sides.put(side, List.of("true", "false"));
      closed.put(side, "false");
    }
    blocks.put(FENCE, family(closed, sides, false));
    var snow =
        family(
            sorted("layers", "1"),
            sorted("layers", List.of("1", "2", "3", "4", "5", "6", "7", "8")),
            false);
    Json.object(snow.get("traits"))
        .put("support", List.of(sorted("direction", "down", "when", sorted())));
    blocks.put("minecraft:snow", snow);
    return store(
        "registry",
        sorted("blocks", blocks, "game", "1.20.1", "mods", sorted("minecraft", "1.20.1")));
  }

  private static Map<String, Object> family(Object defaults, Object properties, boolean sturdy) {
    var traits = new TreeMap<String, Object>();
    traits.put("block_entity", false);
    if (sturdy)
      traits.put(
          "sturdy",
          List.of(
              sorted(
                  "faces",
                  List.of("down", "up", "north", "south", "west", "east"),
                  "when",
                  sorted())));
    return sorted(
        "mod",
        "minecraft",
        "states",
        sorted("default", defaults, "properties", properties),
        "traits",
        traits);
  }

  /// Flat ground, dirt at the top over stone, two chunks each way, with `standing` on it.
  private String snapshot(Map<Cell, Map<String, Object>> standing) throws Exception {
    var chunks = new ArrayList<>();
    for (int cz = 0; cz < 2; cz++)
      for (int cx = 0; cx < 2; cx++) chunks.add(chunk(cx, cz, standing));
    return store(
        "snapshots",
        sorted(
            "box",
            sorted("count_x", 2, "count_z", 2, "cx", 0, "cz", 0),
            "chunks",
            chunks,
            "dimension",
            "minecraft:overworld",
            "height",
            HEIGHT,
            "min_y",
            MIN_Y,
            "tick",
            800));
  }

  /// A chunk as a capture keeps it: its blocks in the order they first come, and their runs layer
  /// by layer from the lowest, each layer in z then x.
  private static Map<String, Object> chunk(
      int cx, int cz, Map<Cell, Map<String, Object>> standing) {
    var palette = new ArrayList<Map<String, Object>>();
    var runs = new ArrayList<Integer>();
    for (int y = MIN_Y; y < MIN_Y + HEIGHT; y++)
      for (int index = 0; index < 256; index++) {
        var at = new Cell(cx * 16 + index % 16, y, cz * 16 + index / 16);
        var block = standing.get(at);
        if (block == null)
          block =
              block(
                  y > GROUND ? "minecraft:air" : y == GROUND ? "minecraft:dirt" : "minecraft:stone",
                  Map.of());
        int entry = palette.indexOf(block);
        if (entry < 0) {
          entry = palette.size();
          palette.add(block);
        }
        if (!runs.isEmpty() && runs.get(runs.size() - 2) == entry)
          runs.set(runs.size() - 1, runs.getLast() + 1);
        else runs.addAll(List.of(entry, 1));
      }
    return sorted("chunk", List.of(cx, cz), "palette", palette, "runs", runs, "status", "ok");
  }

  /// A map in the key order of a canonical capture, from keys and values in turn.
  private static Map<String, Object> sorted(Object... pairs) {
    var map = new TreeMap<String, Object>();
    for (int i = 0; i < pairs.length; i += 2) map.put((String) pairs[i], pairs[i + 1]);
    return map;
  }

  /// Saves a capture under the digest of its bytes, which names it.
  private String store(String kind, Map<String, Object> value)
      throws IOException, NoSuchAlgorithmException {
    var bytes = Json.encode(value).getBytes(StandardCharsets.UTF_8);
    var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    var directory = Files.createDirectories(site.resolve(".ae-world").resolve(kind));
    Files.write(directory.resolve(digest + ".json"), bytes);
    return digest;
  }

  private void until(String what, Callable<Boolean> condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
    while (!edt(condition)) {
      if (System.nanoTime() > deadline)
        fail(
            "Timed out waiting to "
                + what
                + ". Pending "
                + pending()
                + ", status "
                + edt(() -> view.statusBar().message())
                + ", findings "
                + engine.diagnostics());
      Thread.sleep(50);
    }
  }
}
