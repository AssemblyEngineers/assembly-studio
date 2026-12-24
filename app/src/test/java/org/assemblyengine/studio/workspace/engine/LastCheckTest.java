package org.assemblyengine.studio.workspace.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Proxy;
import java.util.List;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.junit.jupiter.api.Test;

/// The line that sums up the last check agrees with the findings list.
class LastCheckTest {
  @Test
  void aKitsErrorsAreCounted() {
    var unavailable = new UnavailableLanguageServer();
    var findings =
        List.of(
            new LanguageServer.Diagnostic(
                "data/kits/wall.aekit", 0, 0, 1, 1, "AE0001", "", "", "A finding."));
    var engine =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "state" -> LanguageServer.State.READY;
                      case "diagnostics" -> findings;
                      case "designCurrent" -> true;
                      default -> method.invoke(unavailable, args);
                    });

    assertEquals("0 elements, 1 finding", ServerStatus.lastCheck(engine));
  }
}
