package org.assemblyengine.studio.serve;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.json.Json;

/// Unchanged Engine conformance cases at 05669b4005f27fb2c629b9e2587d887e7541f0d8. Source:
/// engine/conformance/fixtures/tool-gestures/*.jsonl.
public final class ToolGestureFixtures {
  private ToolGestureFixtures() {}

  public static List<String> lines(String file) {
    try (var input =
        ToolGestureFixtures.class.getResourceAsStream("/tool-gestures/" + file + ".jsonl")) {
      if (input == null) throw new IllegalArgumentException("Missing gesture fixture " + file);
      return new String(input.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  public static List<Map<String, Object>> cases(String file) {
    return lines(file).stream().map(line -> Json.object(Json.parse(line))).toList();
  }

  public static Map<String, Object> caseNamed(String file, String id) {
    return lines(file).stream()
        .filter(line -> line.startsWith("{\"id\":\"" + id + "\""))
        .map(line -> Json.object(Json.parse(line)))
        .findFirst()
        .orElseThrow();
  }
}
