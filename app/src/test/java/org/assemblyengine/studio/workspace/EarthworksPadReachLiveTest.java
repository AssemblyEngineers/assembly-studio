package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.FocusEvent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.shapes.LevelValidation;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.drawing.DrawingTestHooks;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/// Exercises pad level checks and solve review against Engine and Earthworks. Level checks require
/// a survey that covers the pad, and Review compares cell locations even when counts match.
class EarthworksPadReachLiveTest {
  private static final Dimension WINDOW = new Dimension(1440, 900);
  private static final String SOLVE = "extension.earthworks.action.solve";
  private static final Jobs.Subject PAD_TWO_LEVEL =
      new Jobs.Subject("grade", "pads", OptionalInt.of(1), Optional.of("level"));

  /// Every column of the two-by-two Area 2 lies on its edge. Pad 2 follows one side at the ground's
  /// height.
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
      EarthworksWorkspaceFixture.Inputs inputs) {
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
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    fixture.editDesign(fixtureEdit);
    var inputs = surveyInputs(fixture, ground);
    var model = DemoSite.openLocal(fixture.site());
    var window = new Focus();
    var view =
        edt(() -> {
          StudioTheme.install(theme);
          KeyboardFocusManager.setCurrentKeyboardFocusManager(window);
          var workspace =
              WorkspaceView.of(model)
                  .changeTheme(t -> {})
                  .preferences(fixture.preferences())
                  .build();
          InspectorTestHooks.focusRequest(workspace.elementInspector(), window::grant);
          DrawingTestHooks.focusRequest(workspace.toolsForTest(), window::grant);
          return workspace;
        });
    var live =
        new Live(
            fixture.site(),
            view,
            (LanguageServerSession) model.lsp(),
            window,
            fixture.executable(),
            inputs);
    try {
      loadSurveyWorkspace(live);
      return live;
    } catch (Exception | Error failure) {
      try {
        live.close();
      } catch (Exception | Error cleanup) {
        failure.addSuppressed(cleanup);
      }
      throw failure;
    }
  }

  private static EarthworksWorkspaceFixture.Inputs surveyInputs(
      EarthworksWorkspaceFixture fixture, GroundFixture ground) throws Exception {
    if (ground == GroundFixture.PLAIN) return fixture.savedInputs();

    var site = fixture.site();
    var snapshotFile = EarthworksSite.inputFile(site.resolve(".ae/snapshots"));
    var registryFile = EarthworksSite.inputFile(site.resolve(".ae/registry"));
    String snapshot =
        ground == GroundFixture.SHORE ? surveyShore(snapshotFile) : shallowerSoil(snapshotFile);
    String registry =
        ground == GroundFixture.SHORE
            ? registerWater(registryFile)
            : EarthworksWorkspaceFixture.selector(registryFile);
    // A survey for a different snapshot cannot validate a pad in the new ground.
    Files.delete(site.resolve("data/stores/earthworks/grade/ground.aeground"));
    Files.delete(site.resolve("data/solved/grade.solved"));
    return new EarthworksWorkspaceFixture.Inputs(snapshot, registry);
  }

  private static void loadSurveyWorkspace(Live live) throws Exception {
    var view = live.view();
    edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    WorkspaceTestSupport.awaitLoaded(view);
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().open(EarthworksWorkspaceFixture.DESIGN, 1, 1));
    EngineWaits.awaitResponsive(live.engine(), 90);
    live.inputs().select(live.engine());
    EarthworksWorkspaceFixture.awaitGrade(live.engine(), 90);
    SwingUtilities.invokeAndWait(() -> {
      view.reveal("grade");
      view.view3dPane().setMode(ViewMode.PLAN);
    });
    SwingTestSignals.awaitState(
        () -> view.elementInspector().currentAddress() != null, "grade to become current", 90);
    SwingUtilities.invokeAndWait(() -> {
      view.setSize(WINDOW);
      for (int pass = 0; pass < 6; pass++) layout(view);
    });
  }

  /// Pad 2 reports that its level is unchecked until an accepted solve surveys Area 2. After
  /// acceptance the edge permits only the ground's level, and the unchecked note clears.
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
          "Level -60 can’t be reached. Reachable levels: -61 only.",
          typeRefusedLevel(live, PAD_TWO_LEVEL, new Contributions.LevelRange(-61, -61), "-60"));
      ReviewScreenshotTest.shoot("edge-pad-checked-after-accept", theme, view, WINDOW);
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
      ReviewScreenshotTest.shoot("overlapping-pad-reach", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }

  /// The terrace must fit its minimum flat width inside the two-by-two footprint before the solver
  /// can check Pad 2 against Area 2's held edge.
  private static String terraceOverPad(String text) {
    return addAreaAndPad(text, "[4,-64,1]", "[5,-52,2]", "[4,-64,1]", "[5,-56,2]")
        .replace(
            "  fits = [berm]",
            "  fits = [berm]\n  terraces = [{ box = { min = [4,-64,1] max = [5,-52,2] } step = 4 min_width = 2 }]");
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

  static Stream<Arguments> surveyedRanges() {
    return List.of(
            new ReachCase(
                "terrace-on-held-edge",
                EarthworksPadReachLiveTest::terraceOverPad,
                1,
                -61,
                -61,
                -60,
                "Pad 2's level -60 would move ground at the edge of Area 2"),
            new ReachCase(
                "pad-spanning-two-areas",
                EarthworksPadReachLiveTest::twoOverlappingAreas,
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
        .flatMap(test -> Arrays.stream(Theme.values()).map(theme -> Arguments.of(theme, test)));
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
      assertEquals(
          "Level " + test.refused() + " can’t be reached. " + LevelValidation.text(range) + ".",
          typeRefusedLevel(live, level, range, Integer.toString(test.refused())));
      ReviewScreenshotTest.shoot(
          "level-refusal-" + test.name(),
          theme,
          live.view(),
          WINDOW,
          () -> {
            var inspector = live.view().elementInspector();
            var refusal =
                (JTextComponent) named(inspector, "refusal-pads-" + test.row() + "-level");
            assertEquals("inspector", live.view().dockHost().selectedTaskPane());
            var bounds = new Rectangle(refusal.getSize());
            refusal.scrollRectToVisible(bounds);
            assertTrue(
                !bounds.isEmpty() && refusal.getVisibleRect().contains(bounds),
                () ->
                    "The visible Inspector must include the complete reason: size "
                        + bounds
                        + ", visible "
                        + refusal.getVisibleRect()
                        + ", laid out "
                        + inspector.isValid()
                        + ", showing "
                        + refusal.isShowing()
                        + ", refusal \""
                        + refusal.getText()
                        + "\", field "
                        + (named(inspector, "field-pads-" + test.row() + "-level")
                                instanceof JTextField field
                            ? field.getText()
                                + " enabled "
                                + field.isEnabled()
                                + " focused "
                                + (live.window().getFocusOwner() == field)
                                + " range "
                                + numberField(field).rangeText()
                            : "none")
                        + ", reach "
                        + earthworks(live.view()).levelRange(level, Optional.empty())
                        + ", inspector "
                        + text(inspector));
            var middle =
                SwingUtilities.convertPoint(
                    refusal, bounds.width / 2, bounds.height / 2, live.view());
            var hit = SwingUtilities.getDeepestComponentAt(live.view(), middle.x, middle.y);
            assertTrue(
                hit == refusal || SwingUtilities.isDescendingFrom(hit, refusal),
                "The level refusal is visible and uncovered");
          });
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
      ReviewScreenshotTest.shoot("pad-near-terrace-slope", theme, live.view(), WINDOW);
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
        // The centered pad above the ground requires a write below the new floor.
        String after =
            before
                .replace("min = [4, -64, 6]", "min = [6, -64, 6]")
                .replace("level = -61", "level = -60")
                .replace("min = [4, -64, 4]", "min = [4, -61, 4]");
        assertNotEquals(before, after);
        source.setText(after);
      });
      await(
          () -> edt(() -> !statusText(view).contains("Solve accepted.")),
          () -> "The earlier acceptance survived the edit: " + state(view));
      runWhenAvailable(view, SOLVE);
      SolvePreviewSteps.start(view);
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
        assertFalse(view.statusBar().hasAction(ReviewTestHooks.UNDO_ACCEPT));
      });
    } finally {
      live.close();
    }
  }

  private static void solveAndAccept(WorkspaceView view) throws Exception {
    runWhenAvailable(view, SOLVE);
    SolvePreviewSteps.start(view);
    await(
        () -> edt(() -> view.proposals().isOpen() && !proposals(view.proposals()).busy()),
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
                live.inputs().snapshot(),
                "--registry",
                live.inputs().registry())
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
    var water = new LinkedHashMap<String, Object>();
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
          "Level -61 can’t be reached. No level is reachable here: " + reason,
          typeRefusedLevel(live, PAD_TWO_LEVEL, new Contributions.NoLevel(reason), "-61"));
      ReviewScreenshotTest.shoot("pad-no-level-reachable", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }

  private static String typeRefusedLevel(
      Live live, Jobs.Subject address, Contributions.ReachableLevels expected, String level)
      throws Exception {
    var view = live.view();
    var source = live.source();
    String suffix = "pads-" + address.row().orElseThrow() + "-level";
    SwingUtilities.invokeAndWait(() -> view.dockHost().showPane("inspector"));
    var refused = new AtomicReference<String>();
    await(
        () ->
            edt(() -> {
              var inspector = view.elementInspector();
              if (!(named(inspector, "field-" + suffix) instanceof JTextField field)) return false;
              if (!showsReach(view, field, suffix, expected)) return false;
              for (int pass = 0; pass < 6; pass++) layout(view);
              if (live.window().getFocusOwner() != field) live.window().grant(field);
              // The provider can answer before the Inspector publishes its range. Focus and
              // asynchronous survey changes can also replace the field before the next event.
              if (field != named(inspector, "field-" + suffix)
                  || !field.isEnabled()
                  || !field.isEditable()
                  || !showsReach(view, field, suffix, expected)
                  || !earthworks(view)
                      .levelRange(address, Optional.empty())
                      .equals(Optional.of(expected))) return false;
              field.scrollRectToVisible(new Rectangle(field.getSize()));
              assertFalse(
                  field.getVisibleRect().isEmpty(), "The pad level is in view before typing");
              refused.set(enterRefusedLevel(inspector, source, field, suffix, level));
              return true;
            }),
        () ->
            "The Inspector did not publish "
                + expected
                + " for "
                + suffix
                + ": "
                + edt(() -> text(view.elementInspector())));
    return refused.get();
  }

  private static boolean showsReach(
      WorkspaceView view, JTextField field, String suffix, Contributions.ReachableLevels expected) {
    return switch (expected) {
      case Contributions.LevelRange range ->
          (range.lowest() + " to " + range.highest()).equals(numberField(field).rangeText());
      case Contributions.NoLevel ignored -> levelNote(view, "no-level-" + suffix);
      case Contributions.UncheckedLevel ignored -> levelNote(view, "unchecked-" + suffix);
    };
  }

  private static String enterRefusedLevel(
      ElementInspector inspector,
      JTextComponent source,
      JTextField field,
      String suffix,
      String level) {
    var design = source.getText();
    field.setText(level);
    field.postActionEvent();
    var refusal = (JTextComponent) named(inspector, "refusal-" + suffix);
    assertTrue(refusal.getParent().isVisible(), "The refusal is shown beside the pad level");
    assertEquals(design, source.getText(), "A refused level leaves the design unchanged");
    return refusal.getText();
  }

  /// Review reports three newly targeted cells even though the grading totals stay the same.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void reviewSaysHowManyCellsMovedWhenTheCountsMatch(Theme theme) throws Exception {
    var live = open(theme, PAD_ONE_MOVED_EAST);
    var view = live.view();
    try {
      runWhenAvailable(view, SOLVE);
      SolvePreviewSteps.start(view);
      await(
          () -> edt(() -> view.proposals().isOpen() && !proposals(view.proposals()).busy()),
          () -> "The solve did not open Review: " + state(view));
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 4; pass++) layout(view);
      });
      var shown =
          edt(() ->
              text(named(proposals(view.proposals()).pane().component(), "solvePreviewSummary")));
      // The site's pinned Earthworks module supplies the lead, including on older sites.
      var expected =
          List.of(
              "Cut or fill at 3 new cells · Cut 0 · Fill 20",
              "Same counts, different cells: 3 cells moved · Cut 0 · Fill 20");
      assertTrue(expected.contains(shown), () -> "Expected one of " + expected + ", got " + shown);
      ReviewScreenshotTest.shoot("review-cells-moved", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }

  private static ModuleContext earthworks(WorkspaceView view) {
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
            + proposals(view.proposals()).busy()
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

  /// The visible texts under `root`, one per component.
  private static List<String> texts(Component root) {
    var found = new ArrayList<String>();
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
