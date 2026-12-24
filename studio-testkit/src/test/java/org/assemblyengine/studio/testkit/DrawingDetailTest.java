package org.assemblyengine.studio.testkit;

import static org.assemblyengine.studio.testkit.DrawnContributions.at;
import static org.assemblyengine.studio.testkit.DrawnContributions.line;
import static org.assemblyengine.studio.testkit.DrawnContributions.overlay;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.IntPredicate;
import javax.imageio.ImageIO;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Viewport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// What each painter draws, checked in the dark image's pixels. The images stay under
/// `build/screenshots/detail` to be looked at.
class DrawingDetailTest {
  private static final Path SHOTS =
      Path.of(System.getProperty("studio.root"), "studio-testkit/build/screenshots/detail");

  private static int rgb(String token) {
    return new ThemeTokens("dark", ignored -> () -> {}).color(token).getRGB();
  }

  private static BufferedImage dark(List<Path> paths) {
    try {
      return ImageIO.read(paths.getFirst().toFile());
    } catch (IOException error) {
      throw new UncheckedIOException(error);
    }
  }

  // Where the pixels that pass lie, within an area.
  private static Rectangle extent(BufferedImage image, Rectangle area, IntPredicate passes) {
    var found = new Rectangle(-1, -1);
    for (int row = area.y; row < area.y + area.height; row++) {
      for (int column = area.x; column < area.x + area.width; column++) {
        if (passes.test(image.getRGB(column, row))) found.add(new Rectangle(column, row, 1, 1));
      }
    }
    return found;
  }

  private static Rectangle extent(BufferedImage image, String token) {
    int color = rgb(token);
    return extent(image, all(image), pixel -> pixel == color);
  }

  private static Rectangle all(BufferedImage image) {
    return new Rectangle(image.getWidth(), image.getHeight());
  }

  private static int count(BufferedImage image, String token) {
    int color = rgb(token);
    int found = 0;
    for (int row = 0; row < image.getHeight(); row++)
      for (int column = 0; column < image.getWidth(); column++)
        if (image.getRGB(column, row) == color) found++;
    return found;
  }

  // The row, or the column, with the most pixels of a color, from a row down.
  private static int busiest(BufferedImage image, String token, boolean row, int from) {
    int color = rgb(token);
    var tally = new int[row ? image.getHeight() : image.getWidth()];
    for (int y = from; y < image.getHeight(); y++)
      for (int x = 0; x < image.getWidth(); x++)
        if (image.getRGB(x, y) == color) tally[row ? y : x]++;
    int best = 0;
    for (int i = 1; i < tally.length; i++) if (tally[i] > tally[best]) best = i;
    return best;
  }

  private static boolean bare(BufferedImage image, int x, int y) {
    int pixel = image.getRGB(x, y);
    return pixel == rgb("surface-canvas") || pixel == rgb("cad-grid-minor");
  }

  private static ProfileSource.Line level(String label, double height, String token) {
    return new ProfileSource.Line(
        label,
        List.of(new ProfileSource.Point(0, height), new ProfileSource.Point(14, height)),
        token);
  }

  private static BufferedImage chart(String folder, DrawnContributions.Source source)
      throws IOException {
    var context = new FakeStudioContext();
    Edt.call(() -> context.profile("section", source));
    var image = dark(DrawingScreenshots.paintProfile(context, SHOTS.resolve(folder)));
    DrawnContributions.close(context);
    return image;
  }

  @Test
  void eachMarkerHasAHeadAndOnlyASkippedStemIsBroken() throws Exception {
    var source = new DrawnContributions.Source();
    source.lines = List.of(level("Deck", 9, "accent-text"));
    var states = ProfileSource.MarkerState.values();
    var markers = new java.util.ArrayList<ProfileSource.Marker>();
    for (int i = 0; i < states.length; i++)
      markers.add(new ProfileSource.Marker("p" + i, 2 + 3 * i, 0, 9, "P" + i, states[i]));
    source.markers = markers;
    var image = chart("markers", source);
    int deck = busiest(image, "accent-text", true, 30);
    var colors = List.of("cad-dimension", "cad-role-2", "text-muted", "warning-text");
    assertEquals(
        List.of("NORMAL", "MOVED", "SKIPPED", "WARNING"),
        java.util.Arrays.stream(states).map(Enum::name).toList());
    int before = 0;
    for (int i = 0; i < states.length; i++) {
      String token = colors.get(i);
      int stem = busiest(image, token, false, deck + 8);
      assertTrue(stem > before, token + " at " + stem);
      before = stem;
      // Beside the stem and under the line, only a head is there to draw.
      assertTrue(!bare(image, stem - 3, deck + 2), token);
      int gaps = 0;
      for (int row = deck + 10; row < deck + 90; row++)
        if (image.getRGB(stem, row) != rgb(token)) gaps++;
      if (states[i] == ProfileSource.MarkerState.SKIPPED) assertTrue(gaps > 10, "" + gaps);
      else assertEquals(0, gaps, token);
    }
    // The heads share one height, which the square's rows give away.
    int[] stems = new int[states.length];
    for (int i = 0; i < states.length; i++)
      stems[i] = busiest(image, colors.get(i), false, deck + 8);
    int middle = 5 + firstSolidRow(image, stems[0] - 5, 10, rgb(colors.get(0)));
    // What is inked above and beside each center, and above and on it, and below and beside it.
    var shapes = new java.util.ArrayList<String>();
    for (int stem : stems) {
      shapes.add(
          "%b %b %b"
              .formatted(
                  !bare(image, stem + 4, middle - 4),
                  !bare(image, stem, middle - 4),
                  !bare(image, stem + 4, middle + 3)));
    }
    assertEquals(
        List.of("true true true", "false true false", "true false true", "false true true"),
        shapes);
    // Each head has its label over it.
    for (int i = 0; i < states.length; i++) {
      var over = new Rectangle(stems[i] - 12, middle - 24, 24, 14);
      int color = rgb(colors.get(i));
      assertTrue(!extent(image, over, pixel -> pixel == color).isEmpty(), colors.get(i));
    }
  }

  private static int firstSolidRow(BufferedImage image, int from, int across, int color) {
    for (int row = 0; row < image.getHeight(); row++) {
      int column = from;
      while (column < from + across && image.getRGB(column, row) == color) column++;
      if (column == from + across) return row;
    }
    throw new AssertionError("No solid row");
  }

  @Test
  void theLegendNamesEachSeriesAndUnnamedOnesDiffer() throws Exception {
    var source = new DrawnContributions.Source();
    source.lines = List.of(level("Grade", 4, ""), level("Ground", 2, ""));
    var image = chart("legend", source);
    var top = new Rectangle(image.getWidth(), 24);
    for (var token : List.of("accent-text", "cad-plan-write")) {
      int color = rgb(token);
      assertTrue(!extent(image, top, pixel -> pixel == color).isEmpty(), token);
      assertTrue(extent(image, token).width > 100, token);
    }
  }

  @Test
  void aBandFillsWhereBothItsRunsHaveAValue() throws Exception {
    var source = new DrawnContributions.Source();
    source.lines =
        List.of(
            new ProfileSource.Line(
                "Deck",
                List.of(new ProfileSource.Point(0, 10), new ProfileSource.Point(12, 10)),
                "accent-text"),
            new ProfileSource.Line(
                "Base",
                List.of(new ProfileSource.Point(0, 0), new ProfileSource.Point(12, 0)),
                "warning-text"));
    source.bands =
        List.of(
            new ProfileSource.Band(
                "Fill",
                List.of(new ProfileSource.Point(2, 8), new ProfileSource.Point(8, 8)),
                List.of(new ProfileSource.Point(0, 2), new ProfileSource.Point(12, 2)),
                "earth-fill"));
    var image = chart("band", source);
    int deck = busiest(image, "accent-text", true, 30);
    int base = busiest(image, "warning-text", true, 30);
    var run =
        extent(image, new Rectangle(0, deck, image.getWidth(), 1), p -> p == rgb("accent-text"));
    int height = (deck + base) / 2;
    double unit = (run.width - 1) / 12.0;
    assertTrue(!bare(image, (int) (run.x + 5 * unit), height));
    assertTrue(bare(image, (int) (run.x + 1.5 * unit), height));
    assertTrue(bare(image, (int) (run.x + 9 * unit), height));
  }

  @Test
  void anEmptyChartSaysWhichKindOfEmptyItIs() throws Exception {
    var tied = line("Deck");
    tied.element = "bridge";
    var waiting = chart("waiting", tied);
    var nothing = chart("no-lines", new DrawnContributions.Source());
    IntPredicate ink = pixel -> pixel != rgb("surface-canvas");
    var select = extent(waiting, all(waiting), ink);
    var none = extent(nothing, all(nothing), ink);
    // "Select an element that has a profile." is the shorter sentence.
    assertTrue(select.width > 150 && select.width < none.width, select + " " + none);
  }

  private static Viewport.Shape flat(double x, double z, double side, String token) {
    return new Viewport.Shape(
        List.of(at(x, 0, z), at(x + side, 0, z), at(x + side, 0, z + side), at(x, 0, z + side)),
        token);
  }

  private static BufferedImage top(String name, Viewport.Overlay overlay, int layer)
      throws IOException {
    var context = new FakeStudioContext();
    Edt.call(() -> context.overlay(name, () -> overlay));
    var image = dark(DrawingScreenshots.paintTop(context, name, layer, SHOTS));
    DrawnContributions.close(context);
    return image;
  }

  @Test
  void aSlopedShapeShowsOnlyThePartInTheBlock() throws Exception {
    var slope =
        overlay(
            new Viewport.Shape(
                List.of(at(0, 0, 0), at(4, 2, 0), at(4, 2, 2), at(0, 0, 2)), "cad-selection"));
    var low = extent(top("slope", slope, 0), "cad-selection");
    var high = extent(top("slope", slope, 1), "cad-selection");
    assertTrue(low.x < high.x, low + " " + high);
    assertTrue(low.getMaxX() <= high.x + 2, low + " " + high);
    assertEquals(low.width, high.width, 3);
  }

  @Test
  void whatIsSeenEdgeOnStillShows() throws Exception {
    var thin =
        overlay(
            new Viewport.Shape(
                List.of(at(0, 0, 0), at(6, 0, 0), at(6, 2, 0), at(0, 2, 0)), "cad-selection"),
            new Viewport.Line(at(3, 0, 4), at(3, 2, 4), "warning-text", "stroke-selection"));
    var image = top("edges", thin, 0);
    assertTrue(extent(image, "cad-selection").width > 100);
    var dot = extent(image, "warning-text");
    assertTrue(dot.width >= 2 && dot.width <= 8 && dot.height >= 2, dot.toString());
  }

  @Test
  void aDashedLineHasGapsAndALabelLiesOverGeometry() throws Exception {
    var marks =
        overlay(
            new Viewport.Label(at(5, 0, 5), "Clear", "cad-dimension", "ui-caption"),
            flat(0, 0, 10, "cad-protection"),
            new Viewport.Line(
                at(0, 0, 11),
                at(10, 0, 11),
                "cad-selection",
                "stroke-selection",
                Viewport.LineStyle.DASHED),
            new Viewport.Line(at(0, 0, 12), at(10, 0, 12), "warning-text", "stroke-selection"));
    var image = top("marks", marks, 0);
    assertTrue(count(image, "cad-selection") < 0.8 * count(image, "warning-text"));
    assertTrue(count(image, "cad-dimension") > 0);
  }

  @Test
  void theKeyShowsTheColorsThatReachTheView() throws Exception {
    var overlay =
        new Viewport.Overlay(
            List.of(
                flat(0, 0, 4, "cad-selection"),
                new Viewport.Shape(List.of(at(6, 3, 0), at(8, 3, 0), at(8, 3, 2)), "warning-text")),
            List.of(
                new Viewport.LegendEntry("Low", "cad-selection"),
                new Viewport.LegendEntry("High", "warning-text")),
            "");
    var image = top("key", overlay, 0);
    assertEquals(0, count(image, "warning-text"));
    assertTrue(extent(image, "cad-grid-minor").width > 100);
    // The swatch beside "Low", right of everything the shapes cover.
    var key = new Rectangle(image.getWidth() * 3 / 4, 0, image.getWidth() / 4, 120);
    assertTrue(!extent(image, key, pixel -> pixel == rgb("cad-selection")).isEmpty());
  }

  @Test
  void aColumnIsSeenThroughAndAnEmptyBlockSaysSo() throws Exception {
    var column = overlay(new Viewport.ShadedColumn(at(0, 0, 0), at(10, 1, 10), "cad-selection"));
    var filled = top("column", column, 0);
    assertEquals(0, count(filled, "cad-selection"));
    assertTrue(!bare(filled, 253, 243));
    var empty = top("column", column, 9);
    var corner = new Rectangle(400, 24);
    IntPredicate ink = pixel -> pixel != rgb("surface-canvas");
    assertTrue(extent(empty, corner, ink).width > 2 * extent(filled, corner, ink).width);
  }

  @Test
  void aPictureFillsItsTileAndItsFilledStrokes() throws Exception {
    var context = new FakeStudioContext();
    var box =
        new Contributions.Picture.Stroke(
            List.of(point(0, 0), point(5, 0), point(5, 5), point(0, 5)), true, "cad-selection");
    var picture = new Contributions.Picture(10, 10, List.of(box));
    Edt.call(() ->
        context.pictures(
            new Contributions.ElementPictures() {
              @Override
              public boolean pictures(String kind, String member) {
                return true;
              }

              @Override
              public Optional<Contributions.Picture> picture(String element) {
                return Optional.of(picture);
              }
            }));
    var image = dark(DrawingScreenshots.paintPicture(context, "pier", SHOTS));
    var drawn = extent(image, "cad-selection");
    assertTrue(drawn.width > 30 && drawn.height > 30, drawn.toString());
    assertTrue(count(image, "cad-selection") > 0.8 * drawn.width * drawn.height);
    DrawnContributions.close(context);
  }

  private static Contributions.Picture.Point point(double x, double y) {
    return new Contributions.Picture.Point(x, y);
  }

  @Test
  void aBadSizeOrNameIsRefusedByWhatIsWrongWithIt(@TempDir Path dir) {
    var context = new FakeStudioContext();
    var narrow =
        assertThrows(
            IllegalArgumentException.class,
            () -> DrawingScreenshots.paintProfile(context, dir, 0, 10));
    assertEquals("Screenshot dimensions must be positive", narrow.getMessage());
    var flat =
        assertThrows(
            IllegalArgumentException.class,
            () -> DrawingScreenshots.paintProfile(context, dir, 10, 0));
    assertEquals("Screenshot dimensions must be positive", flat.getMessage());
    var outside =
        assertThrows(
            IllegalArgumentException.class,
            () -> DrawingScreenshots.paintTop(context, "../bad", 0, dir));
    assertEquals("Unsafe name: ../bad", outside.getMessage());
    DrawnContributions.close(context);
  }

  @Test
  void aMarkerLabelAtTheEdgeStaysInTheImage() throws Exception {
    var named = "A support with a long name at the very start";
    var atStart = chart("label-start", marked(0, named));
    var inside = chart("label-inside", marked(7, named));
    int color = rgb("cad-dimension");
    var rows = new Rectangle(0, 20, atStart.getWidth(), 60);
    var cut = extent(atStart, rows, pixel -> pixel == color);
    var whole = extent(inside, rows, pixel -> pixel == color);
    assertEquals(whole.width, cut.width, 2);
  }

  private static DrawnContributions.Source marked(double along, String label) {
    var source = new DrawnContributions.Source();
    source.lines = List.of(level("Deck", 9, "accent-text"));
    source.markers =
        List.of(
            new ProfileSource.Marker("p", along, 0, 9, label, ProfileSource.MarkerState.NORMAL));
    return source;
  }

  @Test
  void aMarkedDistanceIsDrawnAsFarAsTheLongestSourceReaches() throws Exception {
    var context = new FakeStudioContext();
    var ground = new DrawnContributions.Source();
    ground.lines = List.of(level("Ground", 2, "accent-text"));
    var supports = marked(3, "P");
    supports.lines = List.of();
    supports.selectedAt = OptionalDouble.of(12);
    Edt.call(() -> {
      context.profile("ground", ground);
      return context.profile("supports", supports);
    });
    var within = dark(DrawingScreenshots.paintProfile(context, SHOTS.resolve("within")));
    assertTrue(count(within, "cad-selection") > 100);
    Edt.call(() -> {
      supports.selectedAt = OptionalDouble.of(14.3);
      supports.signal();
      return null;
    });
    var past = dark(DrawingScreenshots.paintProfile(context, SHOTS.resolve("past")));
    assertEquals(0, count(past, "cad-selection"));
    DrawnContributions.close(context);
  }

  @Test
  void aLongCaptionAndALongSwatchNameLeaveTheDrawingItsRoom() throws Exception {
    var caption =
        "The clearance envelope under the deck, measured from the finished road surface up to the"
            + " underside of the lowest member, and not from the design grade.\nSecond paragraph.";
    var named = "A swatch name that goes on far past the edge of any key the image has room for";
    var overlay =
        new Viewport.Overlay(
            List.of(flat(0, 0, 8, "cad-selection")),
            List.of(new Viewport.LegendEntry(named, "cad-selection")),
            caption);
    var image = top("wrapped", overlay, 0);
    var square =
        extent(image, new Rectangle(0, 100, 360, 300), pixel -> pixel == rgb("cad-selection"));
    assertTrue(square.width > 200, square.toString());
    var text = extent(image, "text-secondary");
    assertTrue(text.height > 80, text.toString());
    // Nothing runs to the edge of the image.
    var edge = new Rectangle(image.getWidth() - 12, 0, 12, image.getHeight());
    IntPredicate ink = pixel -> pixel == rgb("text-primary") || pixel == rgb("text-secondary");
    assertTrue(extent(image, edge, ink).isEmpty());
    assertTrue(text.x >= image.getWidth() * 3 / 5, text.toString());
  }

  @Test
  void aLabelStaysClearOfTheKey() throws Exception {
    for (var text : List.of("Clearance under the deck 5.5 blocks", "Very long ".repeat(30))) {
      var overlay =
          new Viewport.Overlay(
              List.of(
                  flat(0, 0, 10, "cad-protection"),
                  new Viewport.Label(at(10, 0, 5), text, "cad-dimension", "ui-caption")),
              List.of(new Viewport.LegendEntry("Envelope", "cad-protection")),
              "");
      var image = top("clear", overlay, 0);
      // The key is the raised surface at the top, and only a label has a border.
      var key =
          extent(
              image,
              new Rectangle(0, 9, image.getWidth(), 4),
              pixel -> pixel == rgb("surface-raised"));
      var pill = extent(image, "border-subtle");
      assertTrue(!pill.isEmpty() && pill.getMaxX() <= key.x, pill + " " + key);
      var words = extent(image, pill, pixel -> pixel == rgb("text-primary"));
      assertTrue(words.width > 100, words.toString());
    }
  }

  @Test
  void aSideSectionPlacesLabelsAndColumnsByDepth() throws Exception {
    var context = new FakeStudioContext();
    var overlay =
        overlay(
            new Viewport.ShadedColumn(at(0, 0, 0), at(10, 1, 3), "cad-selection"),
            new Viewport.Label(at(5, 5, 2), "Clear", "cad-dimension", "ui-caption"));
    Edt.call(() -> context.overlay("guide", () -> overlay));
    var paths = DrawingScreenshots.paintSide(context, "guide", 2, SHOTS);
    assertEquals(
        List.of("guide-side-2-dark.png", "guide-side-2-light.png", "guide-side-2-hc.png"),
        paths.stream().map(path -> path.getFileName().toString()).toList());
    var shown = dark(paths);
    assertTrue(count(shown, "cad-dimension") > 0);
    var beyond = dark(DrawingScreenshots.paintSide(context, "guide", 4, SHOTS));
    assertEquals(0, count(beyond, "cad-dimension"));
    // The column is see-through, so what tells is that something is drawn low in the middle.
    var low = new Rectangle(100, 250, 200, 150);
    IntPredicate drawn = pixel -> pixel != rgb("surface-canvas") && pixel != rgb("cad-grid-minor");
    assertTrue(!extent(shown, low, drawn).isEmpty());
    assertTrue(extent(beyond, low, drawn).isEmpty());
    DrawnContributions.close(context);
  }

  @Test
  @Timeout(30)
  void aSliceVeryFarFromTheOriginIsStillDrawn() throws Exception {
    // Far out, adding one block to a coordinate leaves it unchanged. Each axis has its grid lines.
    double far = 1e17;
    var along =
        overlay(
            new Viewport.Line(at(far, 0, 0), at(far, 0, 4), "warning-text", "stroke-selection"));
    var across =
        overlay(
            new Viewport.Line(at(0, 0, far), at(4, 0, far), "warning-text", "stroke-selection"));
    assertTrue(count(top("far-x", along, 0), "warning-text") > 100);
    assertTrue(count(top("far-z", across, 0), "warning-text") > 100);
  }

  @Test
  void theKeyNamesTheLayerAndItsSwatches() throws Exception {
    var entry = new Viewport.LegendEntry("Envelope", "cad-selection");
    var overlay =
        new Viewport.Overlay(List.of(flat(0, 0, 8, "cad-selection")), List.of(entry), "Below it.");
    var shown = top("named", overlay, 0);
    var swatch =
        extent(
            shown,
            new Rectangle(shown.getWidth() * 3 / 5, 0, shown.getWidth() * 2 / 5, 120),
            pixel -> pixel == rgb("cad-selection"));
    var heading = new Rectangle(swatch.x, 0, shown.getWidth() - swatch.x, 30);
    int after = swatch.x + swatch.width + 2;
    var beside = new Rectangle(after, swatch.y - 2, shown.getWidth() - after, swatch.height + 4);
    IntPredicate ink = pixel -> pixel == rgb("text-primary");
    assertTrue(!extent(shown, heading, ink).isEmpty(), "layer name");
    assertTrue(!extent(shown, beside, ink).isEmpty(), "swatch name");
    assertTrue(count(shown, "text-secondary") > 0);
    // A layer with nothing on it has no caption, as in Studio.
    assertEquals(0, count(top("bare", overlay, 3), "text-secondary"));
  }

  @Test
  void aLayerWithOnlyALabelShowsSomething() throws Exception {
    var overlay =
        new Viewport.Overlay(
            List.of(new Viewport.Label(at(0, 0, 0), "Here", "cad-selection", "ui-caption")),
            List.of(new Viewport.LegendEntry("Mark", "cad-selection")),
            "Below it.");
    var image = top("labelled", overlay, 0);
    var key = new Rectangle(image.getWidth() * 3 / 5, 0, image.getWidth() * 2 / 5, 120);
    assertTrue(!extent(image, key, pixel -> pixel == rgb("cad-selection")).isEmpty());
    assertTrue(count(image, "text-secondary") > 0);
  }

  @Test
  void theGridHasALineAtEveryBlock() throws Exception {
    var edges =
        overlay(
            new Viewport.Line(at(0, 0, 0), at(8, 0, 0), "warning-text", "stroke-selection"),
            new Viewport.Line(at(0, 0, 8), at(8, 0, 8), "warning-text", "stroke-selection"));
    var image = top("grid", edges, 0);
    var square = extent(image, "warning-text");
    var columns = new java.util.ArrayList<Integer>();
    for (int column = square.x - 2; column <= square.x + square.width + 1; column++)
      if (image.getRGB(column, square.y + square.height / 2 + 3) == rgb("cad-grid-minor"))
        columns.add(column);
    // Nine lines, a block apart.
    assertEquals(9, columns.size(), columns.toString());
    assertEquals(square.width / 8.0, columns.get(1) - columns.get(0), 1);
  }
}
