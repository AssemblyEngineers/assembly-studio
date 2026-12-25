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
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.drawing.DrawingTestHooks;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.provider.Arguments;

/// A copied Earthworks workspace whose pads have levels the solver can and cannot reach. Its tests
/// are in several classes because Gradle gives a whole class to one process.
abstract class EarthworksPadReachSupport {
  static final Dimension WINDOW = new Dimension(1440, 900);

  static final String SOLVE = "extension.earthworks.action.solve";

  static final Jobs.Subject PAD_TWO_LEVEL =
      new Jobs.Subject("grade", "pads", OptionalInt.of(1), Optional.of("level"));

  /// Every column of the two-by-two Area 2 lies on its edge. Pad 2 follows one side at the ground's
  /// height.
  static final UnaryOperator<String> SECOND_AREA_AND_PAD =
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
  static final UnaryOperator<String> PAD_HELD_AT_TWO_HEIGHTS =
      text ->
          text.replace(
              "level = -60 }\n  ]",
              "level = -60 },\n"
                  + "    { box = { min = [7, -64, 7] max = [10, -56, 7] } level = -60 }\n"
                  + "  ]");

  /// Pad 1 one column east: the same number of filled cells, three of them in other columns.
  static final UnaryOperator<String> PAD_ONE_MOVED_EAST =
      text ->
          text.replace(
              "min = [6, -64, 6] max = [7, -56, 7]", "min = [7, -64, 6] max = [8, -56, 7]");

  @TempDir Path temporary;

  /// Keyboard focus with no window: it tells the workspace who owns the focus, as a window would.
  static final class Focus extends DefaultKeyboardFocusManager {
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

  record Live(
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

  Live open(Theme theme, UnaryOperator<String> fixtureEdit) throws Exception {
    return open(theme, fixtureEdit, GroundFixture.PLAIN);
  }

  enum GroundFixture {
    PLAIN,
    SHORE,
    SHALLOW_SOIL
  }

  Live open(Theme theme, UnaryOperator<String> fixtureEdit, GroundFixture ground) throws Exception {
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

  static EarthworksWorkspaceFixture.Inputs surveyInputs(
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

  static void loadSurveyWorkspace(Live live) throws Exception {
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

  /// The terrace must fit its minimum flat width inside the two-by-two footprint before the solver
  /// can check Pad 2 against Area 2's held edge.
  static String terraceOverPad(String text) {
    return addAreaAndPad(text, "[4,-64,1]", "[5,-52,2]", "[4,-64,1]", "[5,-56,2]")
        .replace(
            "  fits = [berm]",
            "  fits = [berm]\n  terraces = [{ box = { min = [4,-64,1] max = [5,-52,2] } step = 4 min_width = 2 }]");
  }

  static String twoOverlappingAreas(String text) {
    return addAreaAndPad(
        withoutBerm(text).replace("max = [10, -56, 10]", "max = [9, -56, 10]"),
        "[8,-64,4]",
        "[12,-56,10]",
        "[8,-64,7]",
        "[10,-56,7]");
  }

  static String addAreaAndPad(
      String text, String areaMin, String areaMax, String padMin, String padMax) {
    return text.replace(
            "-56, 10] } }\n  ]\n",
            "-56, 10] } },\n    { box = { min = %s max = %s } }\n  ]\n".formatted(areaMin, areaMax))
        .replace(
            "level = -60 }\n  ]",
            "level = -60 },\n    { box = { min = %s max = %s } level = -61 }\n  ]"
                .formatted(padMin, padMax));
  }

  static String activeTerrace(String text, int endX) {
    return flatPad(text)
        .replace(
            "  replant",
            "  terraces = [{ box = { min = [5,-64,5] max = [%d,-56,9] } step = 1 min_width = 1 edge_slope = 1/4 }]\n  replant"
                .formatted(endX));
  }

  static String withoutBerm(String text) {
    return text.substring(0, text.indexOf("\nlandform")).replace("  fits = [berm]\n", "");
  }

  static String flatPad(String text) {
    return withoutBerm(text).replace("level = -60", "level = -61");
  }

  record ReachCase(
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
                EarthworksPadReachSupport::terraceOverPad,
                1,
                -61,
                -61,
                -60,
                "Pad 2's level -60 would move ground at the edge of Area 2"),
            new ReachCase(
                "pad-spanning-two-areas",
                EarthworksPadReachSupport::twoOverlappingAreas,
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

  static void solveAndAccept(WorkspaceView view) throws Exception {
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

  static void awaitUnchecked(Live live, Jobs.Subject address, String reason) throws Exception {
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
  static void assertSolverStops(Live live, int level, String stop) throws Exception {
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
  static String surveyShore(Path dry) throws Exception {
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
  static String shallowerSoil(Path dry) throws Exception {
    var snapshot = Json.object(Json.read(dry));
    var chunk = Json.object(Json.array(snapshot.get("chunks")).getFirst());
    chunk.put("runs", List.of(0, 768, 1, 256, 2, 97280));
    return storeInput(dry, snapshot);
  }

  static String registerWater(Path dry) throws Exception {
    var registry = Json.object(Json.read(dry));
    var blocks = Json.object(registry.get("blocks"));
    blocks.put("minecraft:water", blocks.get("minecraft:air"));
    return storeInput(dry, registry);
  }

  static String storeInput(Path dry, Map<String, Object> input) throws Exception {
    var bytes = Json.encode(input).getBytes(StandardCharsets.UTF_8);
    var hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    Files.write(dry.resolveSibling(hash + ".json"), bytes);
    return hash.substring(0, 12);
  }

  static String typeRefusedLevel(
      Live live, Jobs.Subject address, Contributions.ReachableLevels expected, String level)
      throws Exception {
    return typeRefusedLevel(live, address, expected, level, () -> {});
  }

  /// @param whileShown runs in the same event as the refusal. The refusal goes away as soon as a
  ///   new check leaves the range unknown, which can happen before the next event.
  static String typeRefusedLevel(
      Live live,
      Jobs.Subject address,
      Contributions.ReachableLevels expected,
      String level,
      Runnable whileShown)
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
              whileShown.run();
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

  static boolean showsReach(
      WorkspaceView view, JTextField field, String suffix, Contributions.ReachableLevels expected) {
    return switch (expected) {
      case Contributions.LevelRange range ->
          (range.lowest() + " to " + range.highest()).equals(numberField(field).rangeText());
      case Contributions.NoLevel ignored -> levelNote(view, "no-level-" + suffix);
      case Contributions.UncheckedLevel ignored -> levelNote(view, "unchecked-" + suffix);
    };
  }

  static String enterRefusedLevel(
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

  static ModuleContext earthworks(WorkspaceView view) {
    return view.extensionSession().loadedModules().stream()
        .filter(module -> module.name().equals("earthworks"))
        .findFirst()
        .orElseThrow()
        .context();
  }

  /// Whether a level note named `name` shows in its inline row.
  static boolean levelNote(WorkspaceView view, String name) {
    return levelNote(view, name, 1);
  }

  static boolean levelNote(WorkspaceView view, String name, int row) {
    var note = named(view.elementInspector(), name);
    return note != null && note.isVisible() && note.getParent().isVisible();
  }

  static NumberField numberField(Component component) {
    for (var current = component; current != null; current = current.getParent())
      if (current instanceof NumberField field) return field;
    return null;
  }

  static void runWhenAvailable(WorkspaceView view, String id) throws Exception {
    await(
        () ->
            edt(() -> {
              if (view.unavailableReason(id) != null) return false;
              view.run(id);
              return true;
            }),
        () -> id + " stayed unavailable: " + state(view));
  }

  static String state(WorkspaceView view) throws Exception {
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

  static String statusText(WorkspaceView view) {
    var text = new StringBuilder();
    collectLabels(view.statusBar(), text);
    return text.toString();
  }

  static void collectLabels(Component root, StringBuilder text) {
    if (root instanceof JLabel label && label.getText() != null && !label.getText().isEmpty())
      text.append(label.getText()).append(" | ");
    if (root instanceof Container container)
      for (var child : container.getComponents()) collectLabels(child, text);
  }

  /// The visible texts under `root`, one per component.
  static List<String> texts(Component root) {
    var found = new ArrayList<String>();
    collectTexts(root, found);
    return found;
  }

  static void collectTexts(Component root, List<String> into) {
    if (!root.isVisible()) return;
    if (root instanceof JTextComponent text) into.add(text.getText());
    else if (root instanceof JLabel label && label.getText() != null) into.add(label.getText());
    else if (root instanceof JButton button) into.add(button.getText());
    if (root instanceof Container container)
      for (var child : container.getComponents()) collectTexts(child, into);
  }

  static String text(Component component) {
    if (component == null) return "<missing>";
    return String.join(" | ", texts(component));
  }

  static void layout(Container root) {
    root.invalidate();
    root.doLayout();
    for (var child : root.getComponents()) if (child instanceof Container nested) layout(nested);
  }

  interface Condition {
    boolean ready() throws Exception;
  }

  interface Message {
    String text() throws Exception;
  }

  static void await(Condition condition, Message message) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
    while (!condition.ready()) {
      if (System.nanoTime() >= deadline) fail(message.text());
      Thread.sleep(20);
    }
  }
}
