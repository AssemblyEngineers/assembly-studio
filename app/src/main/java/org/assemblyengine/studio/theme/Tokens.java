package org.assemblyengine.studio.theme;

import java.awt.Color;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// The design system's tokens, read from the `tokens.json` the Assembly Studio design system
/// publishes.
///
/// Components ask for a token by its name, so a change to the system is a change to that one file.
/// The file is read once, when the class loads, and a file that is missing or malformed fails the
/// class load rather than surfacing later as a missing token.
public final class Tokens {
  // The groups of tokens.json whose values are lengths written in px. It must stay above
  // INSTANCE, because loading the instance reads it during class initialization.
  private static final String[] PIXEL_GROUPS = {"spacing", "radius", "size", "stroke"};

  private static final Pattern RGB_SHADOW =
      Pattern.compile("rgba\\((\\d+),\\s*(\\d+),\\s*(\\d+),\\s*([\\d.]+)\\)");

  private static final Tokens INSTANCE = load();

  private final Map<String, Map<Theme, Color>> colors;
  private final Map<String, Integer> pixels;
  private final Map<String, Integer> durations;
  private final Map<String, float[]> curves;
  private final Map<String, TypeStyle> typeStyles;
  private final Map<String, Map<Theme, Shadow>> shadows;

  private Tokens(
      Map<String, Map<Theme, Color>> colors,
      Map<String, Integer> pixels,
      Map<String, Integer> durations,
      Map<String, float[]> curves,
      Map<String, TypeStyle> typeStyles,
      Map<String, Map<Theme, Shadow>> shadows) {
    this.colors = colors;
    this.pixels = pixels;
    this.durations = durations;
    this.curves = curves;
    this.typeStyles = typeStyles;
    this.shadows = shadows;
  }

  public record TypeStyle(String family, int size, int weight) {}

  public record Shadow(int x, int y, int blur, int spread, Color color) {}

  public TypeStyle type(String name) {
    return Objects.requireNonNull(typeStyles.get(name), () -> "no type token " + name);
  }

  /// The tokens of the bundled `tokens.json`.
  public static Tokens get() {
    return INSTANCE;
  }

  /// The color a token names in a theme.
  ///
  /// A token with no value for the theme uses dark's, which is how a token with no high contrast
  /// value falls back.
  ///
  /// @throws IllegalArgumentException if no color token has that name
  public Color color(String name, Theme theme) {
    var values = colors.get(name);
    if (values == null) {
      throw new IllegalArgumentException("no color token " + name);
    }

    // Every color in the bundled file has a dark value.
    return Objects.requireNonNull(values.getOrDefault(theme, values.get(Theme.DARK)), name);
  }

  /// A spacing, size, radius or stroke token in pixels at 100% scale.
  ///
  /// @throws NullPointerException if no such token has that name
  public int px(String name) {
    return Objects.requireNonNull(pixels.get(name), () -> "no size token " + name);
  }

  /// A duration token in milliseconds.
  public int millis(String name) {
    return Objects.requireNonNull(durations.get(name), () -> "no duration token " + name);
  }

  /// The control points of a `cubic-bezier` easing curve token, as `x1, y1, x2, y2`.
  ///
  /// @throws NullPointerException if no curve token has that name
  public float[] curve(String name) {
    return Objects.requireNonNull(curves.get(name), () -> "no curve token " + name).clone();
  }

  /// The names of every color token, in no particular order.
  public Iterable<String> colorNames() {
    return colors.keySet();
  }

  /// The elevation treatment in the given theme, including a spread-only outline if specified.
  public Shadow shadow(String name, Theme theme) {
    // Loading gives each shadow a value for every theme.
    var byTheme = Objects.requireNonNull(shadows.get(name), () -> "no shadow token " + name);
    return Objects.requireNonNull(byTheme.get(theme), name);
  }

  // The bundled file has these. A build whose file lacks one fails as the class loads.
  private static Object required(Map<String, @Nullable Object> fields, String key) {
    return Objects.requireNonNull(fields.get(key), () -> "tokens.json has no " + key);
  }

  private static Tokens load() {
    var root = Json.object(Objects.requireNonNull(Json.parse(resource("tokens.json"))));

    return new Tokens(
        Map.copyOf(loadColors(root)),
        Map.copyOf(loadPixels(root)),
        Map.copyOf(loadDurations(root)),
        Map.copyOf(loadCurves(root)),
        Map.copyOf(loadTypes(root)),
        Map.copyOf(loadShadows(root)));
  }

  private static Map<String, Integer> loadDurations(Map<String, @Nullable Object> root) {
    var durations = new HashMap<String, Integer>();
    for (var token : Json.array(required(Json.object(required(root, "motion")), "tokens"))) {
      var fields = Json.object(Objects.requireNonNull(token));
      var value = (String) required(fields, "value");
      if (!value.endsWith("ms")) throw new IllegalArgumentException("Invalid duration " + value);
      durations.put(
          (String) fields.get("name"), Integer.parseInt(value.substring(0, value.length() - 2)));
    }
    return durations;
  }

  // A curve is written as CSS writes one, so the design exports and Studio read the same value.
  private static Map<String, float[]> loadCurves(Map<String, @Nullable Object> root) {
    var curves = new HashMap<String, float[]>();
    var motion = Json.object(required(root, "motion"));
    if (!motion.containsKey("curves")) return curves;
    for (var token : Json.array(required(motion, "curves"))) {
      var fields = Json.object(Objects.requireNonNull(token));
      var value = ((String) required(fields, "value")).strip();
      if (!value.startsWith("cubic-bezier(") || !value.endsWith(")"))
        throw new IllegalArgumentException("Invalid curve " + value);
      var parts = value.substring("cubic-bezier(".length(), value.length() - 1).split(",");
      if (parts.length != 4) throw new IllegalArgumentException("Invalid curve " + value);
      var points = new float[4];
      for (int i = 0; i < 4; i++) points[i] = Float.parseFloat(parts[i].strip());
      curves.put((String) fields.get("name"), points);
    }
    return curves;
  }

  private static Map<String, TypeStyle> loadTypes(Map<String, @Nullable Object> root) {
    var styles = new HashMap<String, TypeStyle>();
    for (var group : Json.array(required(Json.object(required(root, "type")), "groups"))) {
      var fields = Json.object(Objects.requireNonNull(group));
      for (var style : Json.array(required(fields, "styles"))) {
        var entry = Json.object(Objects.requireNonNull(style));
        var size = (String) required(entry, "fontSize");
        styles.put(
            (String) entry.get("name"),
            new TypeStyle(
                (String) required(fields, "family"),
                Integer.parseInt(size.replace("px", "")),
                ((Number) required(entry, "fontWeight")).intValue()));
      }
    }
    return styles;
  }

  private static Map<String, Map<Theme, Color>> loadColors(Map<String, @Nullable Object> root) {
    var colors = new HashMap<String, Map<Theme, Color>>();

    for (var token : Json.array(required(Json.object(required(root, "color")), "tokens"))) {
      var fields = Json.object(Objects.requireNonNull(token));
      var values = Json.object(required(fields, "value"));
      var byTheme = new HashMap<Theme, Color>();

      for (var theme : Theme.values()) {
        var hex = (String) values.get(theme.id());
        if (hex != null) {
          byTheme.put(theme, parseColor(hex));
        }
      }

      colors.put((String) fields.get("name"), Map.copyOf(byTheme));
    }

    return colors;
  }

  private static Map<String, Integer> loadPixels(Map<String, @Nullable Object> root) {
    var pixels = new HashMap<String, Integer>();

    for (var group : PIXEL_GROUPS) {
      for (var token : Json.array(required(Json.object(required(root, group)), "tokens"))) {
        var fields = Json.object(Objects.requireNonNull(token));
        var value = (String) required(fields, "value");
        pixels.put((String) fields.get("name"), Integer.parseInt(value.replace("px", "")));
      }
    }

    return pixels;
  }

  private static Map<String, Map<Theme, Shadow>> loadShadows(Map<String, @Nullable Object> root) {
    var shadows = new HashMap<String, Map<Theme, Shadow>>();
    for (var token : Json.array(required(Json.object(required(root, "shadow")), "tokens"))) {
      var fields = Json.object(Objects.requireNonNull(token));
      var values = Json.object(required(fields, "value"));
      var byTheme = new HashMap<Theme, Shadow>();
      for (var theme : Theme.values()) {
        byTheme.put(theme, parseShadow((String) required(values, theme.id())));
      }
      shadows.put((String) fields.get("name"), Map.copyOf(byTheme));
    }
    return shadows;
  }

  private static Shadow parseShadow(String value) {
    // The design exports use CSS shadow syntax. A spread is optional, but a color is not.
    var parts = value.split("\\s+", 4);
    int x = shadowPixels(parts[0]);
    int y = shadowPixels(parts[1]);
    int blur = shadowPixels(parts[2]);
    int spread = 0;
    var color = parts[3];
    if (!color.startsWith("#") && !color.startsWith("rgba(")) {
      int separator = color.indexOf(' ');
      spread = shadowPixels(color.substring(0, separator));
      color = color.substring(separator).stripLeading();
    }
    if (color.startsWith("#")) {
      return new Shadow(x, y, blur, spread, parseColor(color));
    }
    var rgb = RGB_SHADOW.matcher(color);
    if (!rgb.matches()) {
      throw new IllegalArgumentException("Invalid shadow color: " + color);
    }
    return new Shadow(
        x,
        y,
        blur,
        spread,
        new Color(
            Integer.parseInt(rgb.group(1)),
            Integer.parseInt(rgb.group(2)),
            Integer.parseInt(rgb.group(3)),
            Math.round(Float.parseFloat(rgb.group(4)) * 255)));
  }

  private static int shadowPixels(String value) {
    return Integer.parseInt(value.replace("px", ""));
  }

  /// Parses `#rrggbb` or `#rrggbbaa`.
  private static Color parseColor(String hex) {
    var digits = hex.substring(1);
    if (digits.length() != 8) {
      return new Color(Integer.parseInt(digits, 16));
    }

    long value = Long.parseLong(digits, 16);
    int red = (int) (value >> 24) & 0xff;
    int green = (int) (value >> 16) & 0xff;
    int blue = (int) (value >> 8) & 0xff;
    int alpha = (int) value & 0xff;

    return new Color(red, green, blue, alpha);
  }

  private static String resource(String name) {
    try (var in = Tokens.class.getResourceAsStream(name)) {
      if (in == null) {
        throw new IllegalStateException("missing resource " + name);
      }

      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
