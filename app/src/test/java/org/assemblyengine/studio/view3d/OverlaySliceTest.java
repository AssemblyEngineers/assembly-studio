package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Rectangle;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.schematic.SchematicView.Mode;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// What the Top and Side views draw of an overlay, and what answers a click there. A block is 20
/// pixels: Top puts (x, z) at (20x, 20z), Side puts (x, y) at (20x, 200 - 20y).
class OverlaySliceTest {
  private static final int SIZE = 200;
  private static final int BLOCK = 20;

  @Test
  void aLineShowsOnlyItsPartInsideTheBlockTheSliceCovers() throws Exception {
    var rising = line(point(0, 0, 2.5), point(10, 10, 2.5), Viewport.LineStyle.SOLID);
    var layer = paint(Mode.PLAN, 2, rising);
    assertTrue(drawn(layer, 50, 49), "heights 2 to 3 are x 2 to 3 on this line");
    assertFalse(drawn(layer, 30, 49));
    assertFalse(drawn(layer, 70, 49));

    var flat = line(point(0, 3, 2.5), point(10, 3, 2.5), Viewport.LineStyle.SOLID);
    assertTrue(drawn(paint(Mode.PLAN, 3, flat), 100, 49), "a block includes its lower bound");
    assertFalse(drawn(paint(Mode.PLAN, 2, flat), 100, 49), "and not its upper one");
    assertTrue(drawn(paint(Mode.ELEVATION, 2, flat), 100, 139));
    assertFalse(drawn(paint(Mode.ELEVATION, 3, flat), 100, 139));
  }

  @Test
  void aShapeIsCutToTheBlockAndShowsAsALineWhenSeenEdgeOn() throws Exception {
    var floor =
        new Viewport.Shape(
            List.of(point(1, 1.5, 1), point(5, 1.5, 1), point(5, 1.5, 5), point(1, 1.5, 5)),
            "accent");
    assertTrue(drawn(paint(Mode.PLAN, 1, floor), 60, 60));
    assertFalse(drawn(paint(Mode.PLAN, 2, floor), 60, 60));
    var side = paint(Mode.ELEVATION, 2, floor);
    assertTrue(drawn(side, 60, 169), "the floor's edge at height 1.5");
    assertFalse(drawn(side, 60, 150));

    var slope =
        new Viewport.Shape(
            List.of(point(0, 0, 0), point(10, 10, 0), point(10, 10, 10), point(0, 0, 10)),
            "accent");
    var cut = paint(Mode.PLAN, 2, slope);
    assertTrue(drawn(cut, 50, 100), "the strip of the slope between heights 2 and 3");
    assertFalse(drawn(cut, 30, 100));
    assertFalse(drawn(cut, 70, 100));
  }

  @Test
  void aCrossedBoxShowsAsTheRectangleOfItsSides() throws Exception {
    var box =
        new Viewport.Outline(
            point(1, 1, 1), point(9, 4, 9), "accent", "stroke-selection", Viewport.LineStyle.SOLID);
    var through = paint(Mode.PLAN, 2, box);
    assertTrue(drawn(through, 100, 19));
    assertTrue(drawn(through, 19, 100));
    assertTrue(drawn(through, 100, 179));
    assertFalse(drawn(through, 100, 100), "only the sides");
    assertFalse(drawn(paint(Mode.PLAN, 0, box), 100, 19));
    assertFalse(drawn(paint(Mode.PLAN, 5, box), 100, 19));
    var side = paint(Mode.ELEVATION, 5, box);
    assertTrue(drawn(side, 100, 119), "the top of the box at height 4");
    assertTrue(drawn(side, 100, 179), "its bottom at height 1");
  }

  @Test
  void aLabelShowsWhenItsPointIsInTheBlock() throws Exception {
    var label = new Viewport.Label(point(5, 2.5, 5), "Clear", "accent", "ui-caption");
    assertTrue(drawn(paint(Mode.PLAN, 2, label), 100, 100));
    assertFalse(drawn(paint(Mode.PLAN, 1, label), 100, 100));
    assertFalse(drawn(paint(Mode.PLAN, 3, label), 100, 100));
    assertTrue(drawn(paint(Mode.ELEVATION, 5, label), 100, 150));
    assertFalse(drawn(paint(Mode.ELEVATION, 4, label), 100, 150));
  }

  @Test
  void dashesKeepOneLengthOnScreenWhateverTheZoomAndWhereverTheLineStarts() throws Exception {
    var dashed = line(point(0, 0.5, 5), point(10, 0.5, 5), Viewport.LineStyle.DASHED);
    var near = paint(Mode.PLAN, 0, dashed);
    var far = paint(AffineTransform.getScaleInstance(10, 10), Mode.PLAN, 0, dashed);
    for (int x : new int[] {2, 12, 22}) {
      assertTrue(drawn(near, x, 99), "a dash at " + x);
      assertTrue(drawn(far, x, 49), "a dash at " + x + " zoomed out");
    }
    for (int x : new int[] {8, 18, 28}) {
      assertFalse(drawn(near, x, 99), "a gap at " + x);
      assertFalse(drawn(far, x, 49), "a gap at " + x + " zoomed out");
    }
    var solid = line(point(0, 0.5, 5), point(10, 0.5, 5), Viewport.LineStyle.SOLID);
    assertTrue(drawn(paint(Mode.PLAN, 0, solid), 8, 99));

    // The line starts 2002 pixels left of the view, two pixels into a dash of ten.
    var long_ = line(point(-100.1, 0.5, 5), point(10, 0.5, 5), Viewport.LineStyle.DASHED);
    var cut = paint(Mode.PLAN, 0, long_);
    assertTrue(drawn(cut, 2, 99));
    assertFalse(drawn(cut, 5, 99));
    assertTrue(drawn(cut, 8, 99));
  }

  @Test
  void theTopmostMarkDecidesWhatAClickPicks() throws Exception {
    var picked = new ArrayList<String>();
    var item = pickable("Line", () -> picked.add("line"));
    var across = square(1, "accent");
    var shade = new Viewport.ShadedColumn(point(4, 0, 4), point(6, 1, 6), "accent");
    var layer = onEdt(() -> layer(item));
    try {
      onEdt(() -> render(layer, plan(), Mode.PLAN, 0));
      var pick = onEdt(() -> layer.pickAt(true, 100, 100));
      assertSame(item, pick.item());
      int reach = StudioTheme.px("cad-handle-hit") / 2;
      assertNotNull(onEdt(() -> layer.pickAt(true, 100, 100 + reach - 1)), "a grip's reach");
      assertNull(onEdt(() -> layer.pickAt(true, 100, 100 + reach + 3)));

      var guarded = new ArrayList<String>();
      var guard =
          onEdt(() -> {
            var next = new ExtensionOverlayLayer(() -> {}, ignored -> {});
            next.register(
                "guarded",
                new Viewport.Overlay(List.of(item)),
                task -> {
                  guarded.add("before");
                  task.run();
                  guarded.add("after " + picked);
                });
            render(next, plan(), Mode.PLAN, 0);
            next.pickAt(true, 100, 100).run();
            next.close();
            return guarded;
          });
      assertEquals(List.of("before", "after [line]"), guard);

      var shaded = onEdt(() -> layer(item, shade));
      onEdt(() -> render(shaded, plan(), Mode.PLAN, 0));
      assertNotNull(
          onEdt(() -> shaded.pickAt(true, 100, 100)), "a translucent column hides nothing");

      var covered = onEdt(() -> layer(item, across));
      onEdt(() -> render(covered, plan(), Mode.PLAN, 0));
      assertNull(onEdt(() -> covered.pickAt(true, 100, 100)), "an opaque shape drawn over it does");

      var under = onEdt(() -> layer(across, item));
      onEdt(() -> render(under, plan(), Mode.PLAN, 0));
      assertNotNull(onEdt(() -> under.pickAt(true, 100, 100)));
    } finally {
      onEdt(() -> {
        layer.close();
        return null;
      });
    }
  }

  private static Viewport.Pickable pickable(String description, Runnable picked) {
    return new Viewport.Pickable(
        List.of(line(point(2, 0.5, 5), point(8, 0.5, 5), Viewport.LineStyle.SOLID)),
        description,
        picked);
  }

  private static Viewport.Shape square(double height, String color) {
    double y = height - .5;
    return new Viewport.Shape(
        List.of(point(3, y, 3), point(7, y, 3), point(7, y, 7), point(3, y, 7)), color);
  }

  private static ExtensionOverlayLayer layer(Viewport.Primitive... primitives) {
    var layer = new ExtensionOverlayLayer(() -> {}, ignored -> {});
    layer.register("test", new Viewport.Overlay(List.of(primitives)));
    return layer;
  }

  private static AffineTransform plan() {
    return AffineTransform.getScaleInstance(BLOCK, BLOCK);
  }

  private static BufferedImage paint(Mode mode, int at, Viewport.Primitive primitive)
      throws Exception {
    var transform = plan();
    if (mode == Mode.ELEVATION) transform = new AffineTransform(BLOCK, 0, 0, -BLOCK, 0, SIZE);
    return paint(transform, mode, at, primitive);
  }

  private static BufferedImage paint(
      AffineTransform transform, Mode mode, int at, Viewport.Primitive primitive) throws Exception {
    return onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var layer = layer(primitive);
      var image = render(layer, transform, mode, at);
      layer.close();
      return image;
    });
  }

  private static BufferedImage render(
      ExtensionOverlayLayer layer, AffineTransform transform, Mode mode, int at) {
    var image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
    var g = image.createGraphics();
    try {
      g.setColor(Color.BLACK);
      g.fillRect(0, 0, SIZE, SIZE);
      layer.paintSlice(g, transform, mode, at, new Rectangle(0, 0, SIZE, SIZE));
    } finally {
      g.dispose();
    }
    return image;
  }

  private static boolean drawn(BufferedImage image, int x, int y) {
    return image.getRGB(x, y) != Color.BLACK.getRGB();
  }

  private static <T> T onEdt(Callable<T> call) throws Exception {
    var task = new FutureTask<>(call);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }

  private static Workspace.Point point(double x, double y, double z) {
    return new Workspace.Point(x, y, z);
  }

  private static Viewport.Line line(
      Workspace.Point from, Workspace.Point to, Viewport.LineStyle style) {
    return new Viewport.Line(from, to, "accent", "stroke-selection", style);
  }
}
