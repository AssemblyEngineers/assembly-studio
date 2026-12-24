package org.assemblyengine.studio.view3d;

import static org.assemblyengine.studio.tools.LineWorker.pump;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.geom.PathIterator;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.LineWorker;
import org.assemblyengine.studio.tools.StationGesture;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.workspace.SwingTestSignals;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class StationMarksTest {
  // Ten pixels a block, seen from above, so two cells of one column land on one pixel.
  private static final StationMarks.View ABOVE = (x, y, z) -> new double[] {x * 10, z * 10};

  private static ToolClient.RangeLine line(long start, Point... cells) {
    return new ToolClient.RangeLine("span", start, List.of(cells));
  }

  private static OptionalLong nearest(ToolClient.RangeLine line, double x, double y) {
    return StationMarks.nearest(line, ABOVE, x, y, 16);
  }

  @Test
  void theNearestCellSnapsAndTheLowerStationTakesATie() {
    var line =
        line(
            40,
            new Point(0, 3, 0),
            new Point(1, 3, 0),
            new Point(2, 3, 0),
            // The line turns back over itself one block higher.
            new Point(1, 4, 0));
    assertEquals(OptionalLong.of(42), nearest(line, 24, 5));
    assertEquals(OptionalLong.of(41), nearest(line, 15, 5), "two stations share a column");
    assertEquals(OptionalLong.of(40), nearest(line, 10, 5), "halfway between two cells");
    assertEquals(OptionalLong.of(40), nearest(line, -11, 5), "exactly the limit away");
    assertEquals(OptionalLong.empty(), nearest(line, -12, 5));
    assertEquals(OptionalLong.empty(), nearest(line, 25, 40));
    assertEquals(
        OptionalLong.empty(), StationMarks.nearest(line, (x, y, z) -> null, 5, 5, 16), "no view");
  }

  @Test
  void theLongestLineTheEngineSendsIsSearchedToItsEnd() {
    var cells = new ArrayList<Point>();
    for (int i = 0; i < 65_536; i++) cells.add(new Point(i, 0, 0));
    var line = new ToolClient.RangeLine("span", 0, cells);
    assertEquals(OptionalLong.of(65_535), nearest(line, 655_355, 5));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void theSpanMarksEveryCellOfTheWalkBetweenTheStationsAndNoOther(Theme theme) throws Exception {
    var walk = LineWorker.curve();
    var worker = new LineWorker(Map.of("road_a", walk));
    var session = new ToolSession[1];
    var stations = new StationGesture[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      session[0] = worker.session();
      stations[0] = new StationGesture(session[0], command -> true, () -> {});
      session[0].onChange(stations[0]::sync);
      session[0].begin(LineWorker.TOOL, LineWorker.target());
    });
    pump();
    SwingUtilities.invokeAndWait(() -> stations[0].choose("road_a"));
    pump();
    var image = new BufferedImage(520, 420, BufferedImage.TYPE_INT_ARGB);
    int size = 40;
    SwingUtilities.invokeAndWait(() -> {
      // The higher station first: the span runs between them either way.
      stations[0].pointAt(OptionalLong.of(108));
      stations[0].set();
      stations[0].pointAt(OptionalLong.of(103));
      var g = image.createGraphics();
      g.setColor(Color.WHITE);
      g.fillRect(0, 0, image.getWidth(), image.getHeight());
      StationMarks.View view = (x, y, z) -> new double[] {x * size, z * size};
      new StationMarks()
          .paint(
              g,
              stations[0],
              view,
              StationMarks.affine(view),
              new Rectangle(image.getWidth(), image.getHeight()));
      g.dispose();
      session[0].close();
    });
    var marked = new ArrayList<Long>();
    for (int i = 0; i < walk.size(); i++)
      if (filled(image, walk.get(i), size)) marked.add(LineWorker.START + i);
    assertEquals(List.of(103L, 104L, 105L, 106L, 107L, 108L), marked);
    // The cells inside the diagonal steps are not on the walk.
    for (var beside : List.of(new Point(7, 4, 2), new Point(6, 4, 3), new Point(8, 4, 3)))
      assertEquals(false, filled(image, beside, size), beside.toString());
  }

  private static final Rectangle SEEN = new Rectangle(0, 0, 200, 200);

  /// A straight walk east along z=0.
  private static List<Point> straight(int cells) {
    var walk = new ArrayList<Point>();
    for (int i = 0; i < cells; i++) walk.add(new Point(i, 4, 0));
    return walk;
  }

  /// A walk that turns at every cell, so that no two of its steps merge.
  private static List<Point> zigzag(int cells) {
    var walk = new ArrayList<Point>();
    for (int i = 0; i < cells; i++) walk.add(new Point(i, 4, i % 2));
    return walk;
  }

  private static List<String> segments(Shape shape) {
    var found = new ArrayList<String>();
    var at = new double[6];
    for (var path = shape.getPathIterator(null); !path.isDone(); path.next()) {
      int kind = path.currentSegment(at);
      found.add(
          (kind == PathIterator.SEG_MOVETO ? "move " : "line ") + (int) at[0] + "," + (int) at[1]);
    }
    return found;
  }

  private static <T> T themed(java.util.concurrent.Callable<T> work) throws Exception {
    return SwingTestSignals.onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      return work.call();
    });
  }

  @Test
  void aStraightRunIsOneSegment() throws Exception {
    var found =
        themed(() -> {
          var cells = new ArrayList<>(straight(500));
          cells.add(new Point(499, 4, 1));
          cells.add(new Point(499, 4, 2));
          var walk = new ToolClient.RangeLine("span", 0, cells);
          return segments(
              StationMarks.through(walk, ABOVE, 0, 501, new Rectangle(0, 0, 6000, 100)));
        });
    assertEquals(List.of("move 5,5", "line 4995,5", "line 4995,25"), found);
  }

  @Test
  void onlyWhatReachesTheClipIsDrawn() throws Exception {
    themed(() -> {
      var walk = new ToolClient.RangeLine("span", 0, zigzag(1000));
      var line = StationMarks.through(walk, ABOVE, 0, 999, SEEN).getBounds();
      assertTrue(line.width >= 200 && line.width < 260, () -> "line " + line);
      var squares =
          StationMarks.squares(walk, (x, y, z) -> new double[] {x * 10, z * 10}, 0, 999, SEEN)
              .getBounds();
      assertTrue(squares.width >= 190 && squares.width <= 220, () -> "squares " + squares);
      // Both ends far outside: the segment still crosses what is seen.
      var across = new ToolClient.RangeLine("span", 0, straight(1000));
      StationMarks.View panned = (x, y, z) -> new double[] {x * 10 - 5000, z * 10 + 100};
      assertEquals(2, segments(StationMarks.through(across, panned, 0, 999, SEEN)).size());
      return null;
    });
  }

  @Test
  void theLineIsNotJoinedAcrossWhatIsNotDrawn() throws Exception {
    themed(() -> {
      // Out along one row and back along another: the turn between them is out of sight.
      var cells = new ArrayList<>(straight(101));
      cells.add(new Point(100, 4, 1));
      for (int x = 100; x >= 0; x--) cells.add(new Point(x, 4, 2));
      var walk = new ToolClient.RangeLine("span", 0, cells);
      assertEquals(
          List.of("move 5,5", "line 1005,5", "move 1005,25", "line 5,25"),
          segments(StationMarks.through(walk, ABOVE, 0, cells.size() - 1, SEEN)));
      // A cell the view does not reach breaks the line there.
      StationMarks.View gap = (x, y, z) -> x > 3 && x < 4 ? null : new double[] {x * 10, z * 10};
      var across = new ToolClient.RangeLine("span", 0, zigzag(7));
      var found = segments(StationMarks.through(across, gap, 0, 6, SEEN));
      assertEquals(
          List.of("move 5,5", "line 15,15", "line 25,5", "move 45,5", "line 55,15", "line 65,5"),
          found);
      return null;
    });
  }

  /// A road picked in a gesture, with `walk` as its line, to paint.
  private static final class Picked implements AutoCloseable {
    final LineWorker worker;
    private ToolSession session;
    StationGesture stations;

    Picked(List<Point> walk, long start) throws Exception {
      worker = new LineWorker(Map.of("road_a", walk));
      worker.start = start;
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        session = worker.session();
        stations = new StationGesture(session, command -> true, () -> {});
        session.onChange(stations::sync);
        session.begin(LineWorker.TOOL, LineWorker.target());
      });
      pump();
      SwingUtilities.invokeAndWait(() -> stations.choose("road_a"));
      pump();
    }

    void set(long station) {
      stations.pointAt(OptionalLong.of(station));
      stations.set();
    }

    @Override
    public void close() {
      SwingUtilities.invokeLater(session::close);
    }
  }

  private static void paint(
      StationMarks marks, Picked picked, StationMarks.View view, Object key, Rectangle clip) {
    var g = new BufferedImage(200, 200, BufferedImage.TYPE_INT_ARGB).createGraphics();
    marks.paint(g, picked.stations, view, key, clip);
    g.dispose();
  }

  @Test
  void theWalkAndTheSpanAreBuiltOnceForEachLineSpanAndView() throws Exception {
    try (var picked = new Picked(straight(1000), 100)) {
      var calls = new int[1];
      StationMarks.View view =
          (x, y, z) -> {
            calls[0]++;
            return new double[] {x * 10, z * 10};
          };
      var marks = new StationMarks();
      var clip = new Rectangle(0, 0, 20_000, 100);
      SwingUtilities.invokeAndWait(() -> {
        picked.set(100);
        picked.stations.pointAt(OptionalLong.of(1099));
        paint(marks, picked, view, "first", clip);
        assertTrue(calls[0] > 4000, "built " + calls[0]);
        calls[0] = 0;
        paint(marks, picked, view, "first", clip);
        assertTrue(calls[0] <= 2, "only the two ends, not " + calls[0]);
        calls[0] = 0;
        // Another station builds the span again, and the walk not at all.
        picked.stations.pointAt(OptionalLong.of(109));
        paint(marks, picked, view, "first", clip);
        assertTrue(calls[0] > 10 && calls[0] < 200, "the span of ten, not " + calls[0]);
        calls[0] = 0;
        paint(marks, picked, view, "second", clip);
        assertTrue(calls[0] > 1000, "another view, built " + calls[0]);
        calls[0] = 0;
        paint(marks, picked, view, "second", new Rectangle(0, 0, 10_000, 100));
        assertTrue(calls[0] > 1000, "another clip, built " + calls[0]);
        calls[0] = 0;
        picked.worker.changeLine(straight(900));
      });
      pump();
      SwingUtilities.invokeAndWait(() -> {
        calls[0] = 0;
        paint(marks, picked, view, "second", new Rectangle(0, 0, 10_000, 100));
        assertTrue(calls[0] > 900, "another line, built " + calls[0]);
      });
    }
  }

  @Test
  void aLineThatEndsAtTheLargestNumberIsPainted() throws Exception {
    try (var picked = new Picked(straight(10), Long.MAX_VALUE - 9)) {
      var image = new BufferedImage(200, 100, BufferedImage.TYPE_INT_ARGB);
      SwingUtilities.invokeAndWait(() -> {
        picked.set(Long.MAX_VALUE - 3);
        picked.stations.pointAt(OptionalLong.of(Long.MAX_VALUE));
        picked.stations.nudge(1);
        assertEquals(OptionalLong.of(Long.MAX_VALUE), picked.stations.at());
        var g = image.createGraphics();
        new StationMarks().paint(g, picked.stations, ABOVE, "view", new Rectangle(0, 0, 200, 100));
        g.dispose();
      });
      assertNotEquals(0, image.getRGB(92, 2), "the last cell is marked");
    }
  }

  @Test
  void theEndsAreDrawnWithTheirStationsBesideThem() throws Exception {
    try (var picked = new Picked(straight(6), 100)) {
      var image = new BufferedImage(700, 100, BufferedImage.TYPE_INT_ARGB);
      StationMarks.View view = (x, y, z) -> new double[] {x * 100, z * 100};
      var colors = new Color[3];
      SwingUtilities.invokeAndWait(() -> {
        picked.set(101);
        picked.stations.pointAt(OptionalLong.of(104));
        var g = image.createGraphics();
        g.setColor(Color.MAGENTA);
        g.fillRect(0, 0, 700, 100);
        new StationMarks().paint(g, picked.stations, view, "view", new Rectangle(0, 0, 700, 100));
        g.dispose();
        colors[0] = StudioTheme.color("cad-selection");
        colors[1] = StudioTheme.color("cad-snap");
        colors[2] = StudioTheme.color("surface-raised");
      });
      int gap = StudioTheme.px("space-4");
      assertEquals(colors[0].getRGB(), image.getRGB(150, 50), "the grip of From");
      assertEquals(colors[1].getRGB(), image.getRGB(450, 50), "the grip under the pointer");
      for (int x : new int[] {150, 450})
        assertEquals(colors[2].getRGB(), image.getRGB(x + gap + 2, 50 - gap - 3), "label at " + x);
      // The label says which station it is, so the two boxes are not the same picture.
      var from = image.getRGB(150 + gap, 26, 40, 20, null, 0, 40);
      var at = image.getRGB(450 + gap, 26, 40, 20, null, 0, 40);
      assertFalse(java.util.Arrays.equals(from, at));
    }
  }

  // Low and left in the cell, clear of the line through the centers and of the station labels.
  private static boolean filled(BufferedImage image, Point cell, int size) {
    return image.getRGB((int) cell.x() * size + size / 5, (int) cell.z() * size + size * 4 / 5)
        != Color.WHITE.getRGB();
  }
}
