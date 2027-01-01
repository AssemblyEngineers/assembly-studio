package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;

class AspectPicksTest {
  private static final Map<String, Object> MIXED =
      Map.of(
          "name",
          "sources",
          "min",
          1L,
          "max",
          2L,
          "kinds",
          List.of("bell", "drum"),
          "aspect",
          "sample.music:tunable",
          "explicitKinds",
          List.of("drum"),
          "matches",
          List.of(
              Map.of("component", "sample.brass", "kind", "bell"),
              Map.of("component", "sample.wind", "kind", "drum")));

  private static final Map<String, Object> EMPTY =
      Map.of(
          "name",
          "silent",
          "min",
          1L,
          "max",
          1L,
          "kinds",
          List.of(),
          "aspect",
          "sample.music:quiet",
          "explicitKinds",
          List.of(),
          "matches",
          List.of());

  private static final Map<String, Object> LEGACY =
      Map.of("name", "beats", "min", 0L, "max", 1L, "kinds", List.of("drum"));

  private static ToolClient listing(List<?> picks) {
    var tool =
        Map.of(
            "component",
            "sample.music",
            "name",
            "play",
            "kinds",
            List.of("score"),
            "handles",
            List.of(),
            "picks",
            picks,
            "ranges",
            List.of());
    return new ToolClient(StubChannel.answering(Map.of("tools", List.of(tool))));
  }

  private static Map<String, Object> state(Map<String, Object> declaration, List<String> elements) {
    var pick = new LinkedHashMap<>(declaration);
    pick.put("elements", elements);
    return pick;
  }

  private static ToolClient session(List<?> picks) {
    return new ToolClient(
        StubChannel.answering(
            Map.of(
                "session", "1", "handles", List.of(), "overlay", List.of(), "picks", picks,
                "ranges", List.of())));
  }

  @Test
  void mixedAndEmptyDeclarationsCanAppearBesideOldPicks() {
    var picks = listing(List.of(MIXED, EMPTY, LEGACY)).list().join().getFirst().picks();
    assertEquals(List.of("bell", "drum"), picks.getFirst().kinds());
    assertTrue(picks.getFirst().accepts("sample.brass", "bell"));
    assertFalse(picks.getFirst().accepts("sample.wind", "bell"));
    assertTrue(picks.getFirst().accepts("sample.wind", "drum"));
    assertTrue(picks.getFirst().accepts("sample.other", "drum"));
    assertTrue(picks.getLast().accepts("sample.other", "drum"));
    assertEquals(List.of(), picks.get(1).kinds());
    assertEquals(new ToolClient.PickSpec("beats", List.of("drum"), 0, 1), picks.getLast());
  }

  @Test
  void openAndChangedSelectionsUseTheirOwnRules() {
    var picks = List.of(state(MIXED, List.of()), state(EMPTY, List.of()), state(LEGACY, List.of()));
    var opened = session(picks).scratch("sample.music", "play", "a.ae", "score", "a").join();
    assertEquals(List.of(), opened.picks().get(1).kinds());
    assertFalse(opened.picks().getFirst().accepts("sample.wind", "bell"));
    assertEquals(
        new ToolClient.PickState("beats", List.of("drum"), 0, 1, List.of()),
        opened.picks().getLast());
    var changed =
        Map.of(
            "handles",
            List.of(),
            "overlay",
            List.of(),
            "picks",
            List.of(state(MIXED, List.of("b", "a"))),
            "ranges",
            List.of());
    var reply =
        new ToolClient(StubChannel.answering(changed))
            .pick("1", "sources", List.of("b", "a"))
            .join();
    var selected = reply.picks().orElseThrow().getFirst();
    assertEquals(List.of("b", "a"), selected.elements());
    assertTrue(selected.accepts("sample.brass", "bell"));
    assertFalse(selected.accepts("sample.wind", "bell"));
  }

  @Test
  void partialRulesAndEmptyLegacyKindsAreMalformed() {
    for (String field : List.of("aspect", "matches", "explicitKinds")) {
      var incomplete = new LinkedHashMap<>(MIXED);
      incomplete.remove(field);
      malformed(incomplete);
    }
    var inconsistent = new LinkedHashMap<>(MIXED);
    inconsistent.put("kinds", List.of("bell"));
    malformed(inconsistent);
    var empty = new LinkedHashMap<>(LEGACY);
    empty.put("kinds", List.of());
    malformed(empty);
  }

  private static void malformed(Map<String, Object> pick) {
    assertInstanceOf(
        MalformedReply.class,
        assertThrows(CompletionException.class, () -> listing(List.of(pick)).list().join())
            .getCause());
    assertInstanceOf(
        MalformedReply.class,
        assertThrows(
                CompletionException.class,
                () ->
                    session(List.of(state(pick, List.of())))
                        .scratch("sample.music", "play", "a.ae", "score", "a")
                        .join())
            .getCause());
  }
}
