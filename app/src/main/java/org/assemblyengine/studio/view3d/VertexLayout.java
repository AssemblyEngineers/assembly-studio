package org.assemblyengine.studio.view3d;

/// The bytes of a [TileMesh] vertex, little-endian, 16 to a vertex.
///
/// - Offsets 0, 2 and 4: x, y and z as signed 16-bit integers in sixty-fourths of a block, x and z
///   from the tile origin and y from block row 0.
/// - Offsets 6 and 8: u and v as unsigned 16-bit values normalized into the atlas, where 65535 is
///   its far edge.
/// - Offset 10: the flags, an unsigned 16-bit integer, described below.
/// - Offset 12: red, green, blue and alpha of the tint, 255 each when the quad has none.
///
/// There is no padding: the fields above fill 16 bytes. Tint alpha is 255 and a shader ignores it,
/// except on a face of a see-through box of [HighlightMesh#fill], where it names the way the face
/// looks out. The tint applies only when the tinted flag is set.
///
/// The flags are bit 0 shaded, bit 1 tinted, bit 2 untextured, bits 3 to 5 the mark, bit 6
/// translucent, bit 7 the floor under a tile, and bits 8 to 15 the shade. When bit 0 is set the
/// fragment shader multiplies by shade / 255, and the shade is the brightness of the side the quad
/// faces, worked out from its corners the way the game shades a face. It is 255 for an unshaded
/// quad.
///
/// The tile's `quads.translucent` marks water quads. The renderer draws them after opaque quads,
/// blended with the texture's alpha and with no alpha test, so translucency is a vertex flag,
/// independent of the texture. [MeshBuilder] puts a tile's translucent quads after its opaque ones,
/// so a draw can take either as one range.
///
/// An untextured quad, the tile's texture index -1, has its color in the tint, and the tinted bit
/// is set with it. Its u and v point into a white pixel of the atlas, so a shader that samples
/// anyway gets white.
///
/// The mark is why the quad's cell is in the layer: 0 none, 1 written, 2 in place, 3 held out, 4
/// cleared, 5 in conflict. It rides in the vertex so the design layer is drawn by the same mesh and
/// shader as the world, and a shader that ignores bits 3 to 5 draws the plain scene.
///
/// A vertex whose position does not fit 16 bits cannot be drawn, so [MeshBuilder] leaves out the
/// quad it belongs to and [TileStreamer#droppedQuads] counts it. A block row is `y / 64`, so the
/// rows that fit are -512 to 511, and the world's -64 to 319 is about -4096 to 20416. Only a
/// datapack that lifts the build height past 511 loses quads.
public final class VertexLayout {
  private VertexLayout() {}

  public static final int BYTES_PER_VERTEX = 16;
  public static final int VERTICES_PER_QUAD = 4;
  public static final int BYTES_PER_QUAD = BYTES_PER_VERTEX * VERTICES_PER_QUAD;

  public static final int OFFSET_POSITION = 0;
  public static final int OFFSET_UV = 6;
  public static final int OFFSET_FLAGS = 10;
  public static final int OFFSET_TINT = 12;

  /// The units in a block.
  public static final int UNITS = 64;

  /// The units across a tile.
  public static final int TILE_UNITS = 64 * UNITS;

  public static final int FLAG_SHADED = 1;
  public static final int FLAG_TINTED = 2;
  public static final int FLAG_UNTEXTURED = 4;
  public static final int FLAG_TRANSLUCENT = 1 << 6;

  /// The quad is a floor under a tile, behind what a shell leaves out ([MeshBuilder]). The renderer
  /// draws it in one dark color of the theme, whatever its tint, and a view of the world's faces
  /// leaves it out.
  public static final int FLAG_BACKSTOP = 1 << 7;

  /// Whether the quad whose first vertex starts at byte `quad` of `vertices` is the floor under a
  /// tile. The floor is the view's own and no face of the world, so everything that asks the meshes
  /// where the world is asks this first: a pick, a slice, the ground a drawing starts on and the
  /// ground a view is framed on would otherwise each find the bottom of the world.
  public static boolean isBackstop(java.nio.ByteBuffer vertices, int quad) {
    return (vertices.getShort(quad + OFFSET_FLAGS) & FLAG_BACKSTOP) != 0;
  }

  public static final int MARK_SHIFT = 3;
  public static final int MARK_MASK = 0b111 << MARK_SHIFT;
  public static final int SHADE_SHIFT = 8;

  /// The flags of a quad.
  ///
  /// @param kinds any of [#FLAG_SHADED], [#FLAG_TINTED], [#FLAG_UNTEXTURED] and [#FLAG_TRANSLUCENT]
  public static int flags(int kinds, int mark, int shade) {
    return kinds | ((mark << MARK_SHIFT) & MARK_MASK) | ((shade & 0xff) << SHADE_SHIFT);
  }

  /// The mark in `flags`.
  public static int mark(int flags) {
    return (flags & MARK_MASK) >>> MARK_SHIFT;
  }

  /// The shade in `flags`.
  public static int shade(int flags) {
    return (flags >>> SHADE_SHIFT) & 0xff;
  }
}
