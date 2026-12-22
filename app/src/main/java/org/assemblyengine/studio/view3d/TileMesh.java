package org.assemblyengine.studio.view3d;

import java.nio.ByteBuffer;
import java.util.Objects;

/// The quads of one tile, in the layout the renderer uploads as it is.
///
/// A vertex is [#VERTEX_BYTES] bytes, little-endian, at these offsets:
///
/// - 0: x, y and z as signed 16-bit integers in sixty-fourths of a block. x and z are relative to
///   the tile origin in [Bounds]; y is the block height itself.
/// - 6: u and v as unsigned normalized 16-bit values into the texture atlas.
/// - 10: a 16-bit flags word. Bit 0 shaded, bit 1 tinted, bit 2 untextured, bit 6 translucent, bits
///   8 to 15 the shade value, where 255 is full light. [VertexLayout] has the whole word.
/// - 12: the tint as red, green, blue and alpha bytes. Alpha is unused but on the faces of a
///   see-through box ([VertexLayout]); an untextured quad takes its color from the red, green and
///   blue bytes.
///
/// Four vertices make a quad, and the renderer draws it as two triangles from one shared index
/// buffer.
///
/// @param key names the tile across changes, so the renderer replaces or frees it by key
/// @param detail the level of detail the quads were built for
/// @param vertices a direct, little-endian buffer holding `4 * quadCount` vertices from its
///   position to its limit. The renderer only reads it, and only while it uploads.
/// @param quadCount how many quads the buffer holds
/// @param translucentQuads how many of those are translucent, which are the last of them: the
///   opaque quads come first, so the renderer draws one range, then the other
/// @param bounds where the tile sits
public record TileMesh(
    String key,
    int detail,
    ByteBuffer vertices,
    int quadCount,
    int translucentQuads,
    Bounds bounds) {
  /// The bytes of one vertex.
  public static final int VERTEX_BYTES = 16;

  /// Set in the flags word when the shade value applies.
  public static final int SHADED = 1;

  /// Set in the flags word when the tint multiplies the texture.
  public static final int TINTED = 1 << 1;

  /// Set in the flags word when the quad has no texture and the tint is its color.
  public static final int UNTEXTURED = 1 << 2;

  /// A mesh with no translucent quads.
  public TileMesh(String key, int detail, ByteBuffer vertices, int quadCount, Bounds bounds) {
    this(key, detail, vertices, quadCount, 0, bounds);
  }

  public TileMesh {
    Objects.requireNonNull(key);
    Objects.requireNonNull(vertices);
    Objects.requireNonNull(bounds);
    if (!vertices.isDirect()) throw new IllegalArgumentException("A mesh needs a direct buffer.");
    if (quadCount < 0 || vertices.remaining() < (long) quadCount * 4 * VERTEX_BYTES) {
      throw new IllegalArgumentException("The buffer holds fewer than " + quadCount + " quads.");
    }
    if (translucentQuads < 0 || translucentQuads > quadCount) {
      throw new IllegalArgumentException(
          "A mesh cannot have " + translucentQuads + " translucent.");
    }
  }
}
