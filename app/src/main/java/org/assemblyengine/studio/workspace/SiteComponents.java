package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.assemblyengine.studio.json.Json;

/// Declaration names are useful before the engine starts, but never claim a loaded version.
final class SiteComponents {
  private static final long MAX_BYTES = 1024 * 1024;
  private static final Pattern USES = Pattern.compile("(?m)^\\s*uses\\s*=\\s*(\\[[^\\]]*\\])\\s*$");
  private static final Pattern ID = Pattern.compile("[a-zA-Z][a-zA-Z0-9_.-]*");

  private SiteComponents() {}

  static List<String> read(Path site) {
    try {
      var lock = site.resolve("ae.lock");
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
      var file = site.resolve("site.ae");
      if (Files.size(file) > MAX_BYTES) return List.of();
      var uses = USES.matcher(withoutComments(Files.readString(file)));
      if (!uses.find()) return List.of();
      var names = Json.array(Json.parse(uses.group(1)));
      if (names.stream()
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
    boolean quoted = false;
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (quoted) {
        result.append(c);
        if (c == '\\' && i + 1 < text.length()) result.append(text.charAt(++i));
        else if (c == '"') quoted = false;
      } else if (c == '"') {
        quoted = true;
        result.append(c);
      } else if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '/') {
        while (i + 1 < text.length() && text.charAt(i + 1) != '\n') i++;
      } else if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '*') {
        i += 2;
        while (i + 1 < text.length() && !(text.charAt(i) == '*' && text.charAt(i + 1) == '/')) {
          result.append(text.charAt(i) == '\n' ? '\n' : ' ');
          i++;
        }
        i++;
        result.append(' ');
      } else result.append(c);
    }
    return result.toString();
  }
}
