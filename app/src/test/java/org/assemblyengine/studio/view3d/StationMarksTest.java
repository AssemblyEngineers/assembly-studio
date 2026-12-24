package org.assemblyengine.studio.view3d;

import static org.assemblyengine.studio.tools.LineWorker.pump;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.Color;
import java.awt.Rectangle;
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
      StationMarks.paint(
          g,
          stations[0],
          (x, y, z) -> new double[] {x * size, z * size},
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

  // Low and left in the cell, clear of the line through the centers and of the station labels.
  private static boolean filled(BufferedImage image, Point cell, int size) {
    return image.getRGB((int) cell.x() * size + size / 5, (int) cell.z() * size + size * 4 / 5)
        != Color.WHITE.getRGB();
  }
}
