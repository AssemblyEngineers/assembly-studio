package org.assemblyengine.studio.lsp;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.json.Json;

/// The `initialize` exchange with `ae serve`: what Studio asks for, and what it accepts back.
///
/// A codec only. The server decides what an accepted or refused reply changes.
final class ServeHandshake {
  /// The compile limit Studio asks `ae serve` for, in seconds. It is the contract's default, sent
  /// explicitly so a request timeout can be derived from it.
  static final int COMPILE_LIMIT_SECONDS = 120;

  private ServeHandshake() {}

  /// The `initialize` parameters for a process serving `site`.
  static Map<String, Object> parameters(Path site) {
    var init = new LinkedHashMap<String, Object>();
    init.put("processId", ProcessHandle.current().pid());
    init.put("rootUri", site.toUri().toString());
    init.put(
        "capabilities",
        Map.of(
            "general",
            Map.of("positionEncodings", List.of("utf-16")),
            "textDocument",
            Map.of("hover", Map.of("contentFormat", List.of("markdown", "plaintext"))),
            // Without this the service sends no ae/status after a compile.
            "experimental",
            Map.of("ae", Map.of("status", true))));
    init.put(
        "initializationOptions",
        Map.of("ae", Map.of("serve", Map.of("compileLimit", COMPILE_LIMIT_SECONDS))));
    return init;
  }

  /// The namespaces an `initialize` reply advertises, or none when it names none.
  ///
  /// @throws IllegalArgumentException when the reply has no capabilities or positions are not
  ///   counted in UTF-16 units, as the editor counts them
  static List<String> namespaces(Object reply) {
    if (!(reply instanceof Map<?, ?> answer) || !(answer.get("capabilities") instanceof Map<?, ?>))
      throw new IllegalArgumentException("Missing engine capabilities");
    var capabilities = Json.object(answer.get("capabilities"));
    Object encoding = capabilities.get("positionEncoding");
    if (encoding != null && !encoding.equals("utf-16"))
      throw new IllegalArgumentException("Unsupported position encoding");
    if (!(capabilities.get("experimental") instanceof Map<?, ?> experimental)
        || !(Json.object(experimental).get("ae") instanceof Map<?, ?> ae)
        || !(Json.object(ae).get("serve") instanceof Map<?, ?> serve)
        || !(Json.object(serve).get("namespaces") instanceof List<?> names)) return List.of();
    return names.stream().map(String::valueOf).toList();
  }
}
