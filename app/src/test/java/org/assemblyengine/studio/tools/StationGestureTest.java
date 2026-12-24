package org.assemblyengine.studio.tools;

import static org.assemblyengine.studio.tools.LineWorker.pump;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.tools.StationGesture.Phase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class StationGestureTest {
  private final LineWorker worker = new LineWorker(Map.of("road_a", LineWorker.curve()));
  private ToolSession session;
  private StationGesture stations;

  @BeforeEach
  void open() throws Exception {
    edt(() -> {
      session = worker.session();
      stations = new StationGesture(session, command -> true, () -> {});
      session.onChange(stations::sync);
      session.begin(LineWorker.TOOL, LineWorker.target());
    });
    pump();
  }

  @AfterEach
  void close() throws Exception {
    edt(session::close);
  }

  private static void edt(Runnable work) throws Exception {
    SwingUtilities.invokeAndWait(work);
  }

  private static <T> T ask(Callable<T> work) throws Exception {
    var task = new FutureTask<>(work);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }

  private Phase phase() throws Exception {
    return ask(stations::phase);
  }

  private void pickRoad() throws Exception {
    edt(() -> stations.choose("road_a"));
    pump();
  }

  private void station(long at) throws Exception {
    edt(() -> {
      stations.pointAt(OptionalLong.of(at));
      stations.set();
    });
    pump();
  }

  @Test
  void theElementThenTwoStationsSendTheLowerFirstAndFinishTheTool() throws Exception {
    assertEquals(Phase.ELEMENT, phase());
    pickRoad();
    assertEquals(Phase.FROM, phase());
    station(104);
    assertEquals(Phase.TO, phase());
    assertEquals(List.of(), worker.spans, "From alone is not sent");
    station(101);
    assertEquals(List.of(List.of("101", "104")), worker.spans);
    assertEquals(1, worker.count("ae/tool/commit"));
    assertEquals(1, ask(worker.applied::size), "the edit is saved");
    assertEquals(Phase.IDLE, phase());
  }

  @Test
  void aRefusedSpanKeepsFromAndAsksForToAgain() throws Exception {
    pickRoad();
    worker.rangeFailure = ServeError.of(-32602, "Input refused", Map.of("range", "span"));
    station(104);
    station(106);
    assertEquals(List.of(List.of("104", "106")), worker.spans);
    assertEquals(Phase.TO, phase());
    assertEquals(OptionalLong.of(104), ask(stations::from));
    assertEquals(OptionalLong.empty(), ask(stations::to));
    assertEquals(0, worker.count("ae/tool/commit"));
    assertTrue(ask(() -> session.notice() != null));
  }

  @Test
  void nothingMoreIsChosenWhileTheToolHasTheSpan() throws Exception {
    pickRoad();
    worker.holdRanges = true;
    station(102);
    station(108);
    assertEquals(Phase.SENDING, phase());
    station(110);
    edt(() -> stations.nudge(1));
    assertEquals(1, worker.spans.size());
    assertEquals(OptionalLong.of(108), ask(stations::to));
    edt(worker::release);
    pump();
    assertEquals(1, worker.count("ae/tool/commit"));
  }

  @Test
  void backGoesFromToToFromAndThenToThePick() throws Exception {
    pickRoad();
    station(103);
    assertFalse(ask(stations::back));
    assertEquals(Phase.FROM, phase());
    assertEquals(OptionalLong.empty(), ask(stations::from));
    assertFalse(ask(stations::back), "the view asks for the element again");
    assertEquals(Phase.ELEMENT, phase());
    // The line has not changed, so it does not start the stations again by itself.
    edt(stations::sync);
    assertEquals(Phase.ELEMENT, phase());
    pickRoad();
    assertEquals(Phase.FROM, phase(), "the same element again");
  }

  @Test
  void aChangedLineKeepsAStationOnlyWhileItStillHasIt() throws Exception {
    pickRoad();
    station(108);
    edt(() -> worker.changeLine(LineWorker.curve().subList(0, 10)));
    assertEquals(Phase.TO, phase(), "station 108 is still on a line of ten");
    assertEquals(OptionalLong.of(108), ask(stations::from));
    edt(() -> worker.changeLine(LineWorker.curve().subList(0, 8)));
    assertEquals(Phase.FROM, phase(), "a line of eight ends at station 107");
    assertEquals(OptionalLong.empty(), ask(stations::from));
    assertEquals(OptionalLong.empty(), ask(stations::at));
    edt(() -> worker.changeLine(null));
    assertEquals(Phase.IDLE, phase());
  }

  @Test
  void theArrowsMoveOneStationAndStopAtTheEnds() throws Exception {
    pickRoad();
    edt(() -> stations.nudge(1));
    assertEquals(OptionalLong.of(100), ask(stations::at), "the first press shows the start");
    edt(() -> stations.nudge(-1));
    assertEquals(OptionalLong.of(100), ask(stations::at));
    edt(() -> stations.nudge(1));
    assertEquals(OptionalLong.of(101), ask(stations::at));
    for (int press = 0; press < 30; press++) edt(() -> stations.nudge(1));
    assertEquals(OptionalLong.of(112), ask(stations::at));
  }

  @Test
  void anAnswerTooLargeForgetsTheLinesAndOffersTheNumbers() throws Exception {
    pickRoad();
    worker.rangeFailure = ServeError.of(-32803, "Response too large", Map.of("limit", 1L));
    station(101);
    station(105);
    assertEquals(Phase.NUMBERS, phase());
    assertEquals(List.of(), ask(session::rangeLines));
    assertEquals("tools.range", ask(() -> session.notice().actionId()));
    assertEquals(0, worker.count("ae/tool/commit"));
  }

  @Test
  void theCurveHasNoGaps() {
    Point previous = null;
    for (var cell : LineWorker.curve()) {
      if (previous != null) {
        assertFalse(cell.equals(previous));
        assertTrue(Math.abs(cell.x() - previous.x()) <= 1);
        assertTrue(Math.abs(cell.z() - previous.z()) <= 1);
      }
      previous = cell;
    }
  }
}
