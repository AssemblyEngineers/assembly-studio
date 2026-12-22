package org.assemblyengine.studio.quality;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.util.List;
import java.util.Locale;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.theme.Tokens;
import org.junit.jupiter.api.Test;

class ThemeContrastTest {
  private static final Tokens TOKENS = Tokens.get();
  private static final List<String> INTERFACE_SURFACES =
      List.of(
          "surface-base",
          "surface-panel",
          "surface-editor",
          "surface-header",
          "surface-raised",
          "surface-hover",
          "surface-pressed",
          "surface-selected",
          "surface-selected-base",
          "surface-selected-focus");

  @Test
  void enabledTextRemainsReadableOnRestingAndInteractiveSurfaces() {
    for (var foreground : List.of("text-primary", "text-secondary", "text-muted")) {
      assertReadable(foreground, INTERFACE_SURFACES);
    }
  }

  @Test
  void semanticTextRemainsReadableInContentDialogsAndItsOwnBanner() {
    for (var severity : List.of("danger", "warning", "success")) {
      var surfaces = new java.util.ArrayList<>(INTERFACE_SURFACES);
      surfaces.add(severity + "-bg");
      assertReadable(severity + "-text", surfaces);
    }
    var linkSurfaces = new java.util.ArrayList<>(INTERFACE_SURFACES);
    linkSurfaces.addAll(List.of("info-bg", "warning-bg"));
    assertReadable("accent-text", linkSurfaces);
  }

  /// The fill is the only mark besides the icon's color, so it has to stand out from the base. The
  /// surface-selected fill does not in Light, where the two differ by 1.01:1.
  @Test
  void aSelectedButtonOnTheBaseStandsOutFromItInEveryTheme() {
    for (var theme : Theme.values()) {
      double ratio =
          contrast(
              TOKENS.color("surface-selected-base", theme), TOKENS.color("surface-base", theme));
      assertTrue(ratio >= 1.2, () -> theme.id() + " selected fill on base is " + ratio + ":1");
    }
  }

  @Test
  void filledActionsKeepReadableLabelsInEveryTheme() {
    assertReadable("on-accent", List.of("accent-fill", "accent-fill-hover", "danger-fill"));
  }

  @Test
  void earthworkOverlayMarksContrastWithTheCanvasInEveryTheme() {
    for (var theme : Theme.values()) {
      for (var name : List.of("earth-cut", "earth-fill")) {
        var ink = TOKENS.color(name, theme);
        var canvas = TOKENS.color("surface-canvas", theme);
        assertTrue(contrast(ink, canvas) >= 3.0, name + " on " + theme.id() + " canvas");
      }
    }
  }

  @Test
  void contrastUsesLinearSrgbRatherThanEncodedChannelValues() {
    assertEquals(21.0, contrast(Color.BLACK, Color.WHITE), 0.000001);
    assertEquals(1.0, contrast(Color.GRAY, Color.GRAY), 0.000001);
    assertEquals(3.94944, contrast(Color.GRAY, Color.WHITE), 0.00001);
  }

  private static void assertReadable(String foreground, List<String> backgrounds) {
    for (var theme : Theme.values()) {
      double minimum = theme == Theme.HIGH_CONTRAST ? 7.0 : 4.5;
      for (var background : backgrounds) {
        var ink = TOKENS.color(foreground, theme);
        var surface = TOKENS.color(background, theme);
        assertEquals(
            255, ink.getAlpha(), foreground + " must be opaque for this contrast contract");
        assertEquals(
            255, surface.getAlpha(), background + " must be opaque for this contrast contract");
        double ratio = contrast(ink, surface);
        assertTrue(
            ratio >= minimum,
            () ->
                String.format(
                    Locale.ROOT,
                    "%s: %s on %s is %.3f:1, below %.1f:1",
                    theme.id(),
                    foreground,
                    background,
                    ratio,
                    minimum));
      }
    }
  }

  private static double contrast(Color foreground, Color background) {
    double first = luminance(foreground);
    double second = luminance(background);
    return (Math.max(first, second) + 0.05) / (Math.min(first, second) + 0.05);
  }

  private static double luminance(Color color) {
    return 0.2126 * linear(color.getRed())
        + 0.7152 * linear(color.getGreen())
        + 0.0722 * linear(color.getBlue());
  }

  private static double linear(int channel) {
    double encoded = channel / 255.0;
    return encoded <= 0.04045 ? encoded / 12.92 : Math.pow((encoded + 0.055) / 1.055, 2.4);
  }
}
