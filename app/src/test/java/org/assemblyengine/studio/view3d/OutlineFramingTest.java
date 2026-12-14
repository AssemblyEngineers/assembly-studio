package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.ElementShapes.Shape;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeKind;
import org.junit.jupiter.api.Test;

/// What the first 3D view fits, taken from the numbers in the Earthworks fixture's `grade.ae`: Area
/// 1 runs from 4, -64, 4 to 10, -56, 10, Pad 1 is a footprint at level -60, and the berm is a hill
/// outline whose three points all write Y 0, sixty-one blocks above ground at Y -61. The engine
/// reads only x and z of a landform's points, so that height means nothing to the work.
class OutlineFramingTest {
  /// The fixture's site bounds, from `site.ae`.
  static final Span SITE = new Span(new Point(0, -64, 0), new Point(15, 8, 15));

  static List<OutlineLayer.Declaration> fixtureDeclarations() {
    var area =
        new Shape(
            new ShapeId("areas", 0, "box"),
            ShapeKind.BOX,
            "Area 1",
            0,
            new MemberValue.BoxValue(new Span(new Point(4, -64, 4), new Point(10, -56, 10))),
            false,
            false,
            -64,
            false);
    var pad =
        new Shape(
            new ShapeId("pads", 0, "box"),
            ShapeKind.BOX,
            "Pad 1",
            0,
            new MemberValue.BoxValue(new Span(new Point(6, -64, 6), new Point(7, -56, 7))),
            false,
            true,
            -60,
            true);
    var berm =
        new Shape(
            new ShapeId("points", -1, null),
            ShapeKind.POINTS,
            "Berm",
            0,
            new MemberValue.PositionsValue(
                List.of(new Point(4, 0, 4), new Point(8, 0, 4), new Point(7, 0, 8))),
            true,
            false,
            0,
            false);
    return List.of(
        new OutlineLayer.Declaration(null, "grade", List.of(area, pad)),
        new OutlineLayer.Declaration(null, "berm", List.of(berm)));
  }

  /// Where the blocks of `box` land on a pane of this size, as left, right, top and bottom pixels,
  /// or null when any corner is behind the camera.
  static double[] projected(Camera camera, int width, int height, SliceSource.Extent box) {
    var m = camera.viewProjection((double) width / height);
    double left = Double.MAX_VALUE, right = -Double.MAX_VALUE;
    double top = Double.MAX_VALUE, bottom = -Double.MAX_VALUE;
    for (int corner = 0; corner < 8; corner++) {
      double x = (corner & 1) == 0 ? box.minX() : box.maxX() + 1.0;
      double y = (corner & 2) == 0 ? box.minY() : box.maxY() + 1.0;
      double z = (corner & 4) == 0 ? box.minZ() : box.maxZ() + 1.0;
      double depth = m[3] * x + m[7] * y + m[11] * z + m[15];
      if (depth <= 0) return null;
      double px = (1 + (m[0] * x + m[4] * y + m[8] * z + m[12]) / depth) * width / 2;
      double py = (1 - (m[1] * x + m[5] * y + m[9] * z + m[13]) / depth) * height / 2;
      left = Math.min(left, px);
      right = Math.max(right, px);
      top = Math.min(top, py);
      bottom = Math.max(bottom, py);
    }
    return new double[] {left, right, top, bottom};
  }

  private static OutlineLayer layer(List<OutlineLayer.Declaration> declarations) {
    var layer = new OutlineLayer();
    layer.siteBounds(SITE);
    layer.use(declarations);
    return layer;
  }

  @Test
  void anOutlineWrittenSixtyBlocksAboveTheGroundDoesNotRaiseTheFrame() {
    var extent = layer(fixtureDeclarations()).framingExtent();
    assertEquals(new SliceSource.Extent(4, -64, 4, 10, -56, 10), extent);
  }

  @Test
  void anOutlineWidensTheFrameSidewaysButNeverInHeight() {
    var area = fixtureDeclarations().getFirst();
    var wide =
        new Shape(
            new ShapeId("points", -1, null),
            ShapeKind.POINTS,
            "Ridge",
            0,
            new MemberValue.PositionsValue(List.of(new Point(1, 40, 2), new Point(14, -90, 13))),
            false,
            false,
            0,
            false);
    var extent =
        layer(List.of(area, new OutlineLayer.Declaration(null, "ridge", List.of(wide))))
            .framingExtent();
    assertEquals(new SliceSource.Extent(1, -64, 2, 14, -56, 13), extent);
  }

  @Test
  void anOutlineAloneSetsTheHeightOfItsOwnFrame() {
    var berm = fixtureDeclarations().getLast();
    assertEquals(new SliceSource.Extent(4, 0, 4, 8, 0, 8), layer(List.of(berm)).framingExtent());
  }

  @Test
  void aFootprintFramesAtItsLevelNotTheSitesWholeColumn() {
    var pad =
        new OutlineLayer.Declaration(
            null, "pad", List.of(fixtureDeclarations().get(0).values().get(1)));
    var extent = layer(List.of(pad)).framingExtent();
    assertEquals(new SliceSource.Extent(6, -60, 6, 7, -60, 7), extent);
    assertTrue(extent.maxY() - extent.minY() < SITE.max().y() - SITE.min().y());
  }
}
