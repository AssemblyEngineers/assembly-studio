package org.assemblyengine.studio.workspace.inspector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.Retained;
import org.junit.jupiter.api.Test;

/// Which finding Studio names as the one to fix before settings can be edited.
class SettingsAccessTest {
  @Test
  void aKitsErrorBlocksNoSettings() {
    var kit = error("data/kits/wall.aekit");
    var design = error("piece.ae");
    var bound = new Retained(1, "snapshot", Map.of("piece.ae", 1), true);

    assertNull(access(List.of(kit)).blockingFinding(bound));
    assertEquals(design, access(List.of(kit, design)).blockingFinding(bound));
  }

  private static LanguageServer.Diagnostic error(String file) {
    return new LanguageServer.Diagnostic(file, 0, 0, 0, 1, "AE0001", "", "", "A finding.");
  }

  /// Every file has been typed in since the reply was bound, so only the kind of file tells them
  /// apart.
  private static SettingsAccess access(List<LanguageServer.Diagnostic> findings) {
    var versions = Map.of("piece.ae", 2, "data/kits/wall.aekit", 2);
    return new SettingsAccess(
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "fileVersions" -> versions;
                      case "diagnostics" -> findings;
                      default -> throw new UnsupportedOperationException(method.getName());
                    }));
  }
}
