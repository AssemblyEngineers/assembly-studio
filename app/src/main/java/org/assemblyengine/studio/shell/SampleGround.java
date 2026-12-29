package org.assemblyengine.studio.shell;

import java.awt.Color;
import java.awt.image.BufferedImage;
import org.jspecify.annotations.Nullable;

/// Lifts the sample's picture off the ground it was rendered on, so Welcome can lay it on the
/// canvas color of the theme it shows.
///
/// The picture is a render of the 3D preview in Dark, so every pixel that is not the pavilion is
/// Dark's canvas color. Those pixels become clear. A pixel on the pavilion's outline is a blend of
/// the pavilion and the ground; it keeps the pavilion's share as its opacity and the pavilion's
/// color as its color, so the outline does not carry a dark fringe onto a light ground.
final class SampleGround {
  // The neighbors a blended outline pixel borrows the pavilion's color from reach this far.
  private static final int REACH = 2;
  // An ARGB pixel's alpha byte at full opacity, so pixels compare by color alone.
  private static final int OPAQUE = 255 << 24;
  // One 8-bit channel of a packed pixel.
  private static final int CHANNEL = 255;

  private SampleGround() {}

  /// A copy of `picture` with `ground` made clear and the outline unblended from it.
  static BufferedImage lift(BufferedImage picture, Color ground) {
    int width = picture.getWidth();
    int height = picture.getHeight();
    int key = ground.getRGB() | OPAQUE;
    var lifted = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        int rgb = picture.getRGB(x, y) | OPAQUE;
        if (rgb == key) continue;
        lifted.setRGB(x, y, edge(picture, x, y, key) ? unblend(picture, x, y, key) : rgb);
      }
    }
    return lifted;
  }

  /// Whether the pixel touches the ground, the only place a blend with it can be.
  private static boolean edge(BufferedImage picture, int x, int y, int key) {
    for (int dy = -1; dy <= 1; dy++) {
      for (int dx = -1; dx <= 1; dx++) {
        if (ground(picture, x + dx, y + dy, key)) return true;
      }
    }
    return false;
  }

  private static boolean ground(BufferedImage picture, int x, int y, int key) {
    return x >= 0
        && y >= 0
        && x < picture.getWidth()
        && y < picture.getHeight()
        && (picture.getRGB(x, y) | OPAQUE) == key;
  }

  /// The pixel as the pavilion's color at the opacity that, laid over the ground, gives the pixel
  /// back. The pavilion's color is the mean of nearby pixels that touch no ground.
  private static int unblend(BufferedImage picture, int x, int y, int key) {
    int rgb = picture.getRGB(x, y);
    var inside = insideMean(picture, x, y, key);
    if (inside == null) return rgb | OPAQUE;
    double[] pixel = channels(rgb);
    double[] floor = channels(key);
    double along = 0;
    double span = 0;
    for (int c = 0; c < 3; c++) {
      along += (pixel[c] - floor[c]) * (inside[c] - floor[c]);
      span += (inside[c] - floor[c]) * (inside[c] - floor[c]);
    }
    // A pavilion color as dark as the ground leaves nothing to measure a share against.
    if (span < 1) return rgb | OPAQUE;
    double alpha = Math.clamp(along / span, 0, 1);
    if (alpha == 0) return 0;
    int argb = (int) Math.round(alpha * CHANNEL) << 24;
    for (int c = 0; c < 3; c++) {
      int value =
          (int) Math.round(Math.clamp(floor[c] + (pixel[c] - floor[c]) / alpha, 0, CHANNEL));
      argb |= value << (16 - 8 * c);
    }
    return argb;
  }

  private static double @Nullable [] insideMean(BufferedImage picture, int x, int y, int key) {
    double[] sum = new double[3];
    int count = 0;
    for (int dy = -REACH; dy <= REACH; dy++) {
      for (int dx = -REACH; dx <= REACH; dx++) {
        int px = x + dx;
        int py = y + dy;
        if (px < 0 || py < 0 || px >= picture.getWidth() || py >= picture.getHeight()) continue;
        if (ground(picture, px, py, key) || edge(picture, px, py, key)) continue;
        double[] near = channels(picture.getRGB(px, py));
        for (int c = 0; c < 3; c++) sum[c] += near[c];
        count++;
      }
    }
    if (count == 0) return null;
    for (int c = 0; c < 3; c++) sum[c] /= count;
    return sum;
  }

  private static double[] channels(int rgb) {
    return new double[] {(rgb >> 16) & CHANNEL, (rgb >> 8) & CHANNEL, rgb & CHANNEL};
  }
}
