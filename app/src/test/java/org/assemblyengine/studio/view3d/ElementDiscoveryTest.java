package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ElementDiscoveryTest {
  private static final Box POST = new Box(1, 2, 3, 1, 4, 3);
  private static final Box FLOOR = new Box(0, 0, 0, 4, 0, 4);
  @TempDir Path site;

  private static Element element(String name, int column, Box box) {
    return new Element(name, "cells", "minecraft", "deck.ae", 0, 0, box, column, column + 20);
  }

  @Test
  void aRenameAndAReplacementOnTheSameLineHaveDistinctLocations() {
    var discovery = new ElementDiscovery(site);
    assertTrue(
        discovery
            .checked(List.of(element("north", 0, POST), element("deck", 40, FLOOR)), Set.of(), true)
            .isEmpty());
    var next =
        discovery
            .checked(List.of(element("south", 0, POST), element("post", 40, POST)), Set.of(), true)
            .orElseThrow();
    assertEquals(List.of("post"), next.added());
  }

  @Test
  void theFirstSuccessfulReadOfABrokenFileDoesNotAnnounceOldElements() {
    var discovery = new ElementDiscovery(site);
    assertTrue(discovery.checked(List.of(), Set.of(), false).isEmpty());
    assertTrue(discovery.checked(List.of(), Set.of(site.resolve("deck.ae")), true).isEmpty());
    var post = element("post", 0, POST);
    var restored = discovery.checked(List.of(post), Set.of(), true).orElseThrow();
    assertTrue(restored.added().isEmpty());
    var change =
        discovery.checked(List.of(post, element("deck", 40, null)), Set.of(), true).orElseThrow();
    assertEquals(List.of("deck"), change.added());
    assertTrue(change.boxes().containsKey("deck"));
    assertNull(change.boxes().get("deck"));
  }

  @Test
  void anExplicitMoveWaitsForTheDestinationAndIsReportedOnce() throws Exception {
    var discovery = new ElementDiscovery(site);
    var post = element("post", 0, POST);
    discovery.checked(List.of(post), Set.of(), true);
    discovery.moved("post", Path.of("deck.ae"));
    var stale = discovery.checked(List.of(post), Set.of(), false).orElseThrow();
    assertTrue(stale.added().isEmpty());
    assertEquals(Set.of("post"), stale.missingSources());
    Files.createFile(site.resolve("deck.ae"));
    assertEquals(
        List.of("post"), discovery.checked(List.of(post), Set.of(), true).orElseThrow().added());
    assertTrue(discovery.checked(List.of(post), Set.of(), true).orElseThrow().added().isEmpty());
  }
}
