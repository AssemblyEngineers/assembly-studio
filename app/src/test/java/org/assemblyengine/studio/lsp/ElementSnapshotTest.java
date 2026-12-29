package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.ElementSnapshot.CellResponse;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.ElementKey;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ElementSnapshotTest {
  @Test
  void recordedViewAndCellsKeepTheirIdentityAndVersions() throws IOException {
    var reply = recorded("elements.json");
    var view = ElementSnapshot.decode(reply);
    var key = view.uniqueKey("platform");
    assertEquals(new ElementKey("pavilion.ae", 0, 0, (String) reply.get("snapshot")), key);
    assertEquals(
        new Element(
            "platform", "cells", "kernel", "pavilion.ae", 0, 3, new Box(3, 0, 4, 12, 0, 11), 0, 1),
        view.elements().getFirst());
    assertEquals(key, view.keys().getFirst());
    assertEquals("roof", view.elements().get(14).name());
    assertEquals(15, view.keys().get(3).line());
    assertEquals(Map.of("pavilion.ae", 1, "site.ae", 1), view.versions());

    var cellsReply = recorded("cells/platform.json");
    var response = CellResponse.decode(key, cellsReply);
    Json.array(cellsReply.get("runs")).clear();
    Json.object(reply.get("versions")).clear();
    var cells = view.cells(response);
    assertEquals("platform", cells.element());
    assertEquals(view.versions(), cells.versions());
    assertEquals(8, cells.runs().size());
    assertEquals(
        new Run(0, 4, 3, 10, "write", "minecraft:polished_andesite"), cells.runs().getFirst());
    assertThrows(UnsupportedOperationException.class, () -> view.elements().clear());
    assertThrows(UnsupportedOperationException.class, () -> view.keys().clear());
    assertThrows(UnsupportedOperationException.class, () -> view.versions().clear());
  }

  @Test
  void differentStartsDisambiguateIdentitiesButDuplicateNamesStayAmbiguous() {
    var reply = recorded("elements.json");
    var rows = Json.array(reply.get("elements"));
    var first = Json.object(rows.getFirst());
    var second = Json.object(rows.get(1));
    var third = Json.object(rows.get(2));
    second.put("name", first.get("name"));
    third.put("name", first.get("name"));
    second.put(
        "range",
        Json.parse(
            """
            {"start":{"line":0,"character":1},"end":{"line":1,"character":0}}
            """));
    var view = ElementSnapshot.decode(reply);
    assertNull(view.uniqueKey("platform"));
    assertEquals(view.keys().getFirst().line(), view.keys().get(1).line());
    assertEquals(1, view.keys().get(1).character());
    assertTrue(view.contains(view.keys().get(2)));

    second.put("name", "different_name");
    second.put("range", first.get("range"));
    var failure = assertThrows(IllegalArgumentException.class, () -> ElementSnapshot.decode(reply));
    assertEquals("Duplicate identity", failure.getMessage());
  }

  @Test
  void refusesAFreshEmptySnapshotThatLeavesOutItsMembers() {
    Map<String, Object> reply = Map.of("stale", false);
    var failure = assertThrows(IllegalArgumentException.class, () -> ElementSnapshot.decode(reply));
    assertEquals("Invalid empty snapshot", failure.getMessage());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "./pavilion.ae",
        "plots/../pavilion.ae",
        "plots//pavilion.ae",
        "pavilion.ae/",
        "../pavilion.ae",
        "/pavilion.ae"
      })
  void refusesPathsThatDoNotNameCanonicalSiteFiles(String spelling) {
    var reply = recorded("elements.json");
    firstElement(reply).put("path", spelling);
    assertThrows(IllegalArgumentException.class, () -> ElementSnapshot.decode(reply));

    firstElement(reply).put("path", "pavilion.ae");
    reply.put("versions", Map.of(spelling, 1L));
    assertThrows(IllegalArgumentException.class, () -> ElementSnapshot.decode(reply));
  }

  @Test
  @EnabledOnOs({OS.MAC, OS.LINUX})
  void usesLiteralBackslashesInPosixFileNames() throws IOException {
    var spelling = "plots/old\\pavilion.ae";
    var reply = recorded("elements.json");
    firstElement(reply).put("path", spelling);
    reply.put("versions", Map.of(spelling, 1L));
    var view = ElementSnapshot.decode(reply);
    var key = view.uniqueKey("platform");
    assertEquals(spelling, key.path());

    var cells = recorded("cells/platform.json");
    cells.put("versions", reply.get("versions"));
    assertEquals(Map.of(spelling, 1), view.cells(CellResponse.decode(key, cells)).versions());
  }

  @ParameterizedTest
  @EnabledOnOs(OS.WINDOWS)
  @ValueSource(
      strings = {"plots\\pavilion.ae", "C:\\pavilion.ae", "C:pavilion.ae", "\\pavilion.ae"})
  void refusesNativeWindowsAliases(String spelling) {
    var reply = recorded("elements.json");
    firstElement(reply).put("path", spelling);
    assertThrows(IllegalArgumentException.class, () -> ElementSnapshot.decode(reply));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "box|[]",
        "box|{\"min\":[0,0],\"max\":[0,0,0]}",
        "box|{\"min\":[0,0,0],\"max\":[0,-1,0]}",
        "box|{\"min\":[0,0,0],\"max\":[0,2147483648,0]}",
        "lowered|false",
        "range|{\"start\":{\"line\":0,\"character\":3},\"end\":{\"line\":0,\"character\":2}}",
        "range|{\"start\":{\"line\":0,\"character\":0},\"end\":{\"line\":1,\"character\":-1}}",
        "range|{\"start\":{\"line\":0.0,\"character\":0},\"end\":{\"line\":1,\"character\":0}}"
      })
  void refusesMalformedElementGeometry(String field, String replacement) {
    var reply = recorded("elements.json");
    firstElement(reply).put(field, Json.parse(replacement));
    assertThrows(IllegalArgumentException.class, () -> ElementSnapshot.decode(reply));
  }

  @Test
  void distinguishesAnUnboundViewFromAnEmptyBinding() {
    var emptyReply =
        Json.object(
            Json.parse(
                """
                {"snapshot":null,"versions":{},"stale":true,"elements":[]}
                """));
    var unbound = ElementSnapshot.decode(emptyReply);
    assertNull(unbound.snapshot());
    assertTrue(unbound.stale());
    assertTrue(unbound.keys().isEmpty());
    emptyReply.put("versions", Map.of("pavilion.ae", 1L));
    assertThrows(IllegalArgumentException.class, () -> ElementSnapshot.decode(emptyReply));

    var bound = recorded("elements.json");
    bound.put("elements", List.of());
    var emptyBinding = ElementSnapshot.decode(bound);
    assertEquals(bound.get("snapshot"), emptyBinding.snapshot());
    assertFalse(emptyBinding.stale());
    assertEquals(Map.of("pavilion.ae", 1, "site.ae", 1), emptyBinding.versions());
  }

  @Test
  void elementsWithoutBoxesStillHaveSourceIdentities() throws IOException {
    var reply = recorded("elements.json");
    var rows = Json.array(reply.get("elements"));
    var unlowered = Json.object(rows.getFirst());
    unlowered.remove("box");
    unlowered.put("lowered", false);
    Json.object(rows.get(1)).put("box", null);
    Json.object(rows.get(2)).remove("box");
    var view = ElementSnapshot.decode(reply);
    assertNull(view.elements().getFirst().box());
    assertNull(view.elements().get(1).box());
    assertNull(view.elements().get(2).box());
    var key = view.uniqueKey("platform");
    assertEquals(view.keys().getFirst(), key);
    var response = CellResponse.decode(key, recorded("cells/platform.json"));
    assertThrows(IOException.class, () -> view.cells(response));

    unlowered.put("lowered", true);
    assertEquals(8, ElementSnapshot.decode(reply).cells(response).runs().size());
  }

  @Test
  void staleCellRepliesStillHaveTheRetainedBindingsRuns() throws IOException {
    var reply = recorded("elements.json");
    var fresh = ElementSnapshot.decode(reply);
    var key = fresh.uniqueKey("platform");
    var cellsReply = recorded("cells/platform.json");
    cellsReply.put("stale", true);
    cellsReply.put(
        "runs",
        Json.parse(
            """
            [
              {"x":-3,"y":-64,"z":-1,"length":3,"role":"adopt"},
              {"x":0,"y":-64,"z":-1,"length":1,"role":"adopt","block":null},
              {"x":1,"y":-64,"z":-1,"length":2,"role":"clear","block":"minecraft:air"},
              {"x":2147483647,"y":-64,"z":-1,"length":1,"role":"write","block":"minecraft:stone"}
            ]
            """));
    var runs = fresh.cells(CellResponse.decode(key, cellsReply)).runs();
    assertEquals(new Run(-64, -1, -3, 3, "adopt", null), runs.getFirst());
    assertNull(runs.get(1).block());
    assertEquals(new Run(-64, -1, 1, 2, "clear", "minecraft:air"), runs.get(2));
    assertEquals(Integer.MAX_VALUE, runs.getLast().lastX());

    reply.put("snapshot", "f".repeat(64));
    var next = ElementSnapshot.decode(reply).retainingBindingFrom(fresh);
    assertNotSame(fresh.binding(), next.binding());
    assertThrows(ServeRefusal.class, () -> next.cells(CellResponse.decode(key, cellsReply)));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "name|\"stage\"",
        "range|{\"start\":{\"line\":0,\"character\":0},\"end\":{\"line\":4,\"character\":0}}",
        "kind|\"layer\"",
        "component|\"fixture\"",
        "lowered|false"
      })
  void aMatchingKeyCanNameAChangedDeclaration(String field, String replacement) {
    var reply = recorded("elements.json");
    firstElement(reply).remove("box");
    var previous = ElementSnapshot.decode(reply);
    firstElement(reply).put(field, Json.parse(replacement));
    var report = ElementSnapshot.decode(reply).retainingBindingFrom(previous);
    assertEquals(previous.keys(), report.keys());
    assertNotSame(previous.binding(), report.binding());
  }

  @Test
  void reusesTheBindingOnlyWhileTheVersionsAndDeclarationsMatch() {
    var reply = recorded("elements.json");
    var original = ElementSnapshot.decode(reply);
    reply.put("stale", true);
    var stale = ElementSnapshot.decode(reply).retainingBindingFrom(original);
    assertTrue(stale.stale());
    assertSame(original.binding(), stale.binding());

    var versions = Json.object(reply.get("versions"));
    versions.put("site.ae", 2L);
    var newer = ElementSnapshot.decode(reply).retainingBindingFrom(stale);
    assertNotSame(original.binding(), newer.binding());
    versions.put("site.ae", 1L);

    var restored = ElementSnapshot.decode(reply).retainingBindingFrom(newer);
    assertNotSame(original.binding(), restored.binding());
    assertEquals(original.keys(), restored.keys());
    Json.array(reply.get("elements")).removeLast();
    var fewer = ElementSnapshot.decode(reply).retainingBindingFrom(restored);
    assertEquals(restored.keys().getFirst(), fewer.keys().getFirst());
    assertNotSame(restored.binding(), fewer.binding());
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "x|2147483648", "x|2147483647", "y|-2147483649", "z|4.0", "length|0",
        "role|\"clear\"", "role|\"adopt\"", "role|\"unknown\"", "block|\"\"", "block|true"
      })
  void refusesMalformedCellRuns(String field, String replacement) {
    var view = ElementSnapshot.decode(recorded("elements.json"));
    var reply = recorded("cells/platform.json");
    Json.object(Json.array(reply.get("runs")).getFirst()).put(field, Json.parse(replacement));
    assertThrows(
        IllegalArgumentException.class,
        () -> CellResponse.decode(view.uniqueKey("platform"), reply));
  }

  @Test
  void checksTheReplySnapshotBeforeRunsAndMatchesTheWholeVersionMap() {
    var view = ElementSnapshot.decode(recorded("elements.json"));
    var key = view.uniqueKey("platform");
    var reply = recorded("cells/platform.json");
    reply.put("versions", Map.of("./pavilion.ae", 1L, "site.ae", 1L));
    var mismatch =
        assertThrows(IOException.class, () -> view.cells(CellResponse.decode(key, reply)));
    assertEquals("Mismatched cell versions", mismatch.getMessage());

    reply.put("versions", recorded("elements.json").get("versions"));
    reply.put("stale", "false");
    var missingFlag =
        assertThrows(IOException.class, () -> view.cells(CellResponse.decode(key, reply)));
    assertEquals("Mismatched cell versions", missingFlag.getMessage());

    reply.put("snapshot", "f".repeat(64));
    reply.put("runs", "invalid");
    var obsolete = assertThrows(ServeRefusal.class, () -> CellResponse.decode(key, reply));
    assertTrue(obsolete.contentModified());
  }

  @ParameterizedTest
  @ValueSource(strings = {"2147483648", "1.0", "\"1\""})
  void requiresExactIntegerFileVersions(String value) {
    var reply = recorded("elements.json");
    Json.object(reply.get("versions")).put("pavilion.ae", Json.parse(value));
    assertThrows(IllegalArgumentException.class, () -> ElementSnapshot.decode(reply));
  }

  @Test
  void absentTakenFieldsDecodeAsNothingTaken() throws ServeRefusal {
    var view = ElementSnapshot.decode(recorded("elements.json"));
    assertTrue(view.elements().stream().allMatch(element -> element.taken().isEmpty()));
    var key = view.keys().getFirst();
    var response = CellResponse.decode(key, recorded("cells/platform.json"));
    assertTrue(response.runs().stream().allMatch(run -> run.takenBy() == null));
  }

  @Test
  void decodesTakenCountsAndTakenByRuns() throws ServeRefusal {
    var reply = recorded("elements.json");
    firstElement(reply)
        .put(
            "taken",
            Json.parse(
                """
                [{"by":"gate","cells":3},{"by":"wall","cells":1}]
                """));
    var view = ElementSnapshot.decode(reply);
    var element = view.elements().getFirst();
    assertEquals(
        List.of(new LanguageServer.Taken("gate", 3), new LanguageServer.Taken("wall", 1)),
        element.taken());
    assertEquals(4, element.takenCells());

    var cells = recorded("cells/platform.json");
    Json.object(Json.array(cells.get("runs")).getFirst()).put("takenBy", "gate");
    var response = CellResponse.decode(view.keys().getFirst(), cells);
    assertEquals("gate", response.runs().getFirst().takenBy());
    assertNull(response.runs().get(1).takenBy());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "[]",
        "[{\"by\":\"\",\"cells\":1}]",
        "[{\"by\":\"gate\",\"cells\":0}]",
        "[{\"cells\":2}]",
        "\"gate\""
      })
  void refusesMalformedTakenRows(String value) {
    var reply = recorded("elements.json");
    firstElement(reply).put("taken", Json.parse(value));
    assertThrows(RuntimeException.class, () -> ElementSnapshot.decode(reply));
  }

  private static Map<String, Object> recorded(String file) {
    return Json.object(
        Json.read(TestEngine.projectRoot().resolve("demo/starter/lsp/pavilion").resolve(file)));
  }

  private static Map<String, Object> firstElement(Map<String, Object> reply) {
    return Json.object(Json.array(reply.get("elements")).getFirst());
  }
}
