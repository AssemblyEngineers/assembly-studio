package org.assemblyengine.studio.workspace.drawing;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.tools.LineWorker;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// A box tool finished while its length measurement reads the pointer, which is still over the
/// view.
class BoxFinishTest {
  private static final ToolClient.ToolInfo BOX = LineWorker.drawn(new ToolClient.Box());
  private static final Point CORNER = new Point(1, 4, 6);
  private static final Point ACROSS = new Point(4, 4, 6);
  private static final String UNSAVED =
      "The drawing wasn’t saved. Check the draft before finishing again.";

  private enum Finish {
    COMMAND,
    SAVE_BUTTON
  }

  private enum Failure {
    DRAWING,
    COMMIT,
    EDITOR
  }

  /// A first corner, an accepted width and the length step, with the pointer left where it is. In
  /// 3D the pointer gives the width and Tab takes it, and in Top an arrow key and Return do.
  private static StationBench atLength(ViewMode mode) throws Exception {
    var bench = new StationBench(mode);
    bench.begin(BOX);
    bench.click(CORNER);
    if (mode == ViewMode.SCENE) {
      bench.move(ACROSS);
      bench.press(KeyEvent.VK_TAB);
    } else {
      bench.press(KeyEvent.VK_RIGHT, KeyEvent.VK_ENTER);
    }
    assertEquals(2, drawing(bench).size());
    assertLength(bench);
    return bench;
  }

  @ParameterizedTest
  @CsvSource({"SCENE, COMMAND", "SCENE, SAVE_BUTTON", "PLAN, COMMAND", "PLAN, SAVE_BUTTON"})
  void finishSendsTheBoxOnScreen(ViewMode mode, Finish how) throws Exception {
    try (var bench = atLength(mode)) {
      var shown = drawing(bench);
      finish(bench, how);
      assertEquals(List.of(gesture(shown)), bench.worker.gestures);
      assertEquals(1, bench.commits());
    }
  }

  /// The arrow asks for a top below the bottom, which the length step doesn't set.
  @ParameterizedTest
  @CsvSource({"SCENE", "PLAN"})
  void aHeightRefusedAtTheLengthStepLeavesTheBoxToFinish(ViewMode mode) throws Exception {
    try (var bench = atLength(mode)) {
      for (int i = 0; i < 20; i++) bench.press(KeyEvent.VK_DOWN);
      finishesAsShown(bench);
    }
  }

  @Test
  void aPointerThatPassesBelowTheBoxLeavesItToFinish() throws Exception {
    try (var bench = atLength(ViewMode.SCENE)) {
      int[] at = bench.pixel(ACROSS);
      var view = bench.canvas();
      for (int down = 0; down <= 200; down += 20) {
        var moved =
            new MouseEvent(view, MouseEvent.MOUSE_MOVED, 0, 0, at[0], at[1] + down, 0, false);
        bench.edt(() -> view.dispatchEvent(moved));
      }
      finishesAsShown(bench);
    }
  }

  private static void finishesAsShown(StationBench bench) throws Exception {
    assertLength(bench);
    var shown = drawing(bench);
    finish(bench, Finish.COMMAND);
    assertEquals(List.of(gesture(shown)), bench.worker.gestures);
    assertEquals(1, bench.commits());
  }

  /// The session is opened again for the new text before the box is sent.
  @ParameterizedTest
  @CsvSource({"SCENE", "PLAN"})
  void finishAfterTheDesignChangedSendsTheBoxOnScreen(ViewMode mode) throws Exception {
    try (var bench = atLength(mode)) {
      var shown = drawing(bench);
      bench.text = "edited";
      finish(bench, Finish.COMMAND);
      assertEquals(2, bench.worker.count("ae/tool/begin"));
      assertEquals(List.of(gesture(shown)), bench.worker.gestures);
      assertEquals(1, bench.commits());
    }
  }

  @ParameterizedTest
  @CsvSource({
    "SCENE, DRAWING",
    "SCENE, COMMIT",
    "SCENE, EDITOR",
    "PLAN, DRAWING",
    "PLAN, COMMIT",
    "PLAN, EDITOR"
  })
  void aSaveThatFailsLeavesTheBoxToFinishAgain(ViewMode mode, Failure failure) throws Exception {
    try (var bench = atLength(mode)) {
      var shown = drawing(bench);
      var length = measured(bench);
      var refused = fail(bench, failure);
      finish(bench, Finish.COMMAND);
      assertEquals(shown, drawing(bench));
      assertEquals(length, measured(bench));
      assertLength(bench);
      assertEquals(refused, onEdt(() -> bench.ui.panel.session().drawingError()));
      assertTrue(bench.said().contains(refused), bench.said());

      bench.worker.gestureFailure = null;
      bench.worker.commitFailure = null;
      bench.refusal = null;
      bench.worker.gestures.clear();
      finish(bench, Finish.SAVE_BUTTON);
      assertEquals(List.of(gesture(shown)), bench.worker.gestures);
    }
  }

  /// Makes the next save fail and returns what Studio says of it.
  private static String fail(StationBench bench, Failure failure) {
    var error = ServeError.of(-32603, "Internal error", Map.of());
    switch (failure) {
      case DRAWING -> bench.worker.gestureFailure = error;
      case COMMIT -> bench.worker.commitFailure = error;
      case EDITOR -> bench.refusal = "The editor refused the edit.";
    }
    return failure == Failure.EDITOR ? bench.refusal : UNSAVED;
  }

  private static void finish(StationBench bench, Finish how) throws Exception {
    switch (how) {
      case COMMAND -> bench.edt(() -> bench.ui.run("tools.commit"));
      case SAVE_BUTTON -> bench.pressInPrompt(KeyEvent.VK_ENTER);
    }
  }

  private static List<Point> drawing(StationBench bench) throws Exception {
    return onEdt(() -> List.copyOf(bench.ui.panel.session().drawing()));
  }

  private static String measured(StationBench bench) throws Exception {
    return onEdt(() -> bench.ui.panel.layer().measurementDisplayValue());
  }

  private static void assertLength(StationBench bench) throws Exception {
    var said = bench.said();
    assertTrue(said.lines().anyMatch("Length"::equals), said);
  }

  /// A box is sent as its lowest and highest corners.
  private static Map<String, Object> gesture(List<Point> corners) {
    var a = corners.getFirst();
    var b = corners.getLast();
    var low = new Point(Math.min(a.x(), b.x()), Math.min(a.y(), b.y()), Math.min(a.z(), b.z()));
    var high = new Point(Math.max(a.x(), b.x()), Math.max(a.y(), b.y()), Math.max(a.z(), b.z()));
    return Map.of("type", "box", "first", low.toJson(), "second", high.toJson());
  }
}
