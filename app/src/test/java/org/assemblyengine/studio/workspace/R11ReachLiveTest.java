package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.event.FocusEvent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/// What Earthworks says about a pad's level and about a re-solve follows the ground and the cells,
/// not a partial survey or two counts. The real workspace against the real engine and the
/// Earthworks fixture, whose saved ground records the whole of each area it solved.
class R11ReachLiveTest {
  private static final Dimension WINDOW = new Dimension(1440, 900);
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final String SOLVE = "extension.earthworks.action.solve";
  private static final Jobs.Subject PAD_TWO_LEVEL =
      new Jobs.Subject("grade", "pads", OptionalInt.of(1), Optional.of("level"));

  /// Area 2 and Pad 2 as the round ten journey drew them: a two by two area, every column of it on
  /// its edge, with the pad along one side at the ground's own height.
  private static final UnaryOperator<String> SECOND_AREA_AND_PAD =
      text ->
          text.replace(
                  "} }\n  ]\n  pads",
                  "} },\n    { box = { min = [11, -64, 11] max = [12, -52, 12] } }\n  ]\n  pads")
              .replace(
                  "level = -60 }\n  ]",
                  "level = -60 },\n"
                      + "    { box = { min = [11, -64, 11] max = [11, -56, 12] } level = -61 }\n"
                      + "  ]");

  /// Pad 2 runs from a column Pad 1 fixes at Y -60 to Area 1's edge, held at the ground's Y -61.
  private static final UnaryOperator<String> PAD_HELD_AT_TWO_HEIGHTS =
      text ->
          text.replace(
              "level = -60 }\n  ]",
              "level = -60 },\n"
                  + "    { box = { min = [7, -64, 7] max = [10, -56, 7] } level = -60 }\n"
                  + "  ]");

  /// Pad 1 one column east: the same number of filled cells, three of them in other columns.
  private static final UnaryOperator<String> PAD_ONE_MOVED_EAST =
      text ->
          text.replace(
              "min = [6, -64, 6] max = [7, -56, 7]", "min = [7, -64, 6] max = [8, -56, 7]");

  @TempDir Path temporary;

  /// Keyboard focus with no window: it tells the workspace who owns the focus, as a window would.
  private static final class Focus extends DefaultKeyboardFocusManager {
    private Component owner;

    @Override
    public Component getFocusOwner() {
      return owner;
    }

    @Override
    public Component getPermanentFocusOwner() {
      return owner;
    }

    void grant(Component next) {
      var old = owner;
      owner = next;
      if (old != null)
        for (var listener : old.getFocusListeners())
          listener.focusLost(new FocusEvent(old, FocusEvent.FOCUS_LOST, false, next));
      for (var listener : next.getFocusListeners())
        listener.focusGained(new FocusEvent(next, FocusEvent.FOCUS_GAINED, false, old));
    }
  }

  private record Live(
      Path site,
      WorkspaceView view,
      LanguageServerSession engine,
      Focus window,
      Path ae,
      String snapshot,
      String registry) {
    void close() throws Exception {
      try {
        SwingUtilities.invokeAndWait(view::dispose);
      } finally {
        KeyboardFocusManager.setCurrentKeyboardFocusManager(null);
      }
    }

    JTextComponent source() throws Exception {
      return edt(() -> ExtensionUiFixture.currentEditor(view.editorPanel()));
    }

    JButton solve() throws Exception {
      return (JButton) edt(() -> named(view, "workspaceSolve"));
    }
  }

  private Live open(Theme theme, UnaryOperator<String> fixtureEdit) throws Exception {
    return open(theme, fixtureEdit, GroundFixture.PLAIN);
  }

  private enum GroundFixture {
    PLAIN,
    SHORE,
    SHALLOW_SOIL
  }

  private Live open(Theme theme, UnaryOperator<String> fixtureEdit, GroundFixture ground)
      throws Exception {
    var runtime = TestEngine.earthworksRuntime();
    var fixture =
        Path.of(
            System.getenv()
                .getOrDefault(
                    "AE_EARTHWORKS_FIXTURE",
                    ROOT.resolve("../assembly-earthworks/build/fixture").toString()));
    var ae = runtime.resolve("ae").toAbsolutePath().normalize();
    assumeTrue(
        Files.isExecutable(ae) && Files.isRegularFile(fixture.resolve("ae.lock")),
        "Build the Earthworks fixture using its pinned engine to drive the full workspace");
    var copy = temporary.resolve("site");
    try (var files = Files.walk(fixture)) {
      for (var file : files.toList()) {
        var relative = fixture.relativize(file);
        if (relative.startsWith(".ae/jobs") || relative.startsWith(".ae/plans")) continue;
        var target = copy.resolve(relative);
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
    var site = copy.toRealPath();
    var design = site.resolve("grade.ae");
    Files.writeString(design, fixtureEdit.apply(Files.readString(design)));
    String snapshot;
    try (var snapshots = Files.list(site.resolve(".ae/snapshots"))) {
      var inputs = snapshots.toList();
      var snapshotFile =
          inputs.stream()
              .filter(path -> path.toString().endsWith(".json"))
              .findFirst()
              .orElseThrow();
      snapshot =
          switch (ground) {
            case PLAIN -> selector(inputs);
            case SHORE -> surveyShore(snapshotFile);
            case SHALLOW_SOIL -> shallowerSoil(snapshotFile);
          };
    }
    String registry;
    try (var registries = Files.list(site.resolve(".ae/registry"))) {
      var inputs = registries.toList();
      registry =
          ground == GroundFixture.SHORE ? registerWater(inputs.getFirst()) : selector(inputs);
    }
    if (ground != GroundFixture.PLAIN) {
      Files.delete(site.resolve("data/stores/earthworks/grade/ground.aeground"));
      Files.delete(site.resolve("data/solved/grade.solved"));
    }
    var pins = Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
    var model = DemoSite.openLocal(site);
    var state = Files.createDirectories(temporary.resolve("state"));
    var consent = Files.createDirectories(state.resolve("extension-consent"));
    Files.writeString(
        consent.resolve(((String) pins.get("earthworks")).substring(7) + ".decision"), "allowed\n");
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(model.root(), true);
    preferences.setEnginePath(ae);
    var window = new Focus();
    var view =
        edt(() -> {
          StudioTheme.install(theme);
          KeyboardFocusManager.setCurrentKeyboardFocusManager(window);
          var workspace = new WorkspaceView(model, path -> {}, t -> {}, null, preferences);
          workspace.elementInspector().focusRequest(window::grant);
          workspace.toolsForTest().focusRequest(window::grant);
          return workspace;
        });
    var engine = (LanguageServerSession) model.lsp();
    edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    WorkspaceTestSupport.awaitLoaded(view);
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("grade.ae"), 1, 1));
    await(
        () ->
            engine.state() == LanguageServer.State.READY
                || engine.state() == LanguageServer.State.PAUSED,
        () -> "The engine did not start: " + engine.state());
    try {
      engine
          .setContext(
              LanguageContext.Change.select(snapshot), LanguageContext.Change.select(registry))
          .get(60, TimeUnit.SECONDS);
    } catch (java.util.concurrent.ExecutionException rejected) {
      if (rejected.getCause() instanceof org.assemblyengine.studio.lsp.ServeRefusal reason)
        throw new AssertionError(reason.details(), rejected);
      throw rejected;
    }
    await(
        () -> engine.elements().stream().anyMatch(e -> e.name().equals("grade")),
        () -> "The engine did not publish grade: " + engine.diagnostics());
    SwingUtilities.invokeAndWait(() -> {
      view.reveal("grade");
      view.view3dPane().setMode(ViewMode.PLAN);
    });
    await(
        () -> edt(() -> view.elementInspector().currentAddress() != null),
        () -> "grade did not become current");
    SwingUtilities.invokeAndWait(() -> {
      view.setSize(WINDOW);
      for (int pass = 0; pass < 6; pass++) layout(view);
    });
    return new Live(site, view, engine, window, ae, snapshot, registry);
  }

  /// R9-7 and R10-3: before a solve includes Area 2, Pad 2's level is not checked and says so; once
  /// a solve that surveyed it is accepted, the only level its edge allows is the ground's, and the
  /// note goes.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void acceptingASolveChecksAPadOnTheEdgeOfASmallArea(Theme theme) throws Exception {
    var live = open(theme, SECOND_AREA_AND_PAD);
    var view = live.view();
    try {
      awaitUnchecked(
          live, PAD_TWO_LEVEL, "Pad 2 needs a ground survey in Area 2. Solve to check its level.");
      solveAndAccept(view);
      await(
          () ->
              edt(() ->
                  earthworks(view)
                      .levelRange(PAD_TWO_LEVEL, Optional.empty())
                      .equals(Optional.of(new Contributions.LevelRange(-61, -61)))),
          () ->
              "Pad 2 was not checked against the accepted survey: "
                  + edt(() -> earthworks(view).levelRange(PAD_TWO_LEVEL, Optional.empty())));
      await(
          () ->
              edt(() ->
                  !levelNote(view, "unchecked-pads-1-level")
                      && !levelNote(view, "no-level-pads-1-level")),
          () ->
              "A note stayed after the accepted solve checked the level: "
                  + edt(() -> text(view.elementInspector())));
      assertEquals(
          "Level -60 can't be reached. Reachable levels: -61 only.", typeRefusedLevel(live, "-60"));
      ReviewScreenshotTest.shoot("r11-edge-pad-checked-after-accept", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void acceptingASolveShowsTheOverlappingPadsReach(Theme theme) throws Exception {
    var live =
        open(
            theme,
            text ->
                text.replace(
                        "} }\n  ]\n  pads",
                        "} },\n"
                            + "    { box = { min = [0, -32, 1] max = [3, -20, 5] } },\n"
                            + "    { box = { min = [5, -32, 5] max = [8, -20, 9] } }\n"
                            + "  ]\n  pads")
                    .replace(
                        "level = -60 }\n  ]",
                        "level = -60 },\n"
                            + "    { box = { min = [1, -32, 2] max = [2, -20, 3] } level = -61 }\n"
                            + "  ]"));
    var level = new Jobs.Subject("grade", "pads", OptionalInt.of(0), Optional.of("level"));
    var view = live.view();
    try {
      awaitUnchecked(
          live,
          level,
          "Checking Pad 1's level across Area 1 and Area 3 needs a survey in Area 2. Solve to check it.");
      solveAndAccept(view);
      await(
          () ->
              edt(() -> {
                var reach = earthworks(view).levelRange(level, Optional.empty()).orElse(null);
                if (reach instanceof Contributions.LevelRange range) {
                  var field = numberField(named(view.elementInspector(), "field-pads-0-level"));
                  return field != null
                      && field.rangeText().equals(range.lowest() + " to " + range.highest())
                      && named(view.elementInspector(), "reachable-pads-0-level") == null
                      && range.lowest() <= -60
                      && range.highest() >= -60;
                }
                return false;
              }),
          () ->
              "The accepted pad reach was not shown: " + edt(() -> text(view.elementInspector())));
      ReviewScreenshotTest.shoot("r12-overlapping-pad-reach", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }

  /// Round 11's screenshot has a terrace over Pad 2, not two intersecting work areas.
  private static String journeyTerrace(String text) {
    return addAreaAndPad(text, "[4,-64,1]", "[5,-52,2]", "[4,-64,1]", "[5,-56,2]")
        .replace(
            "  fits = [berm]",
            "  fits = [berm]\n  terraces = [{ box = { min = [4,-64,1] max = [5,-52,2] } step = 4 min_width = 16 }]");
  }

  private static String twoOverlappingAreas(String text) {
    return addAreaAndPad(
        withoutBerm(text).replace("max = [10, -56, 10]", "max = [9, -56, 10]"),
        "[8,-64,4]",
        "[12,-56,10]",
        "[8,-64,7]",
        "[10,-56,7]");
  }

  private static String addAreaAndPad(
      String text, String areaMin, String areaMax, String padMin, String padMax) {
    return text.replace(
            "-56, 10] } }\n  ]\n",
            "-56, 10] } },\n    { box = { min = %s max = %s } }\n  ]\n".formatted(areaMin, areaMax))
        .replace(
            "level = -60 }\n  ]",
            "level = -60 },\n    { box = { min = %s max = %s } level = -61 }\n  ]"
                .formatted(padMin, padMax));
  }

  private static String activeTerrace(String text, int endX) {
    return flatPad(text)
        .replace(
            "  replant",
            "  terraces = [{ box = { min = [5,-64,5] max = [%d,-56,9] } step = 1 min_width = 1 edge_slope = 1/4 }]\n  replant"
                .formatted(endX));
  }

  private static String withoutBerm(String text) {
    return text.substring(0, text.indexOf("\nlandform")).replace("  fits = [berm]\n", "");
  }

  private static String flatPad(String text) {
    return withoutBerm(text).replace("level = -60", "level = -61");
  }

  private record ReachCase(
      String name,
      UnaryOperator<String> design,
      int row,
      int low,
      int high,
      int refused,
      String stop) {
    @Override
    public String toString() {
      return name;
    }
  }

  static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> surveyedRanges() {
    return List.of(
            new ReachCase(
                "terrace-on-held-edge",
                R11ReachLiveTest::journeyTerrace,
                1,
                -61,
                -61,
                -60,
                "Pad 2's level -60 would move ground at the edge of Area 2"),
            new ReachCase(
                "pad-spanning-two-areas",
                R11ReachLiveTest::twoOverlappingAreas,
                1,
                -61,
                -60,
                -59,
                "above what Area 1's slopes can reach"),
            new ReachCase(
                "pad-fixed-by-terrace-flat",
                text -> activeTerrace(text, 9),
                0,
                -61,
                -61,
                -60,
                "The affected ground is in Terrace 1"),
            new ReachCase(
                "pad-with-landform",
                text -> text.replace("level = -60", "level = -61"),
                0,
                -62,
                -60,
                -59,
                "above what Area 1's slopes can reach"),
            new ReachCase(
                "pad-held-by-shore",
                text ->
                    flatPad(text) + "\nsettings earthworks { shore_hold = 0 shore_blend = 0 }\n",
                0,
                -61,
                -61,
                -60,
                "would move ground near the shoreline"),
            new ReachCase(
                "pad-height-change-limit",
                text -> flatPad(text).replace("  replant", "  max_change = 0\n  replant"),
                0,
                -61,
                -61,
                -60,
                "exceeding the Height change limit of 0 blocks"))
        .stream()
        .flatMap(test ->
            java.util.Arrays.stream(Theme.values())
                .map(theme -> org.junit.jupiter.params.provider.Arguments.of(theme, test)));
  }

  @ParameterizedTest
  @MethodSource("surveyedRanges")
  void anAcceptedSurveyRefusesTheSameOutOfRangeLevelAsTheRealSolver(Theme theme, ReachCase test)
      throws Exception {
    var ground =
        switch (test.name()) {
          case "pad-held-by-shore" -> GroundFixture.SHORE;
          case "pad-with-landform" -> GroundFixture.SHALLOW_SOIL;
          default -> GroundFixture.PLAIN;
        };
    var live = open(theme, test.design(), ground);
    try {
      var level =
          new Jobs.Subject("grade", "pads", OptionalInt.of(test.row()), Optional.of("level"));
      if (test.name().equals("pad-spanning-two-areas"))
        awaitUnchecked(
            live,
            level,
            "Checking Pad 2's level across Area 1 and Area 2 needs a survey in Area 2. Solve to check it.");
      if (test.name().equals("pad-with-landform"))
        awaitUnchecked(live, level, "Pad 1 needs a ground survey. Solve grade to check its level.");
      solveAndAccept(live.view());
      var range = new Contributions.LevelRange(test.low(), test.high());
      await(
          () ->
              edt(() ->
                  earthworks(live.view())
                      .levelRange(level, Optional.empty())
                      .equals(Optional.of(range))),
          () ->
              "Expected "
                  + range
                  + "; got "
                  + edt(() -> earthworks(live.view()).levelRange(level, Optional.empty())));
      assertEquals(
          "Level "
              + test.refused()
              + " can't be reached. "
              + org.assemblyengine.studio.shapes.LevelValidation.text(range)
              + ".",
          typeRefusedLevel(live, test.row(), Integer.toString(test.refused())));
      ReviewScreenshotTest.shoot("r12-" + test.name(), theme, live.view(), WINDOW);
    } finally {
      live.close();
    }
    assertSolverStops(live, test.refused(), test.stop());
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void anActiveTerraceBesideThePadNamesWhyTheCheckNeedsSolve(Theme theme) throws Exception {
    var live = open(theme, text -> activeTerrace(text, 5));
    try {
      solveAndAccept(live.view());
      awaitUnchecked(
          live,
          new Jobs.Subject("grade", "pads", OptionalInt.of(0), Optional.of("level")),
          "Terrace 1 can change the slopes around Pad 1. Solve to check its level.");
      ReviewScreenshotTest.shoot("r12-pad-near-terrace-slope", theme, live.view(), WINDOW);
    } finally {
      live.close();
    }
  }

  @Test
  void stoppedSolveAndAddedAreaReplaceEarlierAcceptance() throws Exception {
    var live =
        open(
            Theme.DARK,
            text ->
                text.replace("min = [6, -64, 6]", "min = [4, -64, 6]")
                    .replace("level = -60", "level = -61"));
    var view = live.view();
    try {
      solveAndAccept(view);
      var source = live.source();
      SwingUtilities.invokeAndWait(() -> {
        String before = source.getText();
        String after = before.replace("min = [4, -64, 4]", "min = [4, -61, 4]");
        assertNotEquals(before, after);
        source.setText(after);
      });
      await(
          () -> edt(() -> !statusText(view).contains("Solve accepted.")),
          () -> "The earlier acceptance survived the edit: " + state(view));
      runWhenAvailable(view, SOLVE);
      await(
          () ->
              edt(() ->
                  "Solve stopped"
                      .equals(text(named(view.elementInspector(), "earthworks-solve-state")))),
          () -> "The floor solve did not stop: " + state(view));
      SwingUtilities.invokeAndWait(() -> {
        String before = source.getText();
        String after =
            before.replace(
                "} }\n  ]\n  pads",
                "} },\n    { box = { min = [11, -64, 11] max = [12, -56, 12] } }\n  ]\n  pads");
        assertNotEquals(before, after);
        source.setText(after);
        assertFalse(statusText(view).contains("Solve accepted."));
        assertFalse(view.statusBar().hasAction(ProposalController.UNDO_ACCEPT));
      });
    } finally {
      live.close();
    }
  }

  private static void solveAndAccept(WorkspaceView view) throws Exception {
    runWhenAvailable(view, SOLVE);
    await(
        () -> edt(() -> view.proposals().isOpen() && !view.proposals().busy()),
        () -> "The solve did not open Review: " + state(view));
    runWhenAvailable(view, ProposalController.ACCEPT);
    await(
        () -> edt(() -> !view.proposals().isOpen() && statusText(view).contains("Solve accepted.")),
        () -> "The solve was not accepted: " + state(view));
    await(
        () ->
            edt(() ->
                "Solved".equals(text(named(view.elementInspector(), "earthworks-solve-state")))),
        () ->
            "The Inspector did not settle on Solved: " + edt(() -> text(view.elementInspector())));
    SwingUtilities.invokeAndWait(() -> view.view3dPane().sliceView().setLayerY(-60));
  }

  private static void awaitUnchecked(Live live, Jobs.Subject address, String reason)
      throws Exception {
    var view = live.view();
    int row = address.row().orElseThrow();
    String name = "unchecked-pads-" + row + "-level";
    await(
        () ->
            edt(() ->
                levelNote(view, name, row)
                    && earthworks(view)
                        .levelRange(address, Optional.empty())
                        .equals(Optional.of(new Contributions.UncheckedLevel(reason)))
                    && ((JTextComponent) named(view.elementInspector(), name))
                        .getText()
                        .equals(reason)),
        () -> edt(() -> text(view.elementInspector())));
  }

  /// After closing Studio, bypass its field on the disposable site and ask the real solver.
  private static void assertSolverStops(Live live, int level, String stop) throws Exception {
    var design = live.site().resolve("grade.ae");
    var source = Files.readString(design);
    var invalid = source.replace("level = -61", "level = " + level);
    assertNotEquals(source, invalid);
    Files.writeString(design, invalid);
    var output = live.site().resolve("check-level.jsonl");
    var process =
        new ProcessBuilder(
                live.ae().toString(),
                "--json",
                "solve",
                "grade",
                "--component",
                "earthworks",
                "--solver",
                "earthwork",
                "--snapshot",
                live.snapshot(),
                "--registry",
                live.registry())
            .directory(live.site().toFile())
            .redirectOutput(output.toFile())
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start();
    try {
      assertTrue(process.waitFor(60, TimeUnit.SECONDS), "The solver did not finish");
      var result =
          Json.object(Json.object(Json.parse(Files.readAllLines(output).getLast())).get("result"));
      assertEquals(1, process.exitValue(), result::toString);
      assertEquals("stopped", result.get("outcome"), result::toString);
      var stops = Json.array(Json.object(result.get("report")).get("stops"));
      assertTrue(
          stops.stream()
              .anyMatch(value -> ((String) Json.object(value).get("reason")).contains(stop)),
          stops::toString);
    } finally {
      if (process.isAlive()) process.destroyForcibly();
    }
  }

  /// The fixture is a flat chunk. Put one water block immediately above the pad at (6,-60,6).
  private static String surveyShore(Path dry) throws Exception {
    var snapshot = Json.object(Json.read(dry));
    var chunk = Json.object(Json.array(snapshot.get("chunks")).getFirst());
    var palette = Json.array(chunk.get("palette"));
    var water = new java.util.LinkedHashMap<String, Object>();
    water.put("block", "minecraft:water");
    water.put("properties", Map.of());
    palette.add(water);
    int ground = 1024;
    int waterColumn = 6 * 16 + 6;
    chunk.put(
        "runs",
        List.of(0, 256, 1, 768, 2, waterColumn, 3, 1, 2, 16 * 16 * 384 - ground - waterColumn - 1));
    return storeInput(dry, snapshot);
  }

  /// A one-block soil cover still has backing within the capture after a one-block cut.
  private static String shallowerSoil(Path dry) throws Exception {
    var snapshot = Json.object(Json.read(dry));
    var chunk = Json.object(Json.array(snapshot.get("chunks")).getFirst());
    chunk.put("runs", List.of(0, 768, 1, 256, 2, 97280));
    return storeInput(dry, snapshot);
  }

  private static String registerWater(Path dry) throws Exception {
    var registry = Json.object(Json.read(dry));
    var blocks = Json.object(registry.get("blocks"));
    blocks.put("minecraft:water", blocks.get("minecraft:air"));
    return storeInput(dry, registry);
  }

  private static String storeInput(Path dry, Map<String, Object> input) throws Exception {
    var bytes = Json.encode(input).getBytes(StandardCharsets.UTF_8);
    var hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    Files.write(dry.resolveSibling(hash + ".json"), bytes);
    return hash.substring(0, 12);
  }

  /// A pad that cannot be at both heights its columns are held at says so at its level, naming the
  /// pad and what holds it, instead of saying it was not checked.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void aPadHeldAtTwoHeightsSaysNoLevelIsReachable(Theme theme) throws Exception {
    var live = open(theme, PAD_HELD_AT_TWO_HEIGHTS);
    var view = live.view();
    String reason = "Pad 2 can't meet both Pad 1 and Area 1's edge.";
    try {
      await(
          () -> edt(() -> levelNote(view, "no-level-pads-1-level")),
          () ->
              "Pad 2's level did not say no level is reachable: "
                  + edt(() -> text(view.elementInspector())));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(
            Optional.of(new Contributions.NoLevel(reason)),
            earthworks(view).levelRange(PAD_TWO_LEVEL, Optional.empty()));
        var note = (JTextComponent) named(view.elementInspector(), "no-level-pads-1-level");
        assertEquals("No level is reachable here: " + reason, note.getText());
        assertFalse(levelNote(view, "unchecked-pads-1-level"));
      });
      assertEquals(
          "Level -61 can't be reached. No level is reachable here: " + reason,
          typeRefusedLevel(live, "-61"));
      ReviewScreenshotTest.shoot("r11-pad-no-level-reachable", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }

  private static String typeRefusedLevel(Live live, String level) throws Exception {
    return typeRefusedLevel(live, 1, level);
  }

  private static String typeRefusedLevel(Live live, int row, String level) throws Exception {
    String suffix = "pads-" + row + "-level";
    edt(() -> levelNote(live.view(), "unchecked-" + suffix, row));
    var source = live.source();
    var inspector = live.view().elementInspector();
    return edt(() -> {
      var design = source.getText();
      var field = (javax.swing.JTextField) named(inspector, "field-" + suffix);
      live.window().grant(field);
      field.setText(level);
      field.postActionEvent();
      var refusal = (JTextComponent) named(inspector, "refusal-" + suffix);
      assertTrue(refusal.getParent().isVisible(), "The refusal is shown beside the pad level");
      assertEquals(design, source.getText(), "A refused level leaves the design unchanged");
      return refusal.getText();
    });
  }

  /// Review's lead compares the cells, not only the counts: a re-solve that fills as many cells
  /// elsewhere says how many moved instead of "Same result as before".
  @ParameterizedTest
  @EnumSource(Theme.class)
  void reviewSaysHowManyCellsMovedWhenTheCountsMatch(Theme theme) throws Exception {
    var live = open(theme, PAD_ONE_MOVED_EAST);
    var view = live.view();
    try {
      runWhenAvailable(view, SOLVE);
      await(
          () -> edt(() -> view.proposals().isOpen() && !view.proposals().busy()),
          () -> "The solve did not open Review: " + state(view));
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 4; pass++) layout(view);
      });
      var shown = edt(() -> String.join(" | ", texts(view.proposals().pane())));
      assertTrue(shown.contains("Same counts, different cells: 3 cells moved"), shown);
      assertFalse(shown.contains("Same result as before"), shown);
      ReviewScreenshotTest.shoot("r11-review-cells-moved", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }

  private static org.assemblyengine.studio.extensions.ModuleContext earthworks(WorkspaceView view) {
    return view.extensionSession().loadedModules().stream()
        .filter(module -> module.name().equals("earthworks"))
        .findFirst()
        .orElseThrow()
        .context();
  }

  /// Whether a level note named `name` shows in its inline row.
  private static boolean levelNote(WorkspaceView view, String name) {
    return levelNote(view, name, 1);
  }

  private static boolean levelNote(WorkspaceView view, String name, int row) {
    var note = named(view.elementInspector(), name);
    return note != null && note.isVisible() && note.getParent().isVisible();
  }

  private static NumberField numberField(Component component) {
    for (var current = component; current != null; current = current.getParent())
      if (current instanceof NumberField field) return field;
    return null;
  }

  private static void runWhenAvailable(WorkspaceView view, String id) throws Exception {
    await(
        () ->
            edt(() -> {
              if (view.unavailableReason(id) != null) return false;
              view.run(id);
              return true;
            }),
        () -> id + " stayed unavailable: " + state(view));
  }

  private static String state(WorkspaceView view) throws Exception {
    return edt(() ->
        "review open="
            + view.proposals().isOpen()
            + ", busy="
            + view.proposals().busy()
            + ", Solve: "
            + view.unavailableReason(SOLVE)
            + ", Accept: "
            + view.unavailableReason(ProposalController.ACCEPT)
            + ", status: "
            + statusText(view));
  }

  private static String statusText(WorkspaceView view) {
    var text = new StringBuilder();
    collectLabels(view.statusBar(), text);
    return text.toString();
  }

  private static void collectLabels(Component root, StringBuilder text) {
    if (root instanceof JLabel label && label.getText() != null && !label.getText().isEmpty())
      text.append(label.getText()).append(" | ");
    if (root instanceof Container container)
      for (var child : container.getComponents()) collectLabels(child, text);
  }

  private static String selector(List<Path> entries) {
    return entries.stream()
        .map(path -> path.getFileName().toString())
        .filter(name -> name.endsWith(".json"))
        .findFirst()
        .orElseThrow()
        .substring(0, 12);
  }

  /// The visible texts under `root`, one per component.
  private static List<String> texts(Component root) {
    var found = new java.util.ArrayList<String>();
    collectTexts(root, found);
    return found;
  }

  private static void collectTexts(Component root, List<String> into) {
    if (!root.isVisible()) return;
    if (root instanceof JTextComponent text) into.add(text.getText());
    else if (root instanceof JLabel label && label.getText() != null) into.add(label.getText());
    else if (root instanceof JButton button) into.add(button.getText());
    if (root instanceof Container container)
      for (var child : container.getComponents()) collectTexts(child, into);
  }

  private static String text(Component component) {
    if (component == null) return "<missing>";
    return String.join(" | ", texts(component));
  }

  private static void layout(Container root) {
    root.invalidate();
    root.doLayout();
    for (var child : root.getComponents()) if (child instanceof Container nested) layout(nested);
  }

  private interface Condition {
    boolean ready() throws Exception;
  }

  private interface Message {
    String text() throws Exception;
  }

  private static void await(Condition condition, Message message) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
    while (!condition.ready()) {
      if (System.nanoTime() >= deadline) fail(message.text());
      Thread.sleep(20);
    }
  }
}
