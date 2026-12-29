package org.assemblyengine.studio.workspace.site;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.stream.Stream;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.junit.jupiter.api.Test;

class PendingSolvesTest {
  private static final String BUILT =
      "The build is in the world. Solve deck and lamps once more before the next plan.";

  private static LanguageServer.Diagnostic finding(String element, String cause) {
    return new LanguageServer.Diagnostic(
        "site.ae", 0, 0, 1, 1, "AE3005", null, cause, "", null, null, null, element, true, null,
        null, null);
  }

  private static PendingSolves pending(boolean built, LanguageServer.Diagnostic... findings) {
    var engine =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) -> List.of(findings));
    return new PendingSolves(engine, () -> built);
  }

  @Test
  void aSolveThatOnlyTheBuildPutOutOfDateSaysTheBuildIsThere() {
    var findings = Stream.of("deck", "lamps").map(name -> finding(name, "stale"));

    assertEquals(
        BUILT, pending(true, findings.toArray(LanguageServer.Diagnostic[]::new)).nextStep());
  }

  @Test
  void anythingElseKeepsThePlainNextStep() {
    var deck = finding("deck", "stale");

    assertEquals(
        "Solve deck and lamps first.", pending(false, deck, finding("lamps", "stale")).nextStep());
    // A build does not leave an element that was never solved.
    assertEquals(
        "Solve deck and lamps first.", pending(true, deck, finding("lamps", "absent")).nextStep());
    assertEquals(
        "Solve the elements that need it first.", pending(true, finding(null, "stale")).nextStep());
  }
}
