package org.assemblyengine.studio.testkit;

import static org.assemblyengine.studio.testkit.DrawnContributions.at;
import static org.assemblyengine.studio.testkit.DrawnContributions.line;
import static org.assemblyengine.studio.testkit.DrawnContributions.overlay;
import static org.assemblyengine.studio.testkit.DrawnContributions.selected;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fixture.test.studio.Studio;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalDouble;
import javax.imageio.ImageIO;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Viewport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DrawingScreenshotsTest {
  private static final Path SHOTS =
      Path.of(System.getProperty("studio.root"), "studio-testkit/build/screenshots/drawing");

  private static BufferedImage read(Path path) {
    try {
      return ImageIO.read(path.toFile());
    } catch (IOException error) {
      throw new UncheckedIOException(error);
    }
  }

  private static int rgb(String theme, String token) {
    return new ThemeTokens(theme, ignored -> () -> {}).color(token).getRGB();
  }

  // The middle of the pixels of one color, as column and row, or null with none.
  private static double[] middle(BufferedImage image, int color) {
    double x = 0;
    double y = 0;
    int count = 0;
    for (int row = 0; row < image.getHeight(); row++) {
      for (int column = 0; column < image.getWidth(); column++) {
        if (image.getRGB(column, row) != color) continue;
        x += column;
        y += row;
        count++;
      }
    }
    return count == 0 ? null : new double[] {x / count, y / count};
  }

  private static double[] dark(Path path, String token) {
    return middle(read(path), rgb("dark", token));
  }

  private static Viewport.Shape square(double x, double y, double z, String color) {
    return new Viewport.Shape(
        List.of(at(x, y, z), at(x + 2, y, z), at(x + 2, y, z + 2), at(x, y, z + 2)), color);
  }

  private static Viewport.Shape wall(double x, double y, double z, String color) {
    return new Viewport.Shape(
        List.of(at(x, y, z), at(x + 2, y, z), at(x + 2, y + 2, z), at(x, y + 2, z)), color);
  }

  @Test
  void paintsEachThemeAtTheSizeAskedForAndPutsTheThemeBack(@TempDir Path dir) throws Exception {
    var context = new FakeStudioContext("light", java.util.Map.of());
    var themes = new java.util.ArrayList<String>();
    Edt.call(() -> {
      context.tokens().listen(() -> themes.add(context.theme()));
      context.profile("section", line("Deck"));
      context.overlay("work-limit", () -> overlay(square(0, 4, 0, "cad-selection")));
      return null;
    });
    var chart = DrawingScreenshots.paintProfile(context, dir, 300, 200);
    assertEquals(
        List.of("profile-dark.png", "profile-light.png", "profile-hc.png"),
        chart.stream().map(path -> path.getFileName().toString()).toList());
    assertEquals(List.of("dark", "light", "hc", "light"), themes);
    var top = DrawingScreenshots.paintTop(context, "work-limit", 4, dir, 320, 240);
    assertEquals(
        List.of(
            "work-limit-top-4-dark.png", "work-limit-top-4-light.png", "work-limit-top-4-hc.png"),
        top.stream().map(path -> path.getFileName().toString()).toList());
    int theme = 0;
    for (var path : top) {
      var image = read(path);
      var name = ThemeTokens.THEMES.get(theme++);
      assertEquals(320, image.getWidth());
      assertEquals(240, image.getHeight());
      assertEquals(rgb(name, "surface-canvas"), image.getRGB(0, 239));
      assertTrue(middle(image, rgb(name, "cad-selection")) != null, name);
    }
    for (var path : chart) assertEquals(300, read(path).getWidth());
    Edt.call(() -> {
      assertEquals("light", context.theme());
      context.close();
      return null;
    });
  }

  @Test
  void topPutsZDownwardAndSidePutsYUpward(@TempDir Path dir) throws Exception {
    var context = new FakeStudioContext();
    Edt.call(() ->
        context.overlay(
            "flat",
            () -> overlay(square(0, 0, 0, "cad-selection"), square(8, 0, 8, "warning-text"))));
    Edt.call(() ->
        context.overlay(
            "walls", () -> overlay(wall(0, 0, 0, "cad-selection"), wall(8, 8, 0, "warning-text"))));
    var top = DrawingScreenshots.paintTop(context, "flat", 0, dir).getFirst();
    assertTrue(dark(top, "cad-selection")[0] < dark(top, "warning-text")[0]);
    assertTrue(dark(top, "cad-selection")[1] < dark(top, "warning-text")[1]);
    var side = DrawingScreenshots.paintSide(context, "walls", 0, dir).getFirst();
    assertTrue(dark(side, "cad-selection")[0] < dark(side, "warning-text")[0]);
    assertTrue(dark(side, "cad-selection")[1] > dark(side, "warning-text")[1]);
    DrawnContributions.close(context);
  }

  @Test
  void aSliceShowsWhatItsBlockHolds() throws Exception {
    var dir = SHOTS.resolve("slices");
    var context = new FakeStudioContext();
    Edt.call(() ->
        context.overlay(
            "guide",
            () ->
                overlay(
                    // Flat at 4, so it belongs to layer 4.
                    square(0, 4, 0, "cad-selection"),
                    new Viewport.Line(
                        at(0, 0, 6), at(10, 4, 6), "warning-text", "stroke-selection"),
                    new Viewport.Outline(
                        at(4, 2, 8),
                        at(8, 4, 10),
                        "cad-protection",
                        "stroke-selection",
                        Viewport.LineStyle.SOLID),
                    new Viewport.ShadedColumn(at(0, 3, 0), at(10, 3.4, 10), "earth-fill"),
                    new Viewport.Label(at(5, 5, 5), "Clear", "cad-dimension", "ui-caption"))));
    var fourth = DrawingScreenshots.paintTop(context, "guide", 4, dir).getFirst();
    var third = DrawingScreenshots.paintTop(context, "guide", 3, dir).getFirst();
    var fifth = DrawingScreenshots.paintTop(context, "guide", 5, dir).getFirst();
    var empty = DrawingScreenshots.paintTop(context, "guide", 20, dir).getFirst();
    assertTrue(dark(fourth, "cad-selection") != null);
    assertTrue(dark(third, "cad-selection") == null);
    assertTrue(dark(fifth, "cad-selection") == null);
    // The line climbs from 0 to 4, so each layer holds the part at its own height.
    var first = DrawingScreenshots.paintTop(context, "guide", 0, dir).getFirst();
    assertTrue(dark(first, "warning-text")[0] < dark(third, "warning-text")[0]);
    assertTrue(dark(fourth, "warning-text") == null);
    // An outline from 2 to 4 shows on layers 2 and 3.
    assertTrue(dark(third, "cad-protection") != null);
    assertTrue(dark(fourth, "cad-protection") == null);
    // A label shows in the layer of its point.
    assertTrue(dark(fifth, "cad-dimension") != null);
    assertTrue(dark(fourth, "cad-dimension") == null);
    // A column that does not cover the middle of a block shows in no layer.
    var canvas = rgb("dark", "surface-canvas");
    assertEquals(canvas, read(empty).getRGB(320, 300));
    DrawnContributions.close(context);
  }

  @Test
  void aColumnShowsWhereItCoversTheMiddleOfABlock(@TempDir Path dir) throws Exception {
    var context = new FakeStudioContext();
    Edt.call(() ->
        context.overlay(
            "fill",
            () -> overlay(new Viewport.ShadedColumn(at(0, 3, 0), at(10, 4.5, 10), "earth-fill"))));
    var canvas = rgb("dark", "surface-canvas");
    var third = read(DrawingScreenshots.paintTop(context, "fill", 3, dir).getFirst());
    var fourth = read(DrawingScreenshots.paintTop(context, "fill", 4, dir).getFirst());
    assertNotEquals(canvas, third.getRGB(250, 241));
    assertEquals(canvas, fourth.getRGB(250, 241));
    DrawnContributions.close(context);
  }

  @Test
  void theChartPlacesAndColorsItsMarkersAndSaysWhenThereAreNone() throws Exception {
    var dir = SHOTS.resolve("chart");
    var context = new FakeStudioContext();
    var source = line("Deck");
    source.element = "bridge";
    source.markers =
        List.of(
            new ProfileSource.Marker("p1", 2, 0, 1, "P1", ProfileSource.MarkerState.MOVED),
            new ProfileSource.Marker("p2", 8, 0, 2, "P2", ProfileSource.MarkerState.WARNING));
    Edt.call(() -> context.profile("supports", source));
    var waiting = read(DrawingScreenshots.paintProfile(context, dir).getFirst());
    assertTrue(middle(waiting, rgb("dark", "cad-role-2")) == null);
    assertTrue(middle(waiting, rgb("dark", "text-muted")) != null);
    Edt.call(() -> {
      context.select(selected("bridge"));
      return null;
    });
    var chart = DrawingScreenshots.paintProfile(context, dir).getFirst();
    assertTrue(dark(chart, "cad-role-2")[0] < dark(chart, "warning-text")[0]);
    assertTrue(dark(chart, "cad-selection") == null);
    Edt.call(() -> {
      source.selectedAt = OptionalDouble.of(5);
      source.signal();
      return null;
    });
    var marked = DrawingScreenshots.paintProfile(context, dir).getFirst();
    var at = dark(marked, "cad-selection");
    assertTrue(at[0] > dark(marked, "cad-role-2")[0] && at[0] < dark(marked, "warning-text")[0]);
    DrawnContributions.close(context);
  }

  @Test
  void aSideOnChartHasOneScaleAndAChartWithNothingSaysSo() throws Exception {
    var context = new FakeStudioContext();
    var empty = new DrawnContributions.Source();
    Edt.call(() -> context.profile("empty", empty));
    var nothing =
        read(DrawingScreenshots.paintProfile(context, SHOTS.resolve("nothing")).getFirst());
    assertTrue(middle(nothing, rgb("dark", "text-muted")) != null);
    var section = new DrawnContributions.Source();
    section.lines =
        List.of(
            new ProfileSource.Line(
                "Grade",
                List.of(new ProfileSource.Point(0, 0), new ProfileSource.Point(10, 10)),
                "warning-text"));
    section.bands =
        List.of(
            new ProfileSource.Band(
                "Cut",
                List.of(new ProfileSource.Point(2, 8), new ProfileSource.Point(12, 8)),
                List.of(new ProfileSource.Point(0, 1), new ProfileSource.Point(12, 1)),
                "earth-cut"));
    Edt.call(() -> context.profile("section", section));
    var free = bounds(context, "free", "warning-text");
    assertTrue(free[0] > 1.5 * free[1], free[0] + " by " + free[1]);
    Edt.call(() -> {
      section.sideOn = true;
      section.signal();
      return null;
    });
    var one = bounds(context, "side-on", "warning-text");
    assertEquals(one[0], one[1], 3);
    DrawnContributions.close(context);
  }

  // How wide and tall the pixels of one color reach in the dark chart, below the legend.
  private static int[] bounds(FakeStudioContext context, String folder, String token)
      throws IOException {
    var image = read(DrawingScreenshots.paintProfile(context, SHOTS.resolve(folder)).getFirst());
    var found = new java.awt.Rectangle(-1, -1);
    for (int row = 40; row < image.getHeight(); row++) {
      for (int column = 0; column < image.getWidth(); column++) {
        if (image.getRGB(column, row) == rgb("dark", token))
          found.add(new java.awt.Rectangle(column, row, 1, 1));
      }
    }
    return new int[] {found.width, found.height};
  }

  @Test
  void aPictureIsFittedWithItsBottomLeftOrigin() throws Exception {
    var dir = SHOTS.resolve("picture");
    var context = new FakeStudioContext();
    var low =
        new Contributions.Picture.Stroke(
            List.of(point(0, 0), point(4, 0), point(4, 3), point(0, 3)), true, "cad-selection");
    var high =
        new Contributions.Picture.Stroke(
            List.of(point(6, 7), point(10, 7), point(10, 10), point(6, 10)), true, "warning-text");
    var ink = new Contributions.Picture.Stroke(List.of(point(0, 5), point(10, 5)));
    Edt.call(() ->
        context.pictures(
            new Contributions.ElementPictures() {
              @Override
              public boolean pictures(String kind, String member) {
                return true;
              }

              @Override
              public java.util.Optional<Contributions.Picture> picture(String element) {
                return element.equals("pier")
                    ? java.util.Optional.of(
                        new Contributions.Picture(10, 10, List.of(low, high, ink)))
                    : java.util.Optional.empty();
              }
            }));
    var paths = DrawingScreenshots.paintPicture(context, "pier", dir);
    assertEquals("picture-pier-dark.png", paths.getFirst().getFileName().toString());
    var image = read(paths.getFirst());
    assertEquals(128, image.getWidth());
    assertEquals(rgb("dark", "surface-base"), image.getRGB(0, 0));
    var bottom = middle(image, rgb("dark", "cad-selection"));
    var top = middle(image, rgb("dark", "warning-text"));
    assertTrue(bottom[0] < 64 && bottom[1] > 48);
    assertTrue(top[0] > 64 && top[1] < 48);
    assertTrue(middle(image, rgb("dark", "text-primary")) != null);
    var missing =
        assertThrows(
            IllegalArgumentException.class,
            () -> DrawingScreenshots.paintPicture(context, "beam", dir));
    assertEquals("No picture for element: beam", missing.getMessage());
    DrawnContributions.close(context);
  }

  private static Contributions.Picture.Point point(double x, double y) {
    return new Contributions.Picture.Point(x, y);
  }

  @Test
  void refusesUnsafeNamesBadSizesAndWhatStudioCannotDraw(@TempDir Path dir) throws Exception {
    var context = new FakeStudioContext("hc", java.util.Map.of());
    Edt.call(() ->
        context.overlay(
            "bad", () -> overlay(new Viewport.Label(at(0, 0, 0), "A", "nope", "ui-caption"))));
    assertThrows(
        IllegalArgumentException.class, () -> DrawingScreenshots.paintTop(context, "bad", 0, dir));
    Edt.call(() -> {
      assertEquals("hc", context.theme());
      return null;
    });
    assertThrows(
        IllegalArgumentException.class,
        () -> DrawingScreenshots.paintTop(context, "../bad", 0, dir));
    assertThrows(
        IllegalArgumentException.class, () -> DrawingScreenshots.paintProfile(context, dir, 0, 10));
    assertThrows(
        IllegalArgumentException.class,
        () -> DrawingScreenshots.paintProfile(context, dir, 10, -1));
    var file = Files.writeString(dir.resolve("file"), "");
    assertThrows(IOException.class, () -> DrawingScreenshots.paintProfile(context, file));
    // A folder with something in it stands where the dark image goes.
    var blocked = dir.resolve("blocked");
    Files.createDirectories(blocked.resolve("profile-dark.png/kept"));
    assertThrows(IOException.class, () -> DrawingScreenshots.paintProfile(context, blocked));
    DrawnContributions.close(context);
  }

  // Also the images to look at.
  @Test
  void paintsTheTestExtension() throws Exception {
    var context = new FakeStudioContext();
    var module = new Studio();
    Edt.call(() -> {
      module.start(context);
      return null;
    });
    var chart = DrawingScreenshots.paintProfile(context, SHOTS);
    Edt.call(() -> {
      context.pickProfileDistance(7);
      return null;
    });
    var picked = DrawingScreenshots.paintProfile(context, SHOTS.resolve("picked"));
    var top = DrawingScreenshots.paintTop(context, "clearance", 5, SHOTS);
    var side = DrawingScreenshots.paintSide(context, "clearance", 6, SHOTS);
    DrawingScreenshots.paintTop(context, "guide", 3, SHOTS);
    DrawingScreenshots.paintSide(context, "guide", 4, SHOTS);
    for (var paths : List.of(chart, picked, top, side)) {
      assertNotEquals(read(paths.get(0)).getRGB(0, 0), read(paths.get(1)).getRGB(0, 0));
    }
    assertArrayEquals(
        dark(chart.getFirst(), "cad-role-2"), dark(picked.getFirst(), "cad-role-2"), 0.5);
    Edt.call(() -> {
      module.close();
      return null;
    });
  }
}
