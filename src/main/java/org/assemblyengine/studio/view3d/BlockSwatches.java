package org.assemblyengine.studio.view3d;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.zip.ZipFile;
import org.assemblyengine.studio.serve.SceneTile;
import org.jspecify.annotations.Nullable;

public final class BlockSwatches implements AutoCloseable {
  private final ZipFile zip;

  public BlockSwatches(Path archive) throws IOException {
    SceneTile.requireRegularFile(archive);
    zip = new ZipFile(archive.toFile());
  }

  public @Nullable BufferedImage image(String name, int size) {
    int colon = name.indexOf(':');
    if (colon < 1) return null;
    String key = name.substring(0, colon + 1) + "block/" + name.substring(colon + 1);
    var image = AtlasBuilder.texture(zip, key);
    if (image == null) image = AtlasBuilder.texture(zip, key + "_top");
    if (image == null || image.getHeight() < image.getWidth()) return null;
    var scaled = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
    var graphics = scaled.createGraphics();
    graphics.drawImage(image, 0, 0, size, size, 0, 0, image.getWidth(), image.getWidth(), null);
    graphics.dispose();
    return scaled;
  }

  @Override
  public void close() throws IOException {
    zip.close();
  }
}
