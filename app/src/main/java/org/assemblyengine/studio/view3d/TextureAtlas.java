package org.assemblyengine.studio.view3d;

import java.nio.ByteBuffer;
import java.util.Objects;

/// The textures the meshes' u and v values point into.
///
/// An atlas that grows as tiles name textures keeps one buffer for its whole life and says which
/// rows of it changed, so the renderer sends only those rows to the GPU: the rows above `settled`
/// are final, and the ones from there to `filled` are the ones a new texture may have changed.
///
/// @param fingerprint changes whenever the pixels do, so the renderer uploads the atlas only then
/// @param width the atlas width in pixels
/// @param height the atlas height in pixels
/// @param rgba a direct buffer of `width * height` RGBA pixels, 8 bits a channel, with each
///   texture's own alpha. The shader draws an opaque quad's pixel at an alpha of 128 or more and
///   leaves the rest out, and blends a translucent quad's pixel by its alpha.
/// @param lineage names the atlas that grows through successive fingerprints, which have the same
///   size and keep the settled rows as they were; an atlas with no such history is its own
/// @param settled the rows from the top that no later fingerprint of the lineage changes
/// @param filled the rows from the top that hold any texture, which is where the pixels end
public record TextureAtlas(
    String fingerprint,
    int width,
    int height,
    ByteBuffer rgba,
    String lineage,
    int settled,
    int filled) {
  public TextureAtlas {
    Objects.requireNonNull(fingerprint);
    Objects.requireNonNull(rgba);
    Objects.requireNonNull(lineage);
    if (width <= 0 || height <= 0) throw new IllegalArgumentException("An atlas needs a size.");
    if (!rgba.isDirect()) throw new IllegalArgumentException("An atlas needs a direct buffer.");
    if (rgba.remaining() < (long) width * height * 4) {
      throw new IllegalArgumentException("The buffer is smaller than the atlas.");
    }
    if (settled < 0 || settled > filled || filled > height) {
      throw new IllegalArgumentException("The rows settled and filled do not fit the atlas.");
    }
  }

  /// An atlas that changes whole: every fingerprint is a new picture.
  public TextureAtlas(String fingerprint, int width, int height, ByteBuffer rgba) {
    this(fingerprint, width, height, rgba, fingerprint, 0, height);
  }
}
