package org.assemblyengine.studio.demo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.studio.lsp.LanguageServer.Completion;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.LanguageServer.State;
import org.junit.jupiter.api.Test;

class DemoLanguageServerTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final Path EAST = Path.of("plots/east.ae");

  private static final String ROAD =
      """
      road east_approach {
        width = 7
        jo
      }
      """;

  private static DemoLanguageServer server() {
    return DemoSite.open(ROOT.resolve("demo/sites/neotrains-east")).demoLsp();
  }

  @Test
  void membersNotYetSetOfTheEnclosingKind() {
    var offset = ROAD.indexOf("jo") + 2;

    var result = server().complete(EAST, ROAD, offset);

    assertNull(result.note());
    assertEquals(
        List.of("joins", "surface", "bounds"),
        result.items().stream().map(Completion::insert).toList());
    assertEquals("element", result.items().getFirst().detail());
    assertEquals("neotrains.roads", result.items().getFirst().source());
  }

  @Test
  void elementNamesForAnElementMember() {
    var text = "road east_approach {\n  joins = \"pl\n}\n";

    var result = server().complete(EAST, text, text.indexOf("pl") + 2);

    assertTrue(result.items().stream().anyMatch(c -> c.insert().equals("platform_deck")));
    assertTrue(result.items().stream().noneMatch(c -> c.insert().equals("east_approach")));
  }

  @Test
  void blockTypesAtTheTopLevel() {
    var result = server().complete(EAST, "ro", 2);

    assertEquals(
        List.of("cells", "road"), result.items().stream().map(Completion::insert).toList());
  }

  @Test
  void aReloadingComponentsMembersWaitForTheReload() {
    var server = server();
    server.setState(State.RELOADING);

    int offset = ROAD.indexOf("jo") + 2;
    var result = server.complete(EAST, ROAD, offset);

    assertTrue(result.items().isEmpty());
    assertEquals(
        "The road kind’s members appear when neotrains.roads 0.5.0 has loaded (replacing 0.4.1).",
        result.note());

    server.setState(State.READY);
    var loaded = server.complete(EAST, ROAD, offset);
    assertNull(loaded.note());
    assertTrue(loaded.items().stream().anyMatch(item -> item.insert().equals("joins")));
  }

  @Test
  void pausedServerHidesBindingFindingsAndHoldsTheUnsavedText() {
    var server = server();
    server.setState(State.PAUSED);

    assertEquals(List.of("AE1001"), server.diagnostics().stream().map(Diagnostic::code).toList());
    assertTrue(server.buffer(Path.of("plots/yard.ae")).orElseThrow().contains("[120; 64"));
    assertTrue(server.elementsStale());
  }

  @Test
  void theRecordedConflictIsBetweenElementsInDifferentDesignFiles() {
    var server = server();
    var elements = server.elements();
    var approach = elements.stream().filter(e -> e.name().equals("east_approach")).findFirst();
    var deck = elements.stream().filter(e -> e.name().equals("platform_deck")).findFirst();
    var conflict = server.diagnostics().stream().filter(d -> d.code().equals("AE3004")).findFirst();

    assertTrue(conflict.isPresent());
    assertTrue(conflict.get().message().contains("east_approach"));
    // The pinned engine lets the element written later take the cells two elements share in one
    // file, so AE3004 can only be real when the two elements sit in different files.
    assertEquals(approach.orElseThrow().path(), conflict.get().file());
    assertTrue(!approach.orElseThrow().path().equals(deck.orElseThrow().path()));
  }

  @Test
  void catalogEntriesAreTheEnginesWordForWord() {
    var entry = server().catalog("AE3004").orElseThrow();

    assertEquals("compose.conflict", entry.name());
    assertTrue(entry.remedy().startsWith("Move or shrink one of the elements"));
    // The pinned engine settles overlaps within one design file, so the remedy offers that.
    assertTrue(entry.remedy().contains("the element written later takes the cells they share"));
  }
}
