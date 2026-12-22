package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Rectangle;
import java.awt.geom.AffineTransform;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.ElementShapes.Shape;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.view3d.OutlineLayer.Declaration;
import org.assemblyengine.studio.view3d.OutlineLayer.Identity;
import org.junit.jupiter.api.Test;

class DeclarationPickTest {
  private static final int WIDTH = 560;
  private static final int HEIGHT = 720;
  private static final Rectangle SCENE = new Rectangle(48, 106, 512, 560);
  private static final Camera CAMERA = new Camera(0.5, 66.5, 12, 0, 0, 18);

  @Test
  void theNearestEnclosingBoxWinsIndependentlyOfFileOrder() {
    var back = box("back.ae", "post", new Point(0, 64, 12), new Point(0, 68, 12));
    var front = box("front.ae", "post", new Point(0, 64, 2), new Point(0, 68, 2));
    var layer = new OutlineLayer();
    var pixel = project(CAMERA, 0.5, 66.5, 2.5);
    for (var declarations : List.of(List.of(back, front), List.of(front, back))) {
      layer.use(declarations);
      assertEquals(front.identity(), pick(layer, pixel, SCENE, id -> true));
      assertEquals(back.identity(), pick(layer, pixel, SCENE, id -> id.equals(back.identity())));
    }
  }

  @Test
  void aVisibleWireCanBePickedThroughTheInteriorOfAnotherBox() {
    var back = box("design.ae", "back", new Point(2, 64, 12), new Point(2, 68, 12));
    var front = box("design.ae", "front", new Point(-2, 64, 2), new Point(2, 68, 2));
    var layer = new OutlineLayer();
    layer.use(List.of(back, front));
    var pixel = project(CAMERA, 2, 66.5, 12);
    assertEquals(back.identity(), pick(layer, pixel, SCENE, id -> true));
  }

  @Test
  void anElementWhoseBlocksAreDrawnIsNotPickedByAnOutlineNobodySees() {
    var wall = box("design.ae", "wall", new Point(0, 64, 12), new Point(0, 68, 12));
    var layer = new OutlineLayer();
    layer.use(List.of(wall));
    var pixel = project(CAMERA, 0.5, 66.5, 12.5);
    layer.drawnElements(() -> java.util.Set.of("wall"));
    assertNull(pick(layer, pixel, SCENE, id -> true));
    layer.drawnElements(() -> java.util.Set.of("roof"));
    assertEquals(wall.identity(), pick(layer, pixel, SCENE, id -> true));
  }

  @Test
  void clippedGeometryAndTheHiddenLayerCannotBePicked() {
    var near = box("design.ae", "near", new Point(0, 64, -8), new Point(0, 68, -7));
    var beyond = box("design.ae", "far", new Point(0, 50, 9000), new Point(5, 80, 9001));
    var visible = box("design.ae", "visible", new Point(0, 64, 12), new Point(0, 68, 12));
    var layer = new OutlineLayer();
    var pixel = project(CAMERA, 0.5, 66.5, 12.5);
    layer.use(List.of(near, beyond));
    assertNull(pick(layer, pixel, SCENE, id -> true));
    layer.use(List.of(visible));
    assertEquals(visible.identity(), pick(layer, pixel, SCENE, id -> true));
    assertNull(pick(layer, pixel, new Rectangle(0, 0, 90, HEIGHT), id -> true));
    layer.toggle();
    assertNull(pick(layer, pixel, SCENE, id -> true));
  }

  @Test
  void aSlicePicksTheSmallerInteriorAndOnlyAtTheCutItDraws() {
    var outer = box("design.ae", "outer", new Point(0, 60, 0), new Point(8, 70, 8));
    var inner = box("design.ae", "inner", new Point(2, 64, 2), new Point(4, 66, 4));
    var layer = new OutlineLayer();
    layer.use(List.of(inner, outer));
    var canvas = new Rectangle(40, 40, 260, 260);
    var top = new AffineTransform(20, 0, 0, 20, 60, 60);
    var side = new AffineTransform(20, 0, 0, -20, 60, 1460);
    assertEquals(
        inner.identity(),
        layer.pickSlice(130, 130, top, SliceSource.Plane.LAYER, 65, canvas, id -> true));
    assertEquals(
        outer.identity(),
        layer.pickSlice(130, 130, top, SliceSource.Plane.LAYER, 67, canvas, id -> true));
    assertEquals(
        inner.identity(),
        layer.pickSlice(130, 150, side, SliceSource.Plane.SECTION, 3, canvas, id -> true));
    assertNull(layer.pickSlice(130, 150, side, SliceSource.Plane.SECTION, 9, canvas, id -> true));
  }

  @Test
  void sourceSymbolsDoNotSupplyAnAddressForADuplicatedName() {
    var uri = Path.of("design.ae").toAbsolutePath().toUri();
    var lines =
        DeclaredGeometry.symbolLines(
            uri,
            List.of(
                symbol(uri.toString(), "post", 2),
                symbol(uri.toString(), "road", 7),
                symbol(uri.toString(), "post", 10)));
    assertEquals(Map.of("post", -1, "road", 7), lines);
  }

  private static Map<String, Object> symbol(String uri, String name, long line) {
    return Map.of(
        "name",
        name,
        "location",
        Map.of("uri", uri, "range", Map.of("start", Map.of("line", line))));
  }

  private static Declaration box(String file, String name, Point min, Point max) {
    var shape =
        new Shape(
            new ShapeId("box", -1, null),
            "Box",
            0,
            new MemberValue.BoxValue(new Span(min, max)),
            false,
            false,
            0,
            false);
    return new Declaration(Path.of(file), name, List.of(shape));
  }

  private record Pixel(double x, double y) {}

  private static Pixel project(Camera camera, double x, double y, double z) {
    var matrix = camera.viewProjection((double) WIDTH / HEIGHT, false);
    double w = matrix[3] * x + matrix[7] * y + matrix[11] * z + matrix[15];
    double cx = matrix[0] * x + matrix[4] * y + matrix[8] * z + matrix[12];
    double cy = matrix[1] * x + matrix[5] * y + matrix[9] * z + matrix[13];
    return new Pixel((1 + cx / w) * WIDTH / 2, (1 - cy / w) * HEIGHT / 2);
  }

  private static Identity pick(
      OutlineLayer layer, Pixel pixel, Rectangle clip, Predicate<Identity> addressable) {
    assertTrue(SCENE.contains(pixel.x(), pixel.y()));
    var ray =
        CAMERA.rayThrough(
            2 * pixel.x() / WIDTH - 1, 1 - 2 * pixel.y() / HEIGHT, (double) WIDTH / HEIGHT);
    return layer.pickScene(
        pixel.x(),
        pixel.y(),
        ray,
        CAMERA.viewProjection((double) WIDTH / HEIGHT, false),
        WIDTH,
        HEIGHT,
        clip,
        addressable);
  }
}
