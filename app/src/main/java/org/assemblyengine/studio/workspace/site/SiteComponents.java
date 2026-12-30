package org.assemblyengine.studio.workspace.site;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.assemblyengine.studio.json.Json;

/// Declaration names are useful before the engine starts, but never claim a loaded version.
public final class SiteComponents {
  private static final long MAX_BYTES = 1024 * 1024;
  private static final Pattern USES = Pattern.compile("(?m)^\\s*uses\\s*=\\s*(\\[[^\\]]*\\])\\s*$");
  private static final Pattern ID = Pattern.compile("[a-zA-Z][a-zA-Z0-9_.-]*");

  private SiteComponents() {}

  public static List<String> read(Path site) {
    return read(SiteScope.legacy(site));
  }

  public static List<String> read(SiteScope scope) {
    try {
      var site = scope.root();
      var lock = site.resolve(scope.world() == null ? "ae.lock" : "world.lock");
      if (Files.isRegularFile(lock)) {
        if (Files.size(lock) > MAX_BYTES) return List.of();
        var parsed = Json.read(lock);
        if (!(parsed instanceof java.util.Map<?, ?>)) return List.of();
        var object = Json.object(parsed);
        if (!(object.get("components") instanceof java.util.Map<?, ?>)) return List.of();
        var components = Json.object(object.get("components"));
        if (components.keySet().stream().anyMatch(id -> !ID.matcher(id).matches()))
          return List.of();
        return components.keySet().stream().sorted().toList();
      }
      var file = site.resolve(scope.world() == null ? "site.ae" : "world.ae");
      if (Files.size(file) > MAX_BYTES) return List.of();
      var uses = USES.matcher(withoutComments(Files.readString(file)));
      if (!uses.find()) return List.of();
      if (!(Json.parse(uses.group(1)) instanceof List<?> names)
          || names.stream()
              .anyMatch(name -> !(name instanceof String id) || !ID.matcher(id).matches()))
        return List.of();
      return names.stream().map(String.class::cast).distinct().sorted().toList();
    } catch (IOException
        | UncheckedIOException
        | IllegalArgumentException
        | ClassCastException failure) {
      return List.of();
    }
  }

  private static String withoutComments(String text) {
    var result = new StringBuilder(text.length());
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c == '"') i = copyQuoted(text, i, result);
      else if (text.startsWith("//", i)) i = endOfLineComment(text, i);
      else if (text.startsWith("/*", i)) i = replaceBlockComment(text, i, result);
      else result.append(c);
    }
    return result.toString();
  }

  private static int copyQuoted(String text, int start, StringBuilder result) {
    result.append('"');
    int i = start + 1;
    for (; i < text.length(); i++) {
      char c = text.charAt(i);
      result.append(c);
      if (c == '\\' && i + 1 < text.length()) result.append(text.charAt(++i));
      else if (c == '"') return i;
    }
    return i;
  }

  private static int endOfLineComment(String text, int start) {
    int lineEnd = text.indexOf('\n', start + 2);
    return (lineEnd < 0 ? text.length() : lineEnd) - 1;
  }

  private static int replaceBlockComment(String text, int start, StringBuilder result) {
    int i = start + 2;
    // Keep the line boundaries and a separator so the uses matcher sees the same tokens.
    while (i + 1 < text.length() && !text.startsWith("*/", i)) {
      result.append(text.charAt(i) == '\n' ? '\n' : ' ');
      i++;
    }
    result.append(' ');
    return i + 1;
  }
}
