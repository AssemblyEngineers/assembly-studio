package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ServeHandshakeTest {
  @Test
  void aReplyWithoutCapabilitiesIsRefused() {
    assertThrows(IllegalArgumentException.class, () -> ServeHandshake.namespaces(Map.of()));
    assertThrows(IllegalArgumentException.class, () -> ServeHandshake.namespaces("ready"));
    assertThrows(
        IllegalArgumentException.class,
        () -> ServeHandshake.namespaces(Map.of("capabilities", List.of())));
  }

  @Test
  void positionsCountedInAnotherEncodingAreRefused() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ServeHandshake.namespaces(Map.of("capabilities", Map.of("positionEncoding", "utf-8"))));
    assertEquals(
        List.of(),
        ServeHandshake.namespaces(Map.of("capabilities", Map.of("positionEncoding", "utf-16"))));
  }

  @Test
  void namespacesAreReadOnlyFromTheirNestedPlace() {
    var advertised =
        Map.of(
            "capabilities",
            Map.of(
                "experimental",
                Map.of("ae", Map.of("serve", Map.of("namespaces", List.of("job", "tool"))))));
    assertEquals(List.of("job", "tool"), ServeHandshake.namespaces(advertised));
    assertEquals(
        List.of(),
        ServeHandshake.namespaces(
            Map.of("capabilities", Map.of("experimental", Map.of("ae", Map.of("serve", "x"))))));
    assertEquals(
        List.of(),
        ServeHandshake.namespaces(Map.of("capabilities", Map.of("namespaces", List.of("job")))));
  }

  @Test
  void parametersAskForUtf16AndTheCompileLimit() {
    var site = Path.of("site").toAbsolutePath();
    var init = ServeHandshake.parameters(site);
    assertEquals(site.toUri().toString(), init.get("rootUri"));
    assertEquals(
        Map.of("ae", Map.of("serve", Map.of("compileLimit", 120))),
        init.get("initializationOptions"));
  }
}
