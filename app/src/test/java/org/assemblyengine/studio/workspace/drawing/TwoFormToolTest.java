package org.assemblyengine.studio.workspace.drawing;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import javax.swing.AbstractButton;
import javax.swing.DefaultListModel;
import javax.swing.JList;
import javax.swing.JTextField;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.tools.LineWorker;
import org.assemblyengine.studio.tools.StationGesture.Phase;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// A tool that takes either a drawn path or a picked road, through the views, the prompt and the
/// keys. A new element is opened as scratch, and an existing one as begin.
class TwoFormToolTest {
  private static final ToolClient.Sequence PATH = new ToolClient.Sequence(2, 16, false);
  private static final ToolClient.ToolInfo ROUTE = LineWorker.twoForms(PATH, "span");
  private static final String EITHER = "Place at least 2 points or pick an element first.";
  private static final String POINTS = "Place at least 2 points first.";
  private static final String HELD =
      "The road pick holds road_a. Remove the points, or clear the pick.";
  private static final String ENDED = "The tool session ended. ";
  private static final String STARTED = "Finish this drawing first.";
  private static final Point FIRST = new Point(1, 4, 6);
  private static final Point SECOND = new Point(3, 4, 6);

  /// The ways to press Finish.
  private enum Finish {
    BUTTON,
    KEY_ON_VIEW,
    KEY_IN_PROMPT
  }

  private static StationBench bench() throws Exception {
    return new StationBench(ViewMode.PLAN);
  }

  private static StationBench added(ToolClient.ToolInfo tool) throws Exception {
    var bench = bench();
    add(bench, tool);
    return bench;
  }

  private static void add(StationBench bench, ToolClient.ToolInfo tool) throws Exception {
    bench.worker.offer(tool);
    bench.edt(
        () -> bench.ui.panel.session().scratch(tool, "ends.ae", "test_carry", "carry_1", null));
  }

  @ParameterizedTest
  @EnumSource(Finish.class)
  void aDrawnPathIsFinished(Finish how) throws Exception {
    try (var bench = added(ROUTE)) {
      assertEquals(EITHER, refusal(bench, "tools.commit"));
      assertEquals("Pick an element first.", refusal(bench, "tools.stations"));
      assertTrue(bench.said().contains(EITHER), bench.said());
      assertTrue(offersBack(bench));
      bench.click(FIRST);
      assertEquals(POINTS, refusal(bench, "tools.commit"));
      bench.click(SECOND);
      finish(bench, how);
      assertEquals(
          List.of(Map.of("type", "sequence", "points", List.of(FIRST.toJson(), SECOND.toJson()))),
          bench.worker.gestures);
      assertEquals(1, bench.commits());
      assertEquals(0, bench.worker.count("ae/tool/pick"));
    }
  }

  @Test
  void aPathOfTypedPointsIsFinishedFromTheKeyboard() throws Exception {
    try (var bench = added(ROUTE)) {
      type(bench, "1,4,6");
      type(bench, "3,4,6");
      bench.press(KeyEvent.VK_ENTER);
      assertEquals(1, bench.worker.gestures.size());
      assertEquals(1, bench.commits());
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = ViewMode.class,
      names = {"SCENE", "PLAN"})
  void aPickAndTwoClicksFinishTheTool(ViewMode mode) throws Exception {
    try (var bench = new StationBench(mode)) {
      add(bench, ROUTE);
      pick(bench, "road_a", Finish.BUTTON);
      assertEquals(Phase.FROM, bench.phase());
      assertTrue(bench.said().contains("From station"), bench.said());
      bench.clickStation(101);
      bench.move(StationBench.ROAD_A.get(3));
      assertEquals(OptionalLong.of(103), bench.at());
      bench.clickStation(104);
      assertEquals(List.of(List.of("101", "104")), bench.worker.spans);
      assertEquals(1, bench.commits());
      assertEquals(List.of(), bench.worker.gestures);
    }
  }

  @Test
  void aPickAndTwoStationsFromTheKeyboardFinishTheTool() throws Exception {
    try (var bench = added(ROUTE)) {
      pick(bench, "road_a", Finish.KEY_IN_PROMPT);
      bench.press(KeyEvent.VK_RIGHT, KeyEvent.VK_ENTER, KeyEvent.VK_RIGHT, KeyEvent.VK_ENTER);
      assertEquals(List.of(List.of("100", "101")), bench.worker.spans);
      assertEquals(1, bench.commits());
      assertEquals(List.of(), bench.worker.gestures);
    }
  }

  @ParameterizedTest
  @EnumSource(Finish.class)
  void aPickAloneIsFinishedWithoutADrawing(Finish how) throws Exception {
    try (var bench = added(ROUTE)) {
      bench.worker.unlined.add("span");
      pick(bench, "road_a", Finish.BUTTON);
      assertNull(refusal(bench, "tools.commit"));
      assertFalse(bench.said().contains("First point"), bench.said());
      assertFalse(bench.said().contains(EITHER), bench.said());
      assertEquals("Cancel edit", onEdt(() -> bench.ui.panel.drawingActionName("tools.cancel")));
      assertFalse(offersBack(bench));
      finish(bench, how);
      assertEquals(List.of(), bench.worker.gestures);
      assertEquals(1, bench.commits());
      assertNull(onEdt(() -> bench.ui.panel.session().tool()));
    }
  }

  @Test
  void escapeOnceAPickIsFilledCancelsTheTool() throws Exception {
    try (var bench = added(ROUTE)) {
      bench.worker.unlined.add("span");
      pick(bench, "road_a", Finish.BUTTON);
      bench.press(KeyEvent.VK_ESCAPE);
      assertNull(onEdt(() -> bench.ui.panel.session().tool()));
      assertEquals(0, bench.commits());
    }
  }

  /// The keys pressed anywhere in the window are the drawing's only while it is needed, so they
  /// reach the station steps first.
  @Test
  void theWorkspaceKeysAreTheDrawingsOnlyWhileItIsNeeded() throws Exception {
    try (var bench = added(ROUTE)) {
      var view = (javax.swing.JComponent) bench.canvas();
      assertTrue(workspaceTakes(bench, view, KeyEvent.VK_ENTER), "a drawing is needed");
      pick(bench, "road_a", Finish.BUTTON);
      assertEquals(Phase.FROM, bench.phase());
      assertFalse(workspaceTakes(bench, view, KeyEvent.VK_ENTER));
      assertFalse(workspaceTakes(bench, view, KeyEvent.VK_ESCAPE));
      assertEquals(0, bench.commits());
      assertNotNull(onEdt(() -> bench.ui.panel.session().tool()));
    }
  }

  private static boolean workspaceTakes(StationBench bench, javax.swing.JComponent view, int key)
      throws Exception {
    var taken = new boolean[1];
    bench.edt(() -> {
      var previous = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      var focus = new Dispatchers();
      KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
      try {
        bench.ui.panel.watchDrawingEscape(bench.ui.view);
        taken[0] = focus.press(view, key);
      } finally {
        KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
      }
    });
    return taken[0];
  }

  private static final class Dispatchers extends DefaultKeyboardFocusManager {
    boolean press(javax.swing.JComponent source, int code) {
      var event = new KeyEvent(source, KeyEvent.KEY_PRESSED, 0, 0, code, KeyEvent.CHAR_UNDEFINED);
      return getKeyEventDispatchers().stream()
          .anyMatch(dispatcher -> dispatcher.dispatchKeyEvent(event));
    }
  }

  @Test
  void clearingThePickBringsBackTheNeedForPoints() throws Exception {
    try (var bench = added(ROUTE)) {
      pick(bench, "road_a", Finish.BUTTON);
      assertNull(refusal(bench, "tools.commit"));
      clearPick(bench);
      assertEquals(Phase.IDLE, bench.phase());
      assertEquals(EITHER, refusal(bench, "tools.commit"));
      assertTrue(bench.said().contains("First point"), bench.said());
      bench.click(FIRST);
      bench.click(SECOND);
      bench.press(KeyEvent.VK_ENTER);
      assertEquals(1, bench.worker.gestures.size());
      assertEquals(1, bench.commits());
    }
  }

  @Test
  void aStartedDrawingHasToBeRemovedBeforeAPick() throws Exception {
    try (var bench = added(ROUTE)) {
      bench.click(FIRST);
      assertEquals(STARTED, refusal(bench, "tools.pick"));
      assertEquals(STARTED, refusal(bench, "tools.stations"));
      bench.press(KeyEvent.VK_BACK_SPACE);
      assertEquals(List.of(), onEdt(() -> bench.ui.panel.session().drawing()));
      assertNull(refusal(bench, "tools.pick"));
      pick(bench, "road_a", Finish.BUTTON);
      assertNull(refusal(bench, "tools.commit"));
      assertNull(refusal(bench, "tools.stations"));
    }
  }

  /// The command refuses a pick over a started drawing, so only a caller of the session gets here.
  @Test
  void aPickTakenOverAStartedDrawingIsNotFinishedWithIt() throws Exception {
    try (var bench = added(ROUTE)) {
      bench.click(FIRST);
      bench.edt(() -> bench.ui.panel.session().pick("road", List.of("road_a")));
      assertEquals(Phase.IDLE, bench.phase());
      assertEquals(HELD, refusal(bench, "tools.commit"));
      bench.click(SECOND);
      bench.press(KeyEvent.VK_ENTER);
      assertEquals(List.of(), bench.worker.gestures);
      assertEquals(0, bench.commits());
    }
  }

  @Test
  void aDrawingOverAHeldPickIsFinishedOnceThePointsAreRemoved() throws Exception {
    try (var bench = added(ROUTE)) {
      bench.worker.unlined.add("span");
      pick(bench, "road_a", Finish.BUTTON);
      bench.click(FIRST);
      assertEquals(HELD, refusal(bench, "tools.commit"));
      bench.click(SECOND);
      assertEquals(HELD, refusal(bench, "tools.commit"));
      bench.press(KeyEvent.VK_ENTER);
      assertEquals(0, bench.commits());
      bench.press(KeyEvent.VK_BACK_SPACE, KeyEvent.VK_BACK_SPACE);
      assertNull(refusal(bench, "tools.commit"));
      bench.press(KeyEvent.VK_ENTER);
      assertEquals(List.of(), bench.worker.gestures);
      assertEquals(1, bench.commits());
      assertEquals(1, bench.worker.count("ae/tool/scratch"));
    }
  }

  @Test
  void aDrawingOverAHeldPickIsFinishedOnceThePickIsCleared() throws Exception {
    try (var bench = added(ROUTE)) {
      bench.worker.unlined.add("span");
      pick(bench, "road_a", Finish.BUTTON);
      bench.click(FIRST);
      bench.click(SECOND);
      assertNull(refusal(bench, "tools.pick"));
      clearPick(bench);
      assertEquals(List.of(FIRST, SECOND), onEdt(() -> bench.ui.panel.session().drawing()));
      assertEquals(STARTED, refusal(bench, "tools.pick"));
      assertNull(refusal(bench, "tools.commit"));
      bench.press(KeyEvent.VK_ENTER);
      assertEquals(1, bench.worker.gestures.size());
      assertEquals(1, bench.commits());
    }
  }

  /// A pick that needs an element can't be cleared, so only the points can go.
  @Test
  void aDrawingOverAPickThatNeedsAnElementHasOneWayOut() throws Exception {
    try (var bench = added(picking(new ToolClient.PickSpec("road", List.of("test_piece"), 1, 1)))) {
      bench.edt(() -> bench.ui.panel.session().pick("road", List.of("road_a")));
      bench.click(FIRST);
      assertEquals(
          "The road pick holds road_a. Remove the points to finish with it.",
          refusal(bench, "tools.commit"));
      assertEquals(STARTED, refusal(bench, "tools.pick"));
    }
  }

  @Test
  void theHeldPickThatCantBeClearedIsTheOneNamed() throws Exception {
    var road = new ToolClient.PickSpec("road", List.of("test_piece"), 0, 1);
    var host = new ToolClient.PickSpec("host", List.of("test_piece"), 1, 1);
    try (var bench = added(picking(road, host))) {
      bench.edt(() -> bench.ui.panel.session().pick("road", List.of("road_a")));
      bench.edt(() -> bench.ui.panel.session().pick("host", List.of("road_b")));
      bench.click(FIRST);
      assertEquals(
          "The host pick holds road_b. Remove the points to finish with it.",
          refusal(bench, "tools.commit"));
      assertEquals(STARTED, refusal(bench, "tools.pick"));
    }
  }

  @Test
  void oneFilledPickOfTwoIsEnough() throws Exception {
    var road = new ToolClient.PickSpec("road", List.of("test_piece"), 0, 1);
    var host = new ToolClient.PickSpec("host", List.of("test_piece"), 0, 1);
    try (var bench = added(picking(road, host))) {
      bench.edt(() -> bench.ui.panel.session().pick("host", List.of("road_b")));
      assertNull(refusal(bench, "tools.commit"));
      bench.click(FIRST);
      assertEquals(
          "The host pick holds road_b. Remove the points, or clear the pick.",
          refusal(bench, "tools.commit"));
    }
  }

  private static ToolClient.ToolInfo picking(ToolClient.PickSpec... picks) {
    return new ToolClient.ToolInfo(
        "fixture.test",
        "carry",
        List.of("test_carry"),
        List.of(),
        List.of(picks),
        List.of(),
        Optional.of(PATH));
  }

  /// What ends the engine session under a drawing and leaves its points.
  private enum Lost {
    SAVE_REFUSED,
    COMMIT_REFUSED,
    CONNECTION_CHANGED,
    WORKER_STOPPED
  }

  private static void lose(StationBench bench, Lost how) throws Exception {
    switch (how) {
      case SAVE_REFUSED -> {
        bench.refusal = "ends.ae is read-only.";
        bench.press(KeyEvent.VK_ENTER);
        bench.refusal = null;
      }
      case COMMIT_REFUSED -> {
        bench.worker.commitFailure = ServeError.of(-32603, "Internal error", Map.of());
        bench.press(KeyEvent.VK_ENTER);
        bench.worker.commitFailure = null;
      }
      case CONNECTION_CHANGED ->
          bench.edt(() -> bench.ui.panel.session().connectionChanged("The engine restarted."));
      case WORKER_STOPPED -> bench.edt(bench.worker::stop);
    }
  }

  private static long opened(StationBench bench) {
    return bench.worker.count("ae/tool/begin") + bench.worker.count("ae/tool/scratch");
  }

  @ParameterizedTest
  @EnumSource(Lost.class)
  void removingADrawingThatOutlivedItsSessionOpensTheToolAgain(Lost how) throws Exception {
    for (boolean existing : new boolean[] {false, true}) {
      try (var bench = bench()) {
        if (existing) bench.begin(ROUTE);
        else add(bench, ROUTE);
        bench.click(FIRST);
        bench.click(SECOND);
        lose(bench, how);
        assertEquals(List.of(FIRST, SECOND), onEdt(() -> bench.ui.panel.session().drawing()));
        assertNull(refusal(bench, "tools.commit"));
        int sent = bench.worker.gestures.size();
        long commits = bench.commits();

        bench.press(KeyEvent.VK_BACK_SPACE, KeyEvent.VK_BACK_SPACE);
        assertEquals(2, opened(bench));
        assertNull(refusal(bench, "tools.pick"));
        assertEquals(existing ? null : EITHER, refusal(bench, "tools.commit"));
        if (!existing) pick(bench, "road_a", Finish.BUTTON);
        finish(bench, Finish.BUTTON);
        assertEquals(sent, bench.worker.gestures.size());
        assertEquals(commits + 1, bench.commits());
        assertNull(onEdt(() -> bench.ui.panel.session().tool()));
      }
    }
  }

  @Test
  void aToolThatCantBeOpenedAgainSaysSoAndWaitsForARetry() throws Exception {
    try (var bench = bench()) {
      bench.begin(ROUTE);
      bench.click(FIRST);
      lose(bench, Lost.CONNECTION_CHANGED);
      bench.worker.openFailure = ServeError.of(-32603, "Internal error", Map.of());
      bench.press(KeyEvent.VK_BACK_SPACE);
      assertEquals(ENDED + "Retry the drawing tool first.", refusal(bench, "tools.commit"));
      assertEquals(ENDED + "Retry the drawing tool first.", refusal(bench, "tools.pick"));
      assertTrue(bench.said().contains("Studio couldn’t reopen the tool."), bench.said());
      bench.press(KeyEvent.VK_ENTER);
      assertEquals(Phase.IDLE, bench.phase());
      assertNull(refusal(bench, "tools.cancel"));
      assertEquals(0, bench.commits());

      bench.worker.openFailure = null;
      bench.edt(() -> bench.ui.run("tools.retry-drawing"));
      assertNull(refusal(bench, "tools.commit"));
      finish(bench, Finish.BUTTON);
      assertEquals(1, bench.commits());
    }
  }

  @Test
  void aToolOverAClosedFileSaysHowToGoOn() throws Exception {
    try (var bench = added(ROUTE)) {
      bench.click(FIRST);
      lose(bench, Lost.CONNECTION_CHANGED);
      bench.text = null;
      bench.press(KeyEvent.VK_BACK_SPACE);
      assertEquals(ENDED + "Cancel and start the tool again.", refusal(bench, "tools.commit"));
      assertEquals(ENDED + "Cancel and start the tool again.", refusal(bench, "tools.pick"));
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = Lost.class,
      names = {"CONNECTION_CHANGED", "WORKER_STOPPED"})
  void aPickLostWithItsSessionIsSaidToBeGone(Lost how) throws Exception {
    var gone = "The road pick wasn’t kept.";
    for (boolean retried : new boolean[] {false, true}) {
      try (var bench = added(ROUTE)) {
        bench.worker.unlined.add("span");
        pick(bench, "road_a", Finish.BUTTON);
        bench.click(FIRST);
        bench.click(SECOND);
        lose(bench, how);
        assertTrue(message(bench).endsWith(" " + gone), message(bench));
        if (retried) bench.edt(() -> bench.ui.run("tools.retry-drawing"));
        else bench.press(KeyEvent.VK_BACK_SPACE, KeyEvent.VK_BACK_SPACE);
        assertEquals(gone, message(bench));
        if (retried) assertNull(refusal(bench, "tools.commit"));
        else assertEquals(EITHER, refusal(bench, "tools.commit"));
      }
    }
  }

  @Test
  void aLostPickIsMentionedOnlyForTheSessionItWentWith() throws Exception {
    for (boolean cancelled : new boolean[] {false, true}) {
      try (var bench = added(ROUTE)) {
        bench.worker.unlined.add("span");
        pick(bench, "road_a", Finish.BUTTON);
        bench.click(FIRST);
        lose(bench, Lost.WORKER_STOPPED);
        if (cancelled) {
          bench.edt(() -> bench.ui.panel.session().cancel());
          add(bench, ROUTE);
          bench.click(FIRST);
        } else bench.edt(() -> bench.ui.run("tools.retry-drawing"));
        lose(bench, Lost.WORKER_STOPPED);
        assertEquals("The drawing tool stopped. Your draft hasn’t been saved.", message(bench));
      }
    }
  }

  @Test
  void aToolBeingOpenedAgainAsksToBeWaitedFor() throws Exception {
    try (var bench = bench()) {
      bench.begin(ROUTE);
      bench.click(FIRST);
      lose(bench, Lost.CONNECTION_CHANGED);
      bench.worker.holdOpen = true;
      bench.press(KeyEvent.VK_BACK_SPACE);
      var wait = "Wait for the tool operation to finish.";
      assertEquals(wait, refusal(bench, "tools.commit"));
      assertEquals(wait, refusal(bench, "tools.pick"));
    }
  }

  /// The new session has had no pick, so the element is as it was opened again.
  @Test
  void anExistingElementIsAsItWasOnceItsDrawingIsRetriedAndRemoved() throws Exception {
    try (var bench = bench()) {
      bench.worker.unlined.add("span");
      bench.begin(ROUTE);
      bench.worker.pickFailure = ServeError.of(-32803, "Response too large", Map.of());
      bench.edt(() -> bench.ui.panel.session().pick("road", List.of("road_a")));
      bench.worker.pickFailure = null;
      bench.click(FIRST);
      lose(bench, Lost.CONNECTION_CHANGED);
      bench.edt(() -> bench.ui.run("tools.retry-drawing"));
      bench.press(KeyEvent.VK_BACK_SPACE);
      assertEquals(1, bench.worker.count("ae/tool/begin") - 1);
      assertNull(refusal(bench, "tools.commit"));
    }
  }

  /// The tool may hold a drawing whose answer was too large to send.
  @Test
  void aRemovedDrawingWithNoAnswerIsNotFinished() throws Exception {
    for (boolean existing : new boolean[] {false, true}) {
      try (var bench = bench()) {
        if (existing) bench.begin(ROUTE);
        else add(bench, ROUTE);
        bench.worker.gestureFailure = ServeError.of(-32803, "Response too large", Map.of());
        bench.click(FIRST);
        bench.click(SECOND);
        bench.press(KeyEvent.VK_ENTER);
        assertEquals(1, opened(bench));
        bench.press(KeyEvent.VK_BACK_SPACE, KeyEvent.VK_BACK_SPACE);
        assertEquals(2, opened(bench));
        assertEquals(1, bench.worker.count("ae/tool/cancel"));
        assertEquals(existing ? null : EITHER, refusal(bench, "tools.commit"));
      }
    }
  }

  @Test
  void typingWhileHoveringRemovesTheTentativePointFromTheCanvasAndDraft() throws Exception {
    try (var bench = added(LineWorker.twoForms(new ToolClient.Sequence(2, 16, false, true)))) {
      bench.click(FIRST);
      bench.move(SECOND);
      assertEquals(SECOND, onEdt(() -> bench.ui.panel.session().tentativePoint()));
      type(bench, "4 7 0");
      assertNull(onEdt(() -> bench.ui.panel.session().tentativePoint()));
      assertEquals(
          List.of(FIRST, new Point(4, 7, 0)), onEdt(() -> bench.ui.panel.session().drawing()));
    }
  }

  @Test
  void typedRemovalOfTheLastPointReopensAfterAnUnansweredGesture() throws Exception {
    var tool = LineWorker.twoForms(new ToolClient.Sequence(2, 16, false, true), "span");
    for (boolean existing : new boolean[] {false, true}) {
      try (var bench = bench()) {
        if (existing) bench.begin(tool);
        else add(bench, tool);
        bench.worker.gestureFailure = ServeError.of(-32803, "Response too large", Map.of());
        bench.click(FIRST);
        bench.click(SECOND);
        bench.press(KeyEvent.VK_ENTER);
        type(bench, "remove 1");
        assertEquals(1, opened(bench));
        bench.edt(() -> {
          var session = bench.ui.panel.session();
          session.onChange(() -> {
            if (session.drawing().isEmpty()
                && !session.busy()
                && bench.worker.count("ae/tool/cancel") == 0) session.commit();
          });
        });
        type(bench, "remove 1");
        assertEquals(2, opened(bench));
        assertEquals(1, bench.worker.count("ae/tool/cancel"));
        assertEquals(existing ? null : EITHER, refusal(bench, "tools.commit"));
        assertEquals(0, bench.commits());
      }
    }
  }

  @Test
  void aCommitWithAnAnswerTooLargeToSendSaysThatNothingWasSaved() throws Exception {
    for (var tool : List.of(ROUTE, LineWorker.drawn(PATH))) {
      try (var bench = bench()) {
        bench.begin(tool);
        bench.worker.commitFailure = ServeError.of(-32803, "Response too large", Map.of());
        bench.click(FIRST);
        bench.click(SECOND);
        bench.press(KeyEvent.VK_ENTER);
        assertEquals(1, bench.worker.count("ae/tool/commit"));
        assertEquals(
            "The drawing wasn’t saved. Check the draft before finishing again.", error(bench));
      }
    }
  }

  @Test
  void aToolWithNothingToPickIsNotOpenedAgain() throws Exception {
    try (var bench = bench()) {
      bench.begin(LineWorker.drawn(PATH));
      bench.click(FIRST);
      bench.click(SECOND);
      lose(bench, Lost.SAVE_REFUSED);
      bench.press(KeyEvent.VK_BACK_SPACE, KeyEvent.VK_BACK_SPACE);
      assertEquals(1, opened(bench));
      assertEquals(POINTS, refusal(bench, "tools.commit"));
    }
  }

  @Test
  void anErrorOnADrawingOutlastsALaterRequest() throws Exception {
    var unsaved = "The drawing wasn’t saved. Check the draft before finishing again.";
    try (var bench = added(ROUTE)) {
      bench.worker.gestureFailure = ServeError.of(-32603, "Internal error", Map.of());
      bench.click(FIRST);
      bench.click(SECOND);
      bench.press(KeyEvent.VK_ENTER);
      assertEquals(unsaved, error(bench));
      bench.type("span", "1", "2");
      assertEquals(unsaved, error(bench));
    }
    // With nothing to pick, an error stays with nothing drawn as well.
    try (var bench = added(LineWorker.drawn(PATH, "span"))) {
      bench.worker.rangeFailure = ServeError.of(-32603, "Internal error", Map.of());
      bench.type("span", "1", "2");
      var refused = error(bench);
      assertNotNull(refused);
      bench.worker.rangeFailure = null;
      bench.type("span", "1", "2");
      assertEquals(refused, error(bench));
    }
  }

  private static String error(StationBench bench) throws Exception {
    return onEdt(() -> bench.ui.panel.session().drawingError());
  }

  private static String message(StationBench bench) throws Exception {
    return onEdt(() -> bench.ui.panel.session().message());
  }

  @ParameterizedTest
  @EnumSource(
      value = ViewMode.class,
      names = {"SCENE", "PLAN"})
  void theSecondClickOfADoubleClickOnTheLastStationPlacesNoPoint(ViewMode mode) throws Exception {
    try (var bench = new StationBench(mode)) {
      bench.worker.lineAtBegin = true;
      bench.begin(ROUTE);
      bench.clickStation(101);
      var last = bench.pixel(StationBench.ROAD_A.get(4));
      bench.click(last, 1);
      bench.click(last, 2);
      assertEquals(List.of(List.of("101", "104")), bench.worker.spans);
      assertEquals(List.of(), onEdt(() -> bench.ui.panel.session().drawing()));
      assertNull(refusal(bench, "tools.commit"));
      // A later click is a point again, and so is the second click of a later double click.
      bench.click(FIRST);
      bench.click(bench.pixel(SECOND), 2);
      assertEquals(2, onEdt(() -> bench.ui.panel.session().drawing()).size());
    }
  }

  @Test
  void theStationStepsHaveTheViewToThemselves() throws Exception {
    try (var bench = added(ROUTE)) {
      pick(bench, "road_a", Finish.BUTTON);
      assertEquals(Phase.FROM, bench.phase());
      // A click that misses the line, a typed digit and the command all leave the path alone.
      bench.click(FIRST);
      typed(bench, '3');
      assertEquals(List.of(), onEdt(() -> bench.ui.panel.session().drawing()));
      assertEquals("Finish choosing the stations first.", refusal(bench, "tools.draw"));
      assertNull(onEdt(() -> coordinates(bench)));
      bench.press(KeyEvent.VK_RIGHT, KeyEvent.VK_ENTER);
      assertEquals(Phase.TO, bench.phase());
      assertEquals(0, bench.commits());
      bench.press(KeyEvent.VK_ESCAPE);
      assertEquals(Phase.FROM, bench.phase());
      // The first station walks back to the pick, which opens, and keeps the tool.
      bench.press(KeyEvent.VK_ESCAPE);
      assertNotNull(onEdt(() -> list(bench)));
      assertNotNull(onEdt(() -> bench.ui.panel.session().tool()));
    }
  }

  @Test
  void theOpenPickEditorHasTheViewToItself() throws Exception {
    try (var bench = added(ROUTE)) {
      bench.edt(() -> bench.ui.run("tools.pick"));
      // A cell the editor leaves in view. The click selects it for the list and places nothing.
      bench.click(StationBench.ROAD_A.get(1));
      assertEquals("road_a", onEdt(() -> bench.ui.view.sliceView().selected()));
      typed(bench, '3');
      assertEquals(List.of(), onEdt(() -> bench.ui.panel.session().drawing()));
      assertEquals("Finish picking elements first.", refusal(bench, "tools.draw"));
      bench.press(KeyEvent.VK_ESCAPE);
      assertNull(onEdt(() -> list(bench)));
      bench.click(FIRST);
      assertEquals(List.of(FIRST), onEdt(() -> bench.ui.panel.session().drawing()));
    }
  }

  @Test
  void aTypedPointLeftUnplacedDoesNotFollowIntoThePick() throws Exception {
    try (var bench = added(ROUTE)) {
      bench.worker.unlined.add("span");
      bench.edt(() -> {
        bench.ui.run("tools.draw");
        coordinates(bench).setText("1,4,");
      });
      pick(bench, "road_a", Finish.BUTTON);
      assertNull(onEdt(() -> coordinates(bench)));
      assertNull(refusal(bench, "tools.commit"));
    }
  }

  /// The command sends no request of its own, which would close the field.
  @Test
  void aTypedPointLeftUnplacedDoesNotFollowIntoTheStations() throws Exception {
    try (var bench = added(ROUTE)) {
      pick(bench, "road_a", Finish.BUTTON);
      // Back from From opens the pick, and Cancel leaves it, so no station is waited for.
      bench.press(KeyEvent.VK_ESCAPE, KeyEvent.VK_ESCAPE);
      assertEquals(Phase.IDLE, bench.phase());
      bench.edt(() -> {
        bench.ui.run("tools.draw");
        coordinates(bench).setText("1,4,");
      });
      bench.edt(() -> bench.ui.run("tools.stations"));
      assertEquals(Phase.FROM, bench.phase());
      assertNull(onEdt(() -> coordinates(bench)));
      assertNull(refusal(bench, "tools.commit"));
    }
  }

  @Test
  void aRefusedPickLeavesTheNeedForPoints() throws Exception {
    try (var bench = added(ROUTE)) {
      bench.worker.unlined.add("span");
      bench.worker.others.put("road_a", "water_body");
      pick(bench, "road_a", Finish.BUTTON);
      assertEquals(EITHER, refusal(bench, "tools.commit"));
      assertTrue(bench.said().contains("has the kind water_body"), bench.said());
      bench.edt(() -> bench.ui.run("tools.cancel"));
      pick(bench, "road_b", Finish.BUTTON);
      assertNull(refusal(bench, "tools.commit"));
      clearPick(bench);
      assertFalse(bench.said().contains("water_body"), bench.said());
    }
  }

  @Test
  void anExistingElementIsFinishedWithoutBeingDrawnAgain() throws Exception {
    try (var bench = bench()) {
      bench.begin(ROUTE);
      assertNull(refusal(bench, "tools.commit"));
      assertFalse(bench.said().contains("First point"), bench.said());
      bench.press(KeyEvent.VK_ENTER);
      assertEquals(1, bench.commits());
      assertEquals(List.of(), bench.worker.gestures);
    }
  }

  @Test
  void anExistingElementCanBeDrawnAgain() throws Exception {
    try (var bench = bench()) {
      bench.begin(ROUTE);
      bench.click(FIRST);
      assertEquals(POINTS, refusal(bench, "tools.commit"));
      bench.click(SECOND);
      bench.press(KeyEvent.VK_ENTER);
      assertEquals(1, bench.worker.gestures.size());
      assertEquals(1, bench.commits());
    }
  }

  @Test
  void anExistingElementOnARoadIsPointedAtAndFinished() throws Exception {
    try (var bench = bench()) {
      bench.worker.lineAtBegin = true;
      bench.begin(ROUTE);
      assertEquals(Phase.FROM, bench.phase());
      assertNull(refusal(bench, "tools.commit"));
      bench.edt(() -> bench.finish().doClick(0));
      assertEquals(1, bench.commits());
      assertEquals(List.of(), bench.worker.gestures);
    }
  }

  @Test
  void clearingThePickOfAnExistingElementLeavesItToFinish() throws Exception {
    try (var bench = bench()) {
      bench.worker.unlined.add("span");
      bench.begin(ROUTE);
      pick(bench, "road_a", Finish.BUTTON);
      assertNull(refusal(bench, "tools.commit"));
      clearPick(bench);
      assertNull(refusal(bench, "tools.commit"));
    }
  }

  @Test
  void aRefusedPickLeavesAnExistingElementAsItWasOpened() throws Exception {
    try (var bench = bench()) {
      bench.worker.others.put("road_a", "water_body");
      bench.begin(ROUTE);
      pick(bench, "road_a", Finish.BUTTON);
      assertNull(refusal(bench, "tools.commit"));
    }
  }

  /// The tool may have the selection when its answer is too large to send.
  @Test
  void anUnansweredPickAsksForPoints() throws Exception {
    try (var bench = bench()) {
      bench.worker.lineAtBegin = true;
      bench.begin(ROUTE);
      assertEquals(Phase.FROM, bench.phase());
      bench.worker.pickFailure = ServeError.of(-32803, "Response too large", Map.of());
      bench.edt(() -> bench.ui.panel.session().pick("road", List.of()));
      assertEquals(EITHER, refusal(bench, "tools.commit"));
      assertEquals(Phase.IDLE, bench.phase());
      bench.click(FIRST);
      assertEquals(List.of(FIRST), onEdt(() -> bench.ui.panel.session().drawing()));
      // The next answer lists the picks, so what the tool holds is known again.
      bench.press(KeyEvent.VK_BACK_SPACE);
      bench.worker.pickFailure = null;
      bench.edt(() -> bench.ui.panel.session().pick("road", List.of()));
      assertNull(refusal(bench, "tools.commit"));
    }
  }

  @Test
  void anElementAddedAfterAnExistingOneNeedsItsDrawing() throws Exception {
    try (var bench = bench()) {
      bench.begin(ROUTE);
      bench.edt(() -> bench.ui.panel.session().cancel());
      add(bench, ROUTE);
      assertEquals(EITHER, refusal(bench, "tools.commit"));
    }
  }

  @Test
  void aToolWithNothingToPickNeedsItsDrawingInEveryCase() throws Exception {
    var tool = LineWorker.drawn(PATH);
    for (boolean existing : new boolean[] {false, true}) {
      try (var bench = bench()) {
        if (existing) bench.begin(tool);
        else add(bench, tool);
        assertEquals(POINTS, refusal(bench, "tools.commit"));
        assertEquals(
            "This tool doesn’t ask you to select any elements.", refusal(bench, "tools.pick"));
        assertEquals(STARTED, refusal(bench, "tools.stations"));
        bench.edt(bench.ui.messages::clear);
        bench.press(KeyEvent.VK_BACK_SPACE);
        assertEquals(List.of("There is no earlier drawing step."), bench.ui.messages);
        bench.press(KeyEvent.VK_ENTER);
        assertEquals(0, bench.commits());
      }
    }
  }

  @Test
  void aSinglePointToolNamesOnePoint() throws Exception {
    try (var bench = added(LineWorker.twoForms(new ToolClient.Sequence(1, 4, false)))) {
      assertEquals("Place a point or pick an element first.", refusal(bench, "tools.commit"));
    }
  }

  @Test
  void aScratchBoxStillShowsWhyThereIsNothingToPick() throws Exception {
    var language = new ToolPanelHarness.CatalogLanguage();
    language.elements =
        List.of(
            new LanguageServer.Element("a", "test_piece", "sample.wind", "ends.ae", 0, 0, null));
    try (var bench = new StationBench(ViewMode.PLAN, language)) {
      bench.worker.pickFields =
          Map.of(
              "aspect", "sample.music:tunable",
              "explicitKinds", List.of(),
              "matches", List.of(Map.of("component", "sample.brass", "kind", "test_piece")));
      add(bench, LineWorker.twoForms(new ToolClient.Box()));
      assertEquals("Nothing in this design fits.", refusal(bench, "tools.pick"));
      assertEquals(POINTS, refusal(bench, "tools.commit"));
      assertTrue(bench.said().contains("Nothing in this design fits."), bench.said());
      assertTrue(bench.said().contains("First corner"), bench.said());
      assertFalse(bench.said().contains("sample.music:tunable"));
    }
  }

  @Test
  void aBoxToolIsFinishedByItsPick() throws Exception {
    try (var bench = added(LineWorker.twoForms(new ToolClient.Box()))) {
      assertEquals(EITHER, refusal(bench, "tools.commit"));
      pick(bench, "road_a", Finish.BUTTON);
      assertNull(refusal(bench, "tools.commit"));
      bench.press(KeyEvent.VK_ENTER);
      assertEquals(1, bench.commits());
      assertEquals(List.of(), bench.worker.gestures);
    }
  }

  @Test
  void stationsAreTypedWhenTheLinesAreUnknown() throws Exception {
    try (var bench = added(ROUTE)) {
      pick(bench, "road_a", Finish.BUTTON);
      bench.worker.rangeFailure = ServeError.of(-32803, "Response too large", Map.of());
      bench.press(KeyEvent.VK_RIGHT, KeyEvent.VK_ENTER, KeyEvent.VK_RIGHT, KeyEvent.VK_ENTER);
      assertEquals(Phase.NUMBERS, bench.phase());
      // A later pick sends no lines, so they are still unknown.
      bench.worker.omitLines = true;
      clearPick(bench);
      pick(bench, "road_b", Finish.BUTTON);
      assertEquals(Phase.NUMBERS, bench.phase());
      bench.press(KeyEvent.VK_ENTER);
      assertEquals(1, bench.commits());
      assertEquals(List.of(), bench.worker.gestures);
    }
  }

  private static boolean offersBack(StationBench bench) throws Exception {
    return onEdt(() ->
        StationBench.all(bench.ui.view, AbstractButton.class).stream()
            .anyMatch(button -> "Back".equals(button.getText()) && button.isVisible()));
  }

  private static void finish(StationBench bench, Finish how) throws Exception {
    switch (how) {
      case BUTTON -> bench.edt(() -> bench.finish().doClick(0));
      case KEY_ON_VIEW -> bench.press(KeyEvent.VK_ENTER);
      case KEY_IN_PROMPT -> bench.pressInPrompt(KeyEvent.VK_ENTER);
    }
  }

  /// Opens the pick, puts `road` in its list and previews it.
  private static void pick(StationBench bench, String road, Finish how) throws Exception {
    bench.edt(() -> {
      bench.ui.run("tools.pick");
      var model = (DefaultListModel<String>) list(bench).getModel();
      model.clear();
      model.addElement(road);
    });
    finish(bench, how);
  }

  /// Takes the element out of the pick and previews that.
  private static void clearPick(StationBench bench) throws Exception {
    bench.edt(() -> {
      bench.ui.run("tools.pick");
      bench.ui.run("tools.draw-remove");
    });
    bench.edt(() -> bench.ui.run("tools.pick"));
  }

  @SuppressWarnings("unchecked")
  private static JList<String> list(StationBench bench) {
    return StationBench.all(bench.ui.view, JList.class).stream()
        .filter(list ->
            javax.swing.SwingUtilities.getAncestorOfClass(DrawingPrompt.class, list) != null)
        .findFirst()
        .orElse(null);
  }

  /// The open coordinate field, or null.
  private static JTextField coordinates(StationBench bench) {
    return StationBench.all(bench.ui.view, ToolDrawingEditor.class).stream()
        .filter(field -> field.getParent().isVisible())
        .findFirst()
        .orElse(null);
  }

  private static void type(StationBench bench, String point) throws Exception {
    bench.edt(() -> {
      bench.ui.run("tools.draw");
      coordinates(bench).setText(point);
      bench.ui.run("tools.draw-add");
    });
  }

  private static void typed(StationBench bench, char character) throws Exception {
    var on = bench.canvas();
    bench.edt(() ->
        KeyboardFocusManager.getCurrentKeyboardFocusManager()
            .redispatchEvent(
                on,
                new KeyEvent(
                    on,
                    KeyEvent.KEY_TYPED,
                    System.currentTimeMillis(),
                    0,
                    KeyEvent.VK_UNDEFINED,
                    character)));
  }

  private static String refusal(StationBench bench, String command) throws Exception {
    return onEdt(() -> bench.ui.unavailableReason(command));
  }
}
