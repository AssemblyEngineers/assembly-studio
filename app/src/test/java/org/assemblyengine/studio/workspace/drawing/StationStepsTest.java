package org.assemblyengine.studio.workspace.drawing;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.drawing.StationBench.GATE;
import static org.assemblyengine.studio.workspace.drawing.StationBench.ROAD_A;
import static org.assemblyengine.studio.workspace.drawing.StationBench.ROAD_B;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.JList;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.tools.LineWorker;
import org.assemblyengine.studio.tools.StationGesture.Phase;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/// The rules of the station steps, driven by clicks on the views and keys on the views and the
/// prompt.
class StationStepsTest {
  private static final ToolClient.ToolInfo TWO_RANGES = LineWorker.tool(List.of(), "deck", "rail");
  private static final ToolClient.ToolInfo WITH_HANDLES =
      LineWorker.tool(
          List.of(new ToolClient.HandleSpec("end", List.of(ToolClient.Axis.X), 1)), "span");

  private static StationBench open(ViewMode mode) throws Exception {
    var bench = new StationBench(mode);
    bench.begin();
    return bench;
  }

  private static void pick(StationBench bench, String road) throws Exception {
    bench.edt(() -> bench.stations.choose(road));
  }

  @ParameterizedTest
  @EnumSource(
      value = ViewMode.class,
      names = {"SCENE", "PLAN", "ELEVATION"})
  void onlyTheFirstClickOfADoubleClickChoosesAStation(ViewMode mode) throws Exception {
    try (var bench = open(mode)) {
      pick(bench, "road_a");
      var first = bench.pixel(ROAD_A.get(3));
      bench.click(first, 1);
      bench.click(first, 2);
      assertEquals(Phase.TO, bench.phase());
      assertEquals(OptionalLong.of(103), bench.from());
      assertFalse(onEdt(bench.stations::single), "the second click asked for nothing");
      // A hand that moves between the two clicks must not span two stations either.
      bench.click(bench.pixel(ROAD_A.get(4)), 2);
      bench.click(bench.pixel(ROAD_A.get(4)), 3);
      assertEquals(List.of(), bench.worker.spans);
      bench.click(bench.pixel(ROAD_A.get(6)), 1);
      assertEquals(List.of(List.of("103", "106")), bench.worker.spans);
    }
  }

  @Test
  void aDoubleClickOnTheRoadOnlyPicksIt() throws Exception {
    try (var bench = open(ViewMode.PLAN)) {
      var road = bench.pixel(ROAD_A.get(2));
      bench.click(road, 1);
      assertEquals(Phase.FROM, bench.phase());
      bench.click(road, 2);
      assertEquals(Phase.FROM, bench.phase());
      assertEquals(OptionalLong.empty(), bench.from());
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aToAtTheStationOfFromIsNotSent(boolean prompt) throws Exception {
    try (var bench = open(ViewMode.PLAN)) {
      pick(bench, "road_a");
      bench.press(KeyEvent.VK_RIGHT, KeyEvent.VK_RIGHT);
      if (prompt) bench.pressInPrompt(KeyEvent.VK_ENTER, KeyEvent.VK_ENTER, KeyEvent.VK_ENTER);
      else bench.press(KeyEvent.VK_ENTER, KeyEvent.VK_ENTER, KeyEvent.VK_ENTER);
      assertEquals(Phase.TO, bench.phase());
      assertEquals(List.of(), bench.worker.spans);
      assertTrue(bench.said().contains("needs a second station"), bench.said());
      assertTrue(bench.said().contains("Edit range takes a span of one"), bench.said());
      bench.press(KeyEvent.VK_RIGHT);
      assertFalse(bench.said().contains("needs a second station"), bench.said());
      bench.press(KeyEvent.VK_ENTER);
      assertEquals(List.of(List.of("101", "102")), bench.worker.spans);
    }
  }

  @Test
  void theRangeDialogTakesASpanOfOne() throws Exception {
    try (var bench = open(ViewMode.PLAN)) {
      pick(bench, "road_a");
      bench.type("span", "103", "103");
      assertEquals(List.of(List.of("103", "103")), bench.worker.spans);
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void theOpenPickEditorOwnsTheKeys(boolean prompt) throws Exception {
    try (var bench = open(ViewMode.PLAN)) {
      pick(bench, "road_a");
      bench.press(KeyEvent.VK_RIGHT, KeyEvent.VK_RIGHT);
      var at = OptionalLong.of(101);
      bench.edt(() -> bench.ui.run("tools.pick"));

      // The arrows are not the stations' while the editor is open: they reach no station command,
      // which would have to refuse them.
      bench.edt(bench.ui.messages::clear);
      send(bench, prompt, KeyEvent.VK_RIGHT);
      send(bench, prompt, KeyEvent.VK_LEFT);
      assertEquals(at, bench.at());
      assertFalse(
          bench.ui.messages.contains("Finish picking elements first."),
          () -> "" + bench.ui.messages);
      // Escape closes the editor and takes nothing out of the selection.
      send(bench, prompt, KeyEvent.VK_ESCAPE);
      assertNull(onEdt(() -> editorList(bench)), "the editor is closed");
      assertNotNull(onEdt(() -> bench.ui.panel.session().tool()));
      assertEquals(List.of("road_a"), picked(bench));
      assertEquals(Phase.FROM, bench.phase());

      // Return previews the selection, and only then do the stations start again.
      bench.edt(() -> bench.ui.run("tools.pick"));
      send(bench, prompt, KeyEvent.VK_ENTER);
      assertEquals(2, bench.worker.count("ae/tool/pick"));
      assertNull(onEdt(() -> editorList(bench)), "the preview closed the editor");
      assertEquals(Phase.FROM, bench.phase());
      assertEquals(OptionalLong.empty(), bench.from());

      // Backspace takes the element out of the editor's list and no step back.
      bench.edt(() -> bench.ui.run("tools.pick"));
      send(bench, prompt, KeyEvent.VK_BACK_SPACE);
      assertEquals(0, onEdt(() -> editorList(bench).getModel().getSize()));
      assertEquals(Phase.FROM, bench.phase());
    }
  }

  private static void send(StationBench bench, boolean prompt, int key) throws Exception {
    if (prompt) bench.pressInPrompt(key);
    else bench.press(key);
  }

  private static JList<?> editorList(StationBench bench) {
    return StationBench.all(bench.ui.view, JList.class).stream()
        .filter(java.awt.Component::isVisible)
        .filter(list -> list.getParent() != null && list.getParent().isVisible())
        .filter(list ->
            javax.swing.SwingUtilities.getAncestorOfClass(
                    org.assemblyengine.studio.tools.DrawingPrompt.class, list)
                != null)
        .findFirst()
        .orElse(null);
  }

  private static List<String> picked(StationBench bench) throws Exception {
    return onEdt(() -> bench.ui.panel.session().picks().getFirst().elements());
  }

  @Test
  void theOpenPickEditorOwnsTheClicksAndShowsNoStationMarks() throws Exception {
    try (var bench = open(ViewMode.PLAN)) {
      pick(bench, "road_a");
      bench.press(KeyEvent.VK_RIGHT, KeyEvent.VK_RIGHT, KeyEvent.VK_RIGHT);
      var marked = bench.pixel(ROAD_A.get(2));
      int shown = paintedSlice(bench, marked);
      bench.edt(() -> bench.ui.run("tools.pick"));
      assertTrue(shown != paintedSlice(bench, marked), "the marked station goes with the editor");
      bench.clickStation(105);
      bench.move(ROAD_A.get(6));
      assertEquals(OptionalLong.of(102), bench.at());
      assertEquals(OptionalLong.empty(), bench.from());
      assertNotNull(onEdt(() -> bench.ui.unavailableReason("tools.stations")));
      assertEquals(
          "Finish picking elements first.",
          onEdt(() -> bench.ui.unavailableReason("tools.station-next")));
      assertNotNull(onEdt(() -> bench.ui.unavailableReason("tools.station-set")));
      // Back is the editor's, which takes the element out of its list.
      bench.edt(() -> bench.ui.run("tools.draw-remove"));
      assertEquals(0, onEdt(() -> editorList(bench).getModel().getSize()));
      assertEquals(Phase.FROM, bench.phase());
    }
  }

  private static int paintedSlice(StationBench bench, int[] at) throws Exception {
    return onEdt(() -> {
      var top = bench.ui.view.sliceView();
      var image = new BufferedImage(top.getWidth(), top.getHeight(), BufferedImage.TYPE_INT_RGB);
      var g = image.createGraphics();
      top.paint(g);
      g.dispose();
      return image.getRGB(at[0], at[1]);
    });
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void returnAtTheElementStepDoesNotFinishTheTool(boolean prompt) throws Exception {
    try (var bench = open(ViewMode.PLAN)) {
      pick(bench, "road_a");
      bench.press(KeyEvent.VK_ESCAPE);
      assertEquals(Phase.ELEMENT, bench.phase());
      send(bench, prompt, KeyEvent.VK_ENTER);
      assertEquals(0, bench.commits());
      assertNotNull(onEdt(() -> bench.ui.panel.session().tool()));
      bench.edt(() -> bench.finish().doClick(0));
      assertEquals(1, bench.commits(), "the Finish button still finishes");
    }
  }

  @Test
  void escapeInThePromptTakesBackOneStepAtATime() throws Exception {
    try (var bench = open(ViewMode.PLAN)) {
      pick(bench, "road_a");
      bench.press(KeyEvent.VK_RIGHT, KeyEvent.VK_ENTER);
      bench.pressInPrompt(KeyEvent.VK_ESCAPE);
      assertEquals(Phase.FROM, bench.phase());
      bench.pressInPrompt(KeyEvent.VK_ESCAPE);
      assertEquals(Phase.ELEMENT, bench.phase());
      assertNotNull(onEdt(() -> bench.ui.panel.session().tool()));
      bench.pressInPrompt(KeyEvent.VK_ESCAPE);
      assertNull(onEdt(() -> bench.ui.panel.session().tool()));
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = ViewMode.class,
      names = {"SCENE", "PLAN"})
  void aStationFromTheArrowsStaysWhenTheMouseLeavesTheLine(ViewMode mode) throws Exception {
    try (var bench = open(mode)) {
      pick(bench, "road_a");
      bench.press(KeyEvent.VK_RIGHT, KeyEvent.VK_RIGHT, KeyEvent.VK_RIGHT);
      bench.move(GATE);
      bench.leave();
      assertEquals(OptionalLong.of(102), bench.at());
      // Moving onto the same station leaves it the keys'.
      bench.move(ROAD_A.get(2));
      bench.move(GATE);
      assertEquals(OptionalLong.of(102), bench.at());
      // Another station is the mouse's, which leaving the line takes away again.
      bench.move(ROAD_A.get(8));
      assertEquals(OptionalLong.of(108), bench.at());
      bench.move(GATE);
      assertEquals(OptionalLong.empty(), bench.at());
      bench.move(ROAD_A.get(5));
      bench.leave();
      assertEquals(OptionalLong.empty(), bench.at());
    }
  }

  @Test
  void anArrowWithShiftMovesNoStation() throws Exception {
    try (var bench = open(ViewMode.PLAN)) {
      pick(bench, "road_a");
      var canvas = bench.canvas();
      bench.press(canvas, KeyEvent.VK_RIGHT, InputEvent.SHIFT_DOWN_MASK);
      assertEquals(OptionalLong.empty(), bench.at());
    }
  }

  @Test
  void pickStationsInViewGivesTheViewTheFocus() throws Exception {
    try (var bench = open(ViewMode.PLAN)) {
      pick(bench, "road_a");
      bench.press(KeyEvent.VK_ESCAPE);
      bench.edt(bench.focused::clear);
      bench.edt(() -> bench.ui.run("tools.stations"));
      assertEquals(Phase.FROM, bench.phase());
      var canvas = bench.canvas();
      assertTrue(bench.focused.contains(canvas), () -> "focused " + bench.focused);
    }
  }

  enum Way {
    CLICK,
    RETURN_ON_THE_VIEW,
    RETURN_IN_THE_PROMPT,
    PICKING_CLICK,
    COMMIT_AFTER_THE_RANGE
  }

  @ParameterizedTest
  @EnumSource(Way.class)
  void aWaitingSolveStopsEveryWayIn(Way way) throws Exception {
    var busy = new AtomicBoolean();
    try (var bench = new StationBench(ViewMode.PLAN)) {
      bench.edt(() -> bench.ui.panel.externalJobs(busy::get, () -> "Solving grade", () -> {}));
      bench.begin();
      if (way != Way.PICKING_CLICK) pick(bench, "road_a");
      if (way == Way.RETURN_ON_THE_VIEW
          || way == Way.RETURN_IN_THE_PROMPT
          || way == Way.COMMIT_AFTER_THE_RANGE) bench.press(KeyEvent.VK_RIGHT, KeyEvent.VK_ENTER);
      if (way == Way.COMMIT_AFTER_THE_RANGE) {
        bench.worker.holdRanges = true;
        bench.press(KeyEvent.VK_RIGHT, KeyEvent.VK_RIGHT, KeyEvent.VK_ENTER);
        assertEquals(Phase.SENDING, bench.phase());
      } else if (way == Way.RETURN_ON_THE_VIEW || way == Way.RETURN_IN_THE_PROMPT) {
        bench.press(KeyEvent.VK_RIGHT, KeyEvent.VK_RIGHT);
      }
      var phase = bench.phase();
      var from = bench.from();
      var sent = bench.worker.spans.size();
      var picks = bench.worker.count("ae/tool/pick");
      busy.set(true);
      bench.edt(() -> {
        bench.ui.panel.layer().drawingInputChanged();
        bench.ui.messages.clear();
      });

      switch (way) {
        case CLICK -> bench.clickStation(103);
        case RETURN_ON_THE_VIEW -> bench.press(KeyEvent.VK_ENTER);
        case RETURN_IN_THE_PROMPT -> bench.pressInPrompt(KeyEvent.VK_ENTER);
        case PICKING_CLICK -> bench.click(ROAD_A.get(2));
        case COMMIT_AFTER_THE_RANGE -> bench.edt(bench.worker::release);
      }

      assertTrue(bench.ui.messages.contains("Solving grade…"), () -> "" + bench.ui.messages);
      assertEquals(sent, bench.worker.spans.size());
      assertEquals(picks, bench.worker.count("ae/tool/pick"));
      assertEquals(0, bench.commits());
      if (way == Way.COMMIT_AFTER_THE_RANGE) {
        assertTrue(onEdt(() -> bench.ui.panel.session().ranges().getFirst().value().isPresent()));
        busy.set(false);
        bench.edt(() -> bench.ui.panel.layer().drawingInputChanged());
        assertEquals(0, bench.commits(), "the tool does not finish by itself");
        bench.edt(() -> bench.finish().doClick(0));
        assertEquals(1, bench.commits());
      } else {
        assertEquals(phase, bench.phase());
        assertEquals(from, bench.from());
      }
    }
  }

  private static LanguageServer.Element element(String name, String owner) {
    return new LanguageServer.Element(name, "test_piece", owner, "a.ae", 0, 0, null);
  }

  private static void beginQualified(StationBench bench) throws Exception {
    bench.worker.pickFields =
        Map.of(
            "aspect", "sample.music:tunable",
            "explicitKinds", List.of(),
            "matches", List.of(Map.of("component", "sample.brass", "kind", "test_piece")));
    bench.begin();
  }

  @Test
  void aClickUsesTheSessionRuleAndTheComponentOfTheElementAtOpen() throws Exception {
    var language = new ToolPanelHarness.CatalogLanguage();
    language.elements =
        List.of(element("road_a", "sample.brass"), element("road_b", "sample.wind"));
    try (var bench = new StationBench(ViewMode.PLAN, language)) {
      beginQualified(bench);
      language.elements = List.of(element("road_b", "sample.brass"));
      bench.click(ROAD_B.getFirst());
      assertEquals(0, bench.worker.count("ae/tool/pick"));
      assertEquals(Phase.ELEMENT, bench.phase());
      bench.click(ROAD_A.getFirst());
      assertEquals(1, bench.worker.count("ae/tool/pick"));
      assertEquals(Phase.FROM, bench.phase());
    }
  }

  @Test
  void thePickEditorUsesTheCapturedComponentAfterTheInspectorRefreshes() throws Exception {
    var language = new ToolPanelHarness.CatalogLanguage();
    language.elements =
        List.of(element("road_a", "sample.brass"), element("road_b", "sample.wind"));
    try (var bench = new StationBench(ViewMode.PLAN, language)) {
      beginQualified(bench);
      bench.edt(() -> {
        language.elements =
            List.of(element("road_a", "sample.wind"), element("road_b", "sample.brass"));
        bench.ui.run("tools.pick");
        select(bench, language.elements.getLast());
        assertNotNull(bench.ui.unavailableReason("tools.pick-selected"));
        bench.ui.run("tools.pick-selected");
        select(bench, language.elements.getFirst());
        assertNull(bench.ui.unavailableReason("tools.pick-selected"));
        bench.ui.run("tools.pick-selected");
        assertEquals(
            "This element is already selected.", bench.ui.unavailableReason("tools.pick-selected"));
        assertEquals(
            List.of("road_a"),
            StationBench.all(bench.ui.view, ToolPickEditor.class).getFirst().elements());
        bench.ui.run("tools.pick");
      });
      assertEquals(
          List.of("road_a"), onEdt(() -> bench.ui.panel.session().picks().getFirst().elements()));
    }
  }

  private static void select(StationBench bench, LanguageServer.Element element) {
    var members =
        new WorkspaceClient.Members(
            new Retained(2, "2", Map.of(), false),
            new WorkspaceClient.ElementRef(element.name(), element.kind(), element.component()),
            List.of(),
            Map.of(),
            Map.of(),
            List.of());
    var target = new WorkspaceClient.ElementTarget(element.path(), LineWorker.target().start());
    bench.ui.panel.select(InspectorTestHooks.memberSelection(target, members, false));
  }

  @Test
  void anInitialStationLineKeepsTheEmptyPickMessageVisible() throws Exception {
    var language = new ToolPanelHarness.CatalogLanguage();
    language.elements = List.of(element("road_a", "sample.wind"));
    try (var bench = new StationBench(ViewMode.PLAN, language)) {
      bench.worker.lineAtBegin = true;
      beginQualified(bench);
      assertEquals(Phase.FROM, bench.phase());
      assertEquals(
          "Nothing in this design fits.", onEdt(() -> bench.ui.unavailableReason("tools.pick")));
      assertTrue(bench.said().contains("Nothing in this design fits."), bench.said());
      assertFalse(bench.said().contains("sample.music:tunable"));
    }
  }

  @Test
  void aKindWithNoMatchingElementOffersNeitherTheChooserNorAStationClick() throws Exception {
    var language = new ToolPanelHarness.CatalogLanguage();
    language.elements = List.of(element("road_a", "sample.wind"));
    try (var bench = new StationBench(ViewMode.PLAN, language)) {
      beginQualified(bench);
      String message = "Nothing in this design fits.";
      assertEquals(message, onEdt(() -> bench.ui.unavailableReason("tools.pick")));
      assertTrue(bench.said().contains(message), bench.said());
      assertFalse(bench.said().contains("sample.music:tunable"));
      assertFalse(bench.said().contains("Pick elements"));
      bench.edt(() -> bench.ui.run("tools.pick"));
      assertTrue(StationBench.all(bench.ui.view, ToolPickEditor.class).isEmpty());
      bench.click(ROAD_A.getFirst());
      assertEquals(0, bench.worker.count("ae/tool/pick"));
      assertEquals("road_a", onEdt(() -> bench.ui.view.sliceView().selected()));
    }
  }

  @Test
  void anElementOfTheWrongKindIsNamedWithTheKindsThePickTakes() throws Exception {
    try (var bench = open(ViewMode.PLAN)) {
      bench.worker.others.put("gate", "test_gate");
      bench.click(GATE);
      var said = bench.said();
      assertTrue(
          said.contains(
              "The element gate has the kind test_gate, and the road pick takes test_piece."),
          said);
      assertEquals(Phase.ELEMENT, bench.phase());
    }
  }

  private static void loseThePick(StationBench bench, String road) throws Exception {
    bench.worker.pickFailure = ServeError.of(-32803, "Response too large", Map.of());
    pick(bench, road);
    bench.worker.pickFailure = null;
  }

  @Test
  void afterAnAnswerTooLargeTheStepSaysWhatIsMissing() throws Exception {
    try (var bench = open(ViewMode.PLAN)) {
      loseThePick(bench, "road_a");
      assertEquals(Phase.NUMBERS, bench.phase());
      var said = bench.said();
      assertTrue(said.contains("Stations as numbers"), said);
      assertTrue(said.contains("Enter the stations as numbers."), said);
      assertFalse(said.contains("Pick an element"), said);

      bench.type("span", "101", "104");
      said = bench.said();
      assertTrue(said.contains("Only Finish is left."), said);
      assertEquals(0, bench.commits());
      // Return is Finish's again, and its label says so.
      assertTrue(onEdt(() -> bench.finish().getToolTipText()).contains("(Enter)"));
      bench.press(KeyEvent.VK_ENTER);
      assertEquals(1, bench.commits());
    }
  }

  @Test
  void aPickWithALostAnswerAsksForASpanGivenBeforeIt() throws Exception {
    try (var bench = new StationBench(ViewMode.PLAN)) {
      bench.begin(TWO_RANGES);
      pick(bench, "road_a");
      bench.clickStation(101);
      bench.clickStation(104);
      bench.press(KeyEvent.VK_ESCAPE);
      assertEquals(Phase.ELEMENT, bench.phase());
      loseThePick(bench, "road_b");
      assertEquals(List.of("deck", "rail"), onEdt(bench.stations::missing));
      bench.type("deck", "101", "104");
      var said = bench.said();
      assertTrue(said.contains("Give the stations of rail as numbers with Edit range."), said);

      // Lines that arrive again start the pointing again.
      bench.edt(() -> bench.worker.changeLine(ROAD_B));
      assertEquals(Phase.FROM, bench.phase());
    }
  }

  @Test
  void aRangeWithALostAnswerIsAskedForAgain() throws Exception {
    try (var bench = new StationBench(ViewMode.PLAN)) {
      bench.begin(TWO_RANGES);
      pick(bench, "road_a");
      bench.clickStation(101);
      bench.clickStation(104);
      assertEquals(List.of("rail"), onEdt(bench.stations::missing));
      bench.worker.rangeFailure = ServeError.of(-32803, "Response too large", Map.of());
      bench.type("deck", "102", "105");
      // The tool may hold either span of the deck now.
      assertEquals(List.of("deck", "rail"), onEdt(bench.stations::missing));
    }
  }

  @Test
  void aLaterPickThatSendsNoLinesLeavesTheStationsToBeTyped() throws Exception {
    try (var bench = open(ViewMode.PLAN)) {
      pick(bench, "road_a");
      bench.press(KeyEvent.VK_ESCAPE);
      loseThePick(bench, "road_b");
      assertEquals(Phase.NUMBERS, bench.phase());
      bench.worker.omitLines = true;
      bench.edt(() -> bench.ui.run("tools.pick"));
      bench.edt(() -> bench.ui.run("tools.pick"));
      assertEquals(3, bench.worker.count("ae/tool/pick"));
      assertEquals(Phase.NUMBERS, bench.phase());
    }
  }

  private static void span(
      StationBench bench, List<org.assemblyengine.studio.serve.Point> road, int from, int to)
      throws Exception {
    bench.click(road.get(from));
    bench.click(road.get(to));
  }

  @Test
  void aNewElementAsksForEveryRangeAgain() throws Exception {
    try (var bench = new StationBench(ViewMode.PLAN)) {
      bench.begin(TWO_RANGES);
      pick(bench, "road_a");
      assertEquals("deck", bench.range());
      span(bench, ROAD_A, 1, 4);
      assertEquals("rail", bench.range(), "the next range is asked for");
      bench.press(KeyEvent.VK_ESCAPE);
      assertEquals(Phase.ELEMENT, bench.phase());

      pick(bench, "road_b");
      assertEquals("deck", bench.range(), "deck was given for the other road");
      span(bench, ROAD_B, 1, 3);
      assertEquals("rail", bench.range());
      assertEquals(0, bench.commits());
      span(bench, ROAD_B, 2, 5);
      assertEquals(1, bench.commits());
    }
  }

  @Test
  void aRangeTypedSinceThePickCountsAsGiven() throws Exception {
    try (var bench = new StationBench(ViewMode.PLAN)) {
      bench.begin(TWO_RANGES);
      pick(bench, "road_a");
      span(bench, ROAD_A, 1, 4);
      bench.press(KeyEvent.VK_ESCAPE);
      pick(bench, "road_b");
      bench.type("deck", "101", "103");
      bench.edt(() -> bench.ui.run("tools.stations"));
      assertEquals("rail", bench.range(), "only rail is still to give");
      span(bench, ROAD_B, 2, 5);
      assertEquals(1, bench.commits());
    }
  }

  @Test
  void aRangeWithoutALineStillWaitsAfterANewPick() throws Exception {
    try (var bench = new StationBench(ViewMode.PLAN)) {
      bench.begin(TWO_RANGES);
      bench.worker.unlined.add("rail");
      pick(bench, "road_a");
      bench.type("rail", "101", "102");
      bench.edt(() -> bench.ui.run("tools.stations"));
      bench.press(KeyEvent.VK_ESCAPE);
      pick(bench, "road_b");
      span(bench, ROAD_B, 1, 3);
      assertEquals(0, bench.commits(), "rail is the other road's");
      assertEquals(List.of("rail"), onEdt(bench.stations::missing));
    }
  }

  @Test
  void pickStationsInViewMovesToTheNextRange() throws Exception {
    try (var bench = new StationBench(ViewMode.PLAN)) {
      bench.begin(TWO_RANGES);
      pick(bench, "road_a");
      assertEquals("deck", bench.range());
      bench.edt(() -> bench.ui.run("tools.stations"));
      assertEquals("rail", bench.range());
      bench.edt(() -> bench.ui.run("tools.stations"));
      assertEquals("deck", bench.range());
    }
  }

  @Test
  void aToolWithHandlesNeitherStartsNorFinishesByItself() throws Exception {
    try (var bench = new StationBench(ViewMode.PLAN)) {
      bench.worker.lineAtBegin = true;
      bench.begin(WITH_HANDLES);
      assertEquals(Phase.IDLE, bench.phase());
      bench.edt(() -> bench.ui.run("tools.stations"));
      assertEquals(Phase.FROM, bench.phase());
      span(bench, ROAD_A, 3, 6);
      assertEquals(List.of(List.of("103", "106")), bench.worker.spans);
      assertEquals(0, bench.commits());

      // Nor with its pick given: its handles may still be to move.
      bench.edt(() -> bench.ui.panel.session().pick("road", List.of("road_a")));
      bench.edt(() -> bench.ui.run("tools.stations"));
      span(bench, ROAD_A, 2, 5);
      assertEquals(2, bench.worker.spans.size());
      assertEquals(0, bench.commits());
    }
  }

  @Test
  void aToolWhosePickIsEmptyDoesNotFinishByItself() throws Exception {
    try (var bench = new StationBench(ViewMode.PLAN)) {
      // A tool that gives its line at once asks for the stations first.
      bench.worker.lineAtBegin = true;
      bench.begin();
      bench.edt(() -> bench.ui.run("tools.stations"));
      assertEquals(Phase.FROM, bench.phase());
      span(bench, ROAD_A, 3, 6);
      assertEquals(List.of(List.of("103", "106")), bench.worker.spans);
      assertEquals(0, bench.commits());
    }
  }

  @Test
  void aHandleInFrontOfTheLineIsPointedAtInstead() throws Exception {
    try (var bench = new StationBench(ViewMode.SCENE)) {
      bench.worker.lineAtBegin = true;
      bench.begin(WITH_HANDLES);
      bench.edt(() -> bench.ui.run("tools.stations"));
      bench.move(ROAD_A.get(5));
      assertEquals(OptionalLong.of(105), bench.at());
      // The handle stands on the second cell of the walk.
      bench.move(ROAD_A.get(1));
      assertEquals(OptionalLong.empty(), bench.at());
    }
  }

  @Test
  void aChosenElementOutsideItsStepIsIgnored() throws Exception {
    try (var bench = open(ViewMode.PLAN)) {
      pick(bench, "road_a");
      pick(bench, "road_b");
      assertEquals(1, bench.worker.count("ae/tool/pick"));
    }
  }

  @Test
  void aClickDuringASettingsElementPickDoesNotPickForTheTool() throws Exception {
    try (var bench = open(ViewMode.PLAN)) {
      bench.edt(
          () -> bench.ui.view.pickElement("Pick a keep", element -> true, element -> {}, () -> {}));
      bench.click(ROAD_A.get(2));
      assertEquals(0, bench.worker.count("ae/tool/pick"));
      assertEquals(Phase.ELEMENT, bench.phase());
    }
  }

  @Test
  void aClickAwayFromTheLineSelectsAsUsual() throws Exception {
    try (var bench = open(ViewMode.PLAN)) {
      pick(bench, "road_a");
      bench.click(GATE);
      assertEquals("gate", onEdt(() -> bench.ui.view.sliceView().selected()));
      assertEquals(Phase.FROM, bench.phase());
    }
  }

  @Test
  void theToolsClickComesBeforeAnOverlaysInTop() throws Exception {
    try (var bench = open(ViewMode.PLAN)) {
      var overlay = new AtomicBoolean();
      bench.edt(() ->
          bench
              .ui
              .view
              .sliceView()
              .overlayClick(event -> {
                overlay.set(true);
                return true;
              }));
      pick(bench, "road_a");
      bench.clickStation(103);
      assertEquals(OptionalLong.of(103), bench.from());
      assertFalse(overlay.get());
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = ViewMode.class,
      names = {"SCENE", "PLAN"})
  void theMarksFollowTheView(ViewMode mode) throws Exception {
    try (var bench = open(mode)) {
      pick(bench, "road_a");
      bench.press(KeyEvent.VK_RIGHT, KeyEvent.VK_ENTER);
      for (int i = 0; i < 8; i++) bench.press(KeyEvent.VK_RIGHT);
      int span = onEdt(() -> StudioTheme.color("cad-selection").getRGB());
      // The span, clear of the ends and their labels, is drawn from shapes kept between paints.
      var before = bench.pixel(ROAD_A.get(7));
      assertTrue(shows(bench, mode, before, span), "the span");
      if (mode == ViewMode.SCENE)
        bench.edt(() -> bench.ui.view.moveTo(new Camera(4, 4, 6, 0.3, 1.2, 20)));
      else bench.drag(60);
      var after = bench.pixel(ROAD_A.get(7));
      assertTrue(Math.abs(after[0] - before[0]) > 8, "the view moved");
      assertTrue(shows(bench, mode, after, span), "the span, moved with the view");
    }
  }

  // Within a pixel of where the cell lands, since a thick line is antialiased at its edges.
  private static boolean shows(StationBench bench, ViewMode mode, int[] at, int color)
      throws Exception {
    for (int dx = -1; dx <= 1; dx++)
      for (int dy = -1; dy <= 1; dy++)
        if (painted(bench, mode, new int[] {at[0] + dx, at[1] + dy}) == color) return true;
    return false;
  }

  private static int painted(StationBench bench, ViewMode mode, int[] at) throws Exception {
    if (mode != ViewMode.SCENE) return paintedSlice(bench, at);
    return onEdt(() -> {
      var image =
          new BufferedImage(
              bench.ui.view.getWidth(), bench.ui.view.getHeight(), BufferedImage.TYPE_INT_RGB);
      var g = image.createGraphics();
      bench.ui.view.paint(g);
      g.dispose();
      return image.getRGB(at[0], at[1]);
    });
  }

  @Test
  void aLineThatChangesTakesTheNewCells() throws Exception {
    try (var bench = open(ViewMode.PLAN)) {
      pick(bench, "road_a");
      bench.edt(() -> bench.worker.changeLine(ROAD_B));
      assertEquals(ROAD_B, onEdt(() -> bench.stations.line().orElseThrow().cells()));
    }
  }

  @Test
  void aRangeThatCouldNotBeSentAsksForToAgain() throws Exception {
    try (var bench = new StationBench(ViewMode.PLAN)) {
      bench.worker.lineAtBegin = true;
      bench.begin(WITH_HANDLES);
      bench.edt(() -> bench.ui.run("tools.stations"));
      bench.clickStation(103);
      // A move still to be sent goes before the range, and the connection takes neither.
      bench.worker.refuseMoves = true;
      var session = onEdt(() -> bench.ui.panel.session());
      var to = bench.pixel(ROAD_A.get(6));
      bench.edt(() -> {
        var handle = session.handles().getFirst();
        session.move(
            handle.handle(),
            handle.index(),
            new org.assemblyengine.studio.serve.Point(9_500, 4_500, 2_500));
        bench.stations.pointAt(OptionalLong.of(106));
        bench.stations.set();
      });
      assertEquals(List.of(), bench.worker.spans);
      assertEquals(Phase.TO, bench.phase());
    }
  }

  @Test
  void theNumberMessageGoesOnceTheNumberIsRight() throws Exception {
    try (var bench = open(ViewMode.PLAN)) {
      bench.edt(() -> bench.ui.run("tools.range"));
      var dialog = bench.dialogs.getLast();
      var fields = onEdt(() -> StationBench.all(dialog, JTextField.class));
      var message =
          onEdt(() ->
              StationBench.all(dialog, JTextArea.class).stream()
                  .filter(text -> "toolRangeMessage".equals(text.getName()))
                  .findFirst()
                  .orElseThrow());
      bench.edt(() -> {
        fields.getFirst().setText("abc");
        arrow(fields.getFirst(), "UP");
      });
      assertEquals("Enter a number to move it by one.", onEdt(message::getText));
      assertEquals("abc", onEdt(fields.getFirst()::getText));
      bench.edt(() -> fields.getLast().setText("7"));
      assertEquals("Enter a number to move it by one.", onEdt(message::getText));
      bench.edt(() -> fields.getFirst().setText("5"));
      assertEquals("", onEdt(message::getText));
      // An empty field starts at 0.
      bench.edt(() -> {
        fields.getLast().setText("");
        arrow(fields.getLast(), "UP");
      });
      assertEquals("0", onEdt(fields.getLast()::getText));
    }
  }

  private static void arrow(JTextField field, String key) {
    var id = field.getInputMap().get(KeyStroke.getKeyStroke(key));
    field.getActionMap().get(id).actionPerformed(new java.awt.event.ActionEvent(field, 0, key));
  }

  @Test
  void theRangeDialogGoesWithItsSession() throws Exception {
    try (var bench = open(ViewMode.PLAN)) {
      bench.edt(() -> bench.ui.run("tools.range"));
      var dialog = bench.dialogs.getLast();
      assertFalse(onEdt(dialog::dismissed));
      bench.edt(() -> bench.ui.panel.session().cancel());
      assertTrue(onEdt(dialog::dismissed));
    }
  }
}
