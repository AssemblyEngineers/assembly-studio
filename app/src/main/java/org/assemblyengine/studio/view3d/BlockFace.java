package org.assemblyengine.studio.view3d;

import java.util.Map;
import java.util.Objects;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// One face of a block's model, in the numbers a scene tile gives a quad.
///
/// @param texture the texture as `namespace:path`, or null for a face of one flat color
/// @param tintIndex the model's `tintindex`, or -1 for a face that takes no color
/// @param shade whether the light of the side the face looks toward falls on it
/// @param cull the side a neighbor hides the face against, or null for a face that always shows
/// @param numbers for each of four vertices x, y and z in sixty-fourths of a block from the cell's
///   corner, and u and v in sixty-fourths of a model unit
record BlockFace(
    @Nullable String texture,
    int tintIndex,
    boolean shade,
    @Nullable BlockSide cull,
    int[] numbers) {
  /// The width of a cell in the units of a vertex.
  static final int CELL = 64;

  private static final int NUMBERS = 5;
  private static final int CORNERS = 4;
  private static final double MODEL = 16;
  private static final double POSITION_UNITS = 4;
  private static final double TEXTURE_UNITS = 64;
  private static final double QUARTER = 90;

  /// A side of a plain cube, which stands for a block with no model.
  static BlockFace plain(BlockSide side) {
    var out = new int[CORNERS * NUMBERS];
    for (int k = 0; k < CORNERS; k++)
      for (int axis = 0; axis < 3; axis++) out[NUMBERS * k + axis] = side.far(k, axis) ? CELL : 0;
    return new BlockFace(null, 0, true, side, out);
  }

  /// The face `side` of an element of a model, placed by the block state's quarter turns.
  static BlockFace of(
      BlockSide side,
      Map<String, @Nullable Object> element,
      Map<String, @Nullable Object> face,
      String texture,
      BlockStateFile.Choice turn) {
    var from = numbers(element.get("from"));
    var to = numbers(element.get("to"));
    var uv = face.containsKey("uv") ? numbers(face.get("uv")) : defaultUv(side, from, to);
    int textureTurn = (int) (number(face.getOrDefault("rotation", 0L)) / QUARTER);
    var out = new int[CORNERS * NUMBERS];
    for (int k = 0; k < CORNERS; k++) {
      var point = new double[3];
      for (int axis = 0; axis < 3; axis++) point[axis] = side.far(k, axis) ? to[axis] : from[axis];
      if (element.get("rotation") instanceof Map<?, ?> rotation)
        turnElement(point, Json.object(rotation));
      turnBlock(point, turn);
      for (int axis = 0; axis < 3; axis++)
        out[NUMBERS * k + axis] = rounded(point[axis] * POSITION_UNITS);
      // A face's texture runs down its first edge and turns by whole corners.
      int corner = (k + textureTurn) % CORNERS;
      out[NUMBERS * k + 3] = rounded((corner < 2 ? uv[0] : uv[2]) * TEXTURE_UNITS);
      out[NUMBERS * k + 4] = rounded((corner == 0 || corner == 3 ? uv[1] : uv[3]) * TEXTURE_UNITS);
    }
    return new BlockFace(
        texture,
        (int) number(face.getOrDefault("tintindex", -1L)),
        !Boolean.FALSE.equals(element.get("shade")),
        cull(face, turn),
        out);
  }

  private static @Nullable BlockSide cull(
      Map<String, @Nullable Object> face, BlockStateFile.Choice turn) {
    if (!(face.get("cullface") instanceof String named)) return null;
    for (var side : BlockSide.values())
      if (side.name().equalsIgnoreCase(named))
        return side.turned(turn.quartersX(), turn.quartersY());
    return null;
  }

  /// Whether the face covers the whole of a side of its cell, so that an opaque one hides what lies
  /// beyond it.
  boolean covers(BlockSide side) {
    int across = side.dx != 0 ? 0 : side.dy != 0 ? 1 : 2;
    int plane = side.dx + side.dy + side.dz > 0 ? CELL : 0;
    for (int axis = 0; axis < 3; axis++) {
      int least = Integer.MAX_VALUE;
      int most = Integer.MIN_VALUE;
      for (int k = 0; k < CORNERS; k++) {
        least = Math.min(least, numbers[NUMBERS * k + axis]);
        most = Math.max(most, numbers[NUMBERS * k + axis]);
      }
      if (axis == across ? least != plane || most != plane : least > 0 || most < CELL) return false;
    }
    return true;
  }

  /// The part of a texture a face takes when the model gives no `uv`: where the face lies in the
  /// cell.
  private static double[] defaultUv(BlockSide side, double[] from, double[] to) {
    return switch (side) {
      case DOWN -> new double[] {from[0], MODEL - to[2], to[0], MODEL - from[2]};
      case UP -> new double[] {from[0], from[2], to[0], to[2]};
      case NORTH -> new double[] {MODEL - to[0], MODEL - to[1], MODEL - from[0], MODEL - from[1]};
      case SOUTH -> new double[] {from[0], MODEL - to[1], to[0], MODEL - from[1]};
      case WEST -> new double[] {from[2], MODEL - to[1], to[2], MODEL - from[1]};
      case EAST -> new double[] {MODEL - to[2], MODEL - to[1], MODEL - from[2], MODEL - from[1]};
    };
  }

  /// Turns a point about the element's own axis. Taking the other two axes in the order that
  /// follows it (y and z for x, z and x for y, x and y for z) lets one formula serve all three.
  private static void turnElement(double[] point, Map<String, @Nullable Object> rotation) {
    int axis =
        "xyz"
            .indexOf(
                ((String) Objects.requireNonNull(rotation.get("axis")))
                    .toLowerCase(java.util.Locale.ROOT));
    if (axis < 0) throw new IllegalArgumentException("Not an axis: " + rotation.get("axis"));
    int u = (axis + 1) % 3;
    int v = (axis + 2) % 3;
    var origin = numbers(rotation.get("origin"));
    double angle = Math.toRadians(number(Objects.requireNonNull(rotation.get("angle"))));
    double scale = Boolean.TRUE.equals(rotation.get("rescale")) ? 1 / Math.cos(angle) : 1;
    double fromU = point[u] - origin[u];
    double fromV = point[v] - origin[v];
    point[u] = origin[u] + scale * (fromU * Math.cos(angle) - fromV * Math.sin(angle));
    point[v] = origin[v] + scale * (fromU * Math.sin(angle) + fromV * Math.cos(angle));
  }

  private static void turnBlock(double[] point, BlockStateFile.Choice turn) {
    for (int i = 0; i < turn.quartersX(); i++) {
      double y = point[1];
      point[1] = point[2];
      point[2] = MODEL - y;
    }
    for (int i = 0; i < turn.quartersY(); i++) {
      double x = point[0];
      point[0] = MODEL - point[2];
      point[2] = x;
    }
  }

  private static double[] numbers(@Nullable Object value) {
    var items = Json.array(Objects.requireNonNull(value));
    return items.stream().mapToDouble(BlockFace::number).toArray();
  }

  private static double number(Object value) {
    return ((Number) value).doubleValue();
  }

  private static int rounded(double value) {
    return (int) Math.floor(value + 0.5);
  }
}
