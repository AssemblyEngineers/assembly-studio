package org.assemblyengine.studio.kits;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.util.stream.IntStream;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.theme.Tokens;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// The 26 paint colors of `tokens.json`: how far apart they are, and how their letters read.
///
/// Distance is the straight line between two colors in OKLab, where about 0.02 is the least step an
/// eye can tell. The colors were chosen by a search that moves them apart, with the first six held
/// at the shape colors so that a small kit looks as shapes do. So there are two floors. Any pair
/// with a color past the sixth, or with a ground the grid draws, is at least seven such steps
/// apart, which is what the search reached. A pair of the first six is as close as the shape colors
/// already are. Each floor is the least distance reached in that theme, rounded down, so a change
/// that brings two paints nearer fails.
class KitColorsTest {
  private static final int PAINTS = 26;
  private static final int SHAPE_COLORS = 6;

  @ParameterizedTest
  @CsvSource({"DARK, 0.073, 0.159", "LIGHT, 0.068, 0.153", "HIGH_CONTRAST, 0.097, 0.164"})
  void paintsStayApartFromEachOtherAndFromTheGround(
      Theme theme, double amongShapeColors, double anyOther) {
    var colors =
        IntStream.range(0, PAINTS).mapToObj(index -> color(KitColors.token(index), theme)).toList();
    var grounds = new Color[] {color("surface-panel", theme), color("surface-base", theme)};
    for (int i = 0; i < PAINTS; i++) {
      for (int j = i + 1; j < PAINTS; j++) {
        var floor = j < SHAPE_COLORS ? amongShapeColors : anyOther;
        var apart = distance(colors.get(i), colors.get(j));
        assertTrue(apart >= floor, "paints " + (i + 1) + " and " + (j + 1) + ": " + apart);
      }
      for (var ground : grounds) {
        var apart = distance(colors.get(i), ground);
        assertTrue(apart >= anyOther, "paint " + (i + 1) + " and the ground: " + apart);
      }
    }
  }

  @Test
  void theFirstSixAreTheShapeColorsAndTheRestAlternateInLightness() {
    for (var theme : Theme.values()) {
      for (int i = 0; i < SHAPE_COLORS; i++)
        assertEquals(color("cad-role-" + (i + 1), theme), color(KitColors.token(i), theme));
      for (int i = SHAPE_COLORS; i < PAINTS - 1; i++) {
        var step =
            Math.abs(
                oklab(color(KitColors.token(i), theme))[0]
                    - oklab(color(KitColors.token(i + 1), theme))[0]);
        assertTrue(step >= 0.15, theme.id() + " paints " + (i + 1) + " and " + (i + 2));
      }
    }
  }

  @Test
  void theLetterReadsOnEveryPaintInEveryTheme() throws Exception {
    for (var theme : Theme.values())
      onEdt(() -> {
        StudioTheme.install(theme);
        for (int i = 0; i < PAINTS; i++) {
          var paint = color(KitColors.token(i), theme);
          var contrast = KitColors.contrast(paint, KitColors.ink(paint));
          // The WCAG floor for text of this size.
          assertTrue(contrast >= 4.5, theme.id() + " paint " + (i + 1) + ": " + contrast);
        }
        return null;
      });
  }

  @Test
  void aKitPastTheColorsStartsThemAgain() {
    assertEquals("kit-paint-1", KitColors.token(0));
    assertEquals("kit-paint-26", KitColors.token(25));
    assertEquals("kit-paint-1", KitColors.token(26));
  }

  private static Color color(String token, Theme theme) {
    return Tokens.get().color(token, theme);
  }

  private static double distance(Color first, Color second) {
    var a = oklab(first);
    var b = oklab(second);
    return Math.sqrt(
        Math.pow(a[0] - b[0], 2) + Math.pow(a[1] - b[1], 2) + Math.pow(a[2] - b[2], 2));
  }

  private static double[] oklab(Color color) {
    double r = linear(color.getRed());
    double g = linear(color.getGreen());
    double b = linear(color.getBlue());
    double l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b);
    double m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b);
    double s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);
    return new double[] {
      0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
      1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
      0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s
    };
  }

  private static double linear(int channel) {
    double value = channel / 255.0;
    return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
  }
}
