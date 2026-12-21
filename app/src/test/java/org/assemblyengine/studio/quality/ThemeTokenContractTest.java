package org.assemblyengine.studio.quality;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.theme.Tokens;
import org.junit.jupiter.api.Test;

class ThemeTokenContractTest {
  @Test
  void compactIslandsKeepOneSharedDensityAcrossThemes() {
    var expected =
        Map.ofEntries(
            Map.entry("radius-md", 6),
            Map.entry("radius-lg", 12),
            Map.entry("pane-gap", 6),
            Map.entry("pane-line", 1),
            Map.entry("pane-grab", 8),
            Map.entry("header-height", 32),
            Map.entry("toolbar-height", 40),
            Map.entry("control-height", 28),
            Map.entry("control-height-compact", 24),
            Map.entry("row-height", 26),
            Map.entry("row-height-compact", 24),
            Map.entry("toolbar-button", 28),
            Map.entry("stripe-width", 40),
            Map.entry("space-12", 12),
            Map.entry("space-16", 16));
    expected.forEach((name, value) -> assertEquals(value.intValue(), Tokens.get().px(name), name));
    assertEquals(13, Tokens.get().type("ui-body").size());

    var root = tokenDocument();
    for (var group : new String[] {"spacing", "radius", "size", "stroke"}) {
      for (var value : Json.array(Json.object(root.get(group)).get("tokens"))) {
        var token = Json.object(value);
        assertTrue(
            token.get("value") instanceof String,
            () -> token.get("name") + " must not vary by theme");
      }
    }
  }

  @Test
  void quietPaneHeadersShareThePanelSurfaceInEveryTheme() {
    for (var theme : Theme.values()) {
      assertEquals(
          Tokens.get().color("surface-panel", theme),
          Tokens.get().color("surface-header", theme),
          theme.id());
    }
  }

  @Test
  void interfaceColorsHaveExplicitValuesAndEngineRenderColorsStayFixed() {
    var colors = Json.object(tokenDocument().get("color"));
    for (var value : Json.array(colors.get("tokens"))) {
      var token = Json.object(value);
      var name = (String) token.get("name");
      var themes = Json.object(token.get("value"));
      boolean engineColor = name.startsWith("render-") || name.equals("overlay-halo");
      if (engineColor) {
        for (var theme : Theme.values()) {
          assertEquals(Tokens.get().color(name, Theme.DARK), Tokens.get().color(name, theme), name);
        }
      } else {
        for (var theme : Theme.values()) {
          assertTrue(themes.containsKey(theme.id()), name + " has no " + theme.id() + " value");
        }
      }
    }
  }

  @Test
  void earthworkHuesAreSeparateFromExistingOverlayHues() {
    var tokens = Tokens.get();
    var overlays =
        List.of(
            "cad-axis-x",
            "cad-axis-y",
            "cad-axis-z",
            "cad-selection",
            "cad-hover",
            "cad-snap",
            "cad-plan-write",
            "cad-plan-held",
            "cad-protection",
            "cad-conflict",
            "cad-plan-confirm",
            "render-tint-write",
            "render-tint-confirm",
            "render-tint-conflict",
            "render-tint-protected",
            "render-unknown");
    for (var theme : Theme.values()) {
      var cut = hue(tokens.color("earth-cut", theme));
      var fill = hue(tokens.color("earth-fill", theme));
      assertTrue(hueDistance(cut, fill) >= 15, theme.id());
      for (var overlay : overlays) {
        var hue = hue(tokens.color(overlay, theme));
        assertTrue(hueDistance(hue, cut) >= 15, theme.id() + " cut vs " + overlay);
        assertTrue(hueDistance(hue, fill) >= 15, theme.id() + " fill vs " + overlay);
      }
    }
  }

  @Test
  void takenCellsHueIsSeparateFromEveryOtherOverlayAndRoleHue() {
    var tokens = Tokens.get();
    var others =
        List.of(
            "cad-axis-x",
            "cad-axis-y",
            "cad-axis-z",
            "cad-selection",
            "cad-hover",
            "cad-snap",
            "cad-plan-write",
            "cad-plan-clear",
            "cad-plan-held",
            "cad-protection",
            "cad-conflict",
            "cad-plan-confirm",
            "cad-role-1",
            "cad-role-2",
            "cad-role-3",
            "cad-role-4",
            "cad-role-5",
            "cad-role-6",
            "earth-cut",
            "earth-fill",
            "render-tint-write",
            "render-tint-confirm",
            "render-tint-conflict",
            "render-tint-protected",
            "render-unknown");
    for (var theme : Theme.values()) {
      var taken = hue(tokens.color("cad-plan-taken", theme));
      for (var other : others) {
        var distance = hueDistance(taken, hue(tokens.color(other, theme)));
        assertTrue(distance >= 20, theme.id() + " taken vs " + other + ": " + distance);
      }
    }
  }

  private static float hue(Color color) {
    return Color.RGBtoHSB(color.getRed(), color.getGreen(), color.getBlue(), null)[0] * 360;
  }

  private static float hueDistance(float first, float second) {
    var distance = Math.abs(first - second);
    return Math.min(distance, 360 - distance);
  }

  private static Map<String, Object> tokenDocument() {
    return Json.object(
        Json.read(
            Path.of(
                System.getProperty("studio.root"),
                "app/src/main/resources/org/assemblyengine/studio/theme/tokens.json")));
  }
}
