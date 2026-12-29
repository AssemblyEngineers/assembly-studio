package org.assemblyengine.studio.testkit;

import java.awt.Color;
import java.awt.Font;
import java.io.IOException;
import java.io.StreamTokenizer;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Tokens;

/// Unscaled tokens from the exact tokens.json bundled with Studio, using JDK logical fonts so the
/// kit needs no application, look-and-feel or font-library dependency.
final class ThemeTokens implements Tokens {
  static final List<String> THEMES = List.of("dark", "light", "hc");
  private static final Map<?, ?> ROOT = load();
  private final Map<String, Color> colors = new HashMap<>();
  private final Map<String, Font> types = new HashMap<>();
  private final Map<String, Integer> sizes = new HashMap<>();
  private final java.util.function.Function<Runnable, Registration> listeners;
  final String theme;

  ThemeTokens(String theme, java.util.function.Function<Runnable, Registration> listeners) {
    if (!THEMES.contains(theme)) throw new IllegalArgumentException("Unknown theme: " + theme);
    this.theme = theme;
    this.listeners = listeners;
    for (var item : array(field(object(field(ROOT, "color")), "tokens"))) {
      var token = object(item);
      var values = object(field(token, "value"));
      var hex = (String) field(values, values.containsKey(theme) ? theme : "dark");
      long value = Long.parseLong(hex.substring(1), 16);
      colors.put(
          (String) token.get("name"),
          hex.length() == 9
              ? new Color(
                  (int) (value >> 24) & 255,
                  (int) (value >> 16) & 255,
                  (int) (value >> 8) & 255,
                  (int) value & 255)
              : new Color((int) value));
    }
    for (var item : array(field(object(field(ROOT, "type")), "groups"))) {
      var group = object(item);
      for (var entry : array(field(group, "styles"))) {
        var style = object(entry);
        types.put(
            (String) style.get("name"),
            new Font(
                field(group, "family").equals("mono") ? Font.MONOSPACED : Font.SANS_SERIF,
                ((Number) field(style, "fontWeight")).intValue() >= 600 ? Font.BOLD : Font.PLAIN,
                pixels(field(style, "fontSize"))));
      }
    }
    for (var group : List.of("spacing", "radius", "size", "stroke")) {
      for (var item : array(field(object(field(ROOT, group)), "tokens"))) {
        var token = object(item);
        sizes.put((String) token.get("name"), pixels(field(token, "value")));
      }
    }
  }

  // The token document ships with the testkit and has every field that is read here.
  private static Object field(Map<?, ?> source, String name) {
    return Objects.requireNonNull(source.get(name), name);
  }

  @Override
  public Color color(String name) {
    var color = colors.get(name);
    if (color == null) throw new IllegalArgumentException("no color token " + name);
    return color;
  }

  @Override
  public Font type(String name) {
    return Objects.requireNonNull(types.get(name), "no type token " + name);
  }

  @Override
  public int size(String name) {
    return Objects.requireNonNull(sizes.get(name), "no size token " + name);
  }

  @Override
  public Registration listen(Runnable changed) {
    return listeners.apply(changed);
  }

  private static int pixels(Object value) {
    return Integer.parseInt(((String) value).replace("px", ""));
  }

  private static Map<?, ?> object(Object value) {
    return (Map<?, ?>) value;
  }

  private static List<?> array(Object value) {
    return (List<?>) value;
  }

  private static Map<?, ?> load() {
    try (var in =
        ThemeTokens.class.getResourceAsStream("/org/assemblyengine/studio/theme/tokens.json")) {
      if (in == null) throw new IllegalStateException("Missing Studio tokens.json");
      var parser =
          new StreamTokenizer(
              new StringReader(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
      parser.resetSyntax();
      parser.whitespaceChars(0, ' ');
      parser.quoteChar('"');
      parser.parseNumbers();
      parser.wordChars('a', 'z');
      parser.nextToken();
      var root = object(value(parser));
      if (parser.ttype != StreamTokenizer.TT_EOF) throw new IOException("Trailing token data");
      return root;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  // This reader is deliberately private to the trusted bundled token document, not author input.
  private static Object value(StreamTokenizer parser) throws IOException {
    Object result;
    if (parser.ttype == '{') {
      var fields = new HashMap<String, Object>();
      parser.nextToken();
      while (parser.ttype != '}') {
        if (parser.ttype != '"') throw new IOException("Expected token field");
        String key = parser.sval;
        if (parser.nextToken() != ':') throw new IOException("Expected token colon");
        parser.nextToken();
        fields.put(key, value(parser));
        if (parser.ttype != ',') break;
        parser.nextToken();
      }
      if (parser.ttype != '}') throw new IOException("Expected token object end");
      result = fields;
    } else if (parser.ttype == '[') {
      var entries = new ArrayList<Object>();
      parser.nextToken();
      while (parser.ttype != ']') {
        entries.add(value(parser));
        if (parser.ttype != ',') break;
        parser.nextToken();
      }
      if (parser.ttype != ']') throw new IOException("Expected token array end");
      result = entries;
    } else if (parser.ttype == '"') result = parser.sval;
    else if (parser.ttype == StreamTokenizer.TT_NUMBER) result = parser.nval;
    else throw new IOException("Unsupported token document value at line " + parser.lineno());
    parser.nextToken();
    return result;
  }
}
