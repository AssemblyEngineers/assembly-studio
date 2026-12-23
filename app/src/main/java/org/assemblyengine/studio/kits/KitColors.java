package org.assemblyengine.studio.kits;

import java.awt.Color;
import org.assemblyengine.studio.theme.StudioTheme;

/// The one place that chooses the color of each paint in the palette of a kit Studio reads itself,
/// and the ink of the letter drawn on it.
final class KitColors {
  // The theme has this many paint colors, one for each letter a legend can give.
  private static final int PAINT_COLORS = 26;

  private KitColors() {}

  /// The token for the paint at `index` in palette order, which is the roles in file order and then
  /// the braces. The place in the file is all that decides a color, so a kit looks the same in
  /// every session with nothing stored. A role added in the middle moves the colors of the paints
  /// after it, which is accepted. A kit with more roles and braces than the theme has colors
  /// repeats them, and can letter only 26 of them.
  static String token(int index) {
    return "kit-paint-" + (index % PAINT_COLORS + 1);
  }

  /// The letter's color on `fill`: the dark or the light ink, whichever contrasts more.
  static Color ink(Color fill) {
    var dark = StudioTheme.color("kit-paint-letter-dark");
    var light = StudioTheme.color("kit-paint-letter-light");
    return contrast(fill, dark) >= contrast(fill, light) ? dark : light;
  }

  /// The contrast ratio of two colors, as WCAG defines it.
  static double contrast(Color first, Color second) {
    double a = luminance(first);
    double b = luminance(second);
    return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
  }

  private static double luminance(Color color) {
    return 0.2126 * linear(color.getRed())
        + 0.7152 * linear(color.getGreen())
        + 0.0722 * linear(color.getBlue());
  }

  private static double linear(int channel) {
    double value = channel / 255.0;
    return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
  }
}
