package org.assemblyengine.studio.tools;

import static org.assemblyengine.studio.tools.LineWorker.pump;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ToolClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// A listener that answers a change by asking the session for something it refuses.
class ListenerRequestTest {
  private static final ToolClient.ToolInfo BOX = LineWorker.drawn(new ToolClient.Box());
  private static final Point FIRST = new Point(1, 4, 6);
  private static final Point SECOND = new Point(3, 4, 8);

  /// Requests that are refused while a box with both corners and its height waits to be finished.
  private enum Refused {
    ZERO_SIZE(s -> s.setBoxDimensions(0, 0)),
    THIRD_CORNER(s -> s.addCell(SECOND)),
    UNKNOWN_PICK(s -> s.pick("road", List.of())),
    UNKNOWN_RANGE(s -> s.range("span", "1", "2")),
    MISSING_POINT(s -> s.move("end", 0, SECOND)),
    SECOND_TOOL(s -> s.begin(BOX, LineWorker.target())),
    VIEW_REPORT(s -> s.drawingError("Only loaded ground can be picked."));

    private final Consumer<ToolSession> ask;

    Refused(Consumer<ToolSession> ask) {
      this.ask = ask;
    }
  }

  private final LineWorker worker = new LineWorker(Map.of("road_a", LineWorker.curve()));
  private ToolSession session;

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(() -> session.close());
  }

  private void drawBox() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      session = worker.session();
      worker.offer(BOX);
      session.begin(BOX, LineWorker.target());
    });
    pump();
    SwingUtilities.invokeAndWait(() -> {
      session.addCell(FIRST);
      session.oppositeCorner(SECOND);
      session.setHeight(10, true);
    });
  }

  @Test
  void aListenerThatResizesTheBoxDoesNotStopFinish() throws Exception {
    drawBox();
    SwingUtilities.invokeAndWait(() -> {
      session.onChange(() -> session.setBoxDimensions(3, 3));
      session.commit();
    });
    pump();
    assertEquals(1, worker.gestures.size());
    assertEquals(1, worker.count("ae/tool/commit"));
  }

  @Test
  void twoRefusalsInOneListenerDoNotTakeTurns() throws Exception {
    drawBox();
    SwingUtilities.invokeAndWait(() -> {
      session.onChange(() -> {
        session.cancelJob();
        session.setBoxDimensions(3, 3);
      });
      session.commit();
    });
    pump();
    assertEquals(1, worker.gestures.size());
  }

  /// The person's own request is answered once, and the listener that repeats it is not.
  @ParameterizedTest
  @EnumSource(Refused.class)
  void aRefusalIsNotToldToTheListenerThatRepeatsIt(Refused refused) throws Exception {
    drawBox();
    var told = new int[1];
    SwingUtilities.invokeAndWait(() -> {
      session.onChange(() -> {
        told[0]++;
        refused.ask.accept(session);
      });
      refused.ask.accept(session);
    });
    assertEquals(1, told[0]);
  }

  /// A listener's request that is taken still reaches every listener, and its refused one leaves
  /// nothing said.
  @Test
  void aListenersChangeIsToldAndItsRefusalIsNot() throws Exception {
    drawBox();
    var seen = new ArrayList<Point>();
    var asked = new boolean[1];
    SwingUtilities.invokeAndWait(() -> {
      session.onChange(() -> seen.add(session.drawing().getLast()));
      session.onChange(() -> {
        if (asked[0]) return;
        asked[0] = true;
        session.setBoxDimensions(5, 5);
        session.setBoxDimensions(0, 0);
      });
      session.drawingError("A report.");
    });
    assertEquals(new Point(5, 10, 10), seen.get(1));
    SwingUtilities.invokeAndWait(() -> assertNull(session.drawingError()));
  }
}
