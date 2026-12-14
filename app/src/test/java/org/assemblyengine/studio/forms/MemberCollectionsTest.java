package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.junit.jupiter.api.Test;

class MemberCollectionsTest {
  @Test
  void fieldEditsPreserveOtherRowsAndFieldOrder() {
    var row = new LinkedHashMap<String, MemberValue>();
    row.put("width", new MemberValue.NumberValue("2/6"));
    row.put("name", new MemberValue.TextValue("old"));
    var original = new MemberValue.RecordsValue(List.of(row, Map.of()));
    var changed = MemberCollections.setField(original, 0, "name", new MemberValue.TextValue("new"));
    assertEquals(List.of("width", "name"), List.copyOf(changed.rows().getFirst().keySet()));
    assertEquals("2/6", changed.rows().getFirst().get("width").toJson());
    assertEquals("old", original.rows().getFirst().get("name").toJson());
    assertEquals(Map.of(), changed.rows().getLast());
    assertEquals(
        Map.of("width", new MemberValue.NumberValue("2/6")),
        MemberCollections.setField(changed, 0, "name", null).rows().getFirst());
  }

  @Test
  void rowEditsKeepCollectionTypesAndDefaults() {
    var defaults = Map.<String, MemberValue>of("n", new MemberValue.IntegerValue(7));
    var rows = new MemberValue.RecordsValue(List.of(Map.of()));
    assertEquals(
        new MemberValue.RecordsValue(List.of(Map.of(), defaults)),
        MemberCollections.editRow(rows, -1, true, defaults, List.of()));
    assertEquals(
        new MemberValue.ElementsValue(List.of("first")),
        MemberCollections.editRow(
            new MemberValue.ElementsValue(List.of()), -1, true, Map.of(), List.of("first")));
    assertEquals(
        new MemberValue.ElementsValue(List.of("")),
        MemberCollections.editRow(
            new MemberValue.ElementsValue(List.of()), -1, true, Map.of(), List.of()));
    var points = new MemberValue.PositionsValue(List.of(new Point(1, 2, 3)));
    assertEquals(
        new MemberValue.PositionsValue(List.of(new Point(1, 2, 3), new Point(0, 0, 0))),
        MemberCollections.editRow(points, -1, true, Map.of(), List.of()));
    assertEquals(
        new MemberValue.PositionsValue(List.of()),
        MemberCollections.editRow(points, 0, false, Map.of(), List.of()));
    assertEquals(
        new MemberValue.PositionsValue(List.of(new Point(1, 8, 3))),
        MemberCollections.setCoordinate(points.points(), 0, 1, 8));
    assertEquals(new Point(1, 2, 3), points.points().getFirst());
    assertThrows(
        IllegalStateException.class,
        () ->
            MemberCollections.editRow(
                new MemberValue.IntegerValue(1), 0, false, Map.of(), List.of()));
  }

  @Test
  void completenessChecksNestedValuesWithoutRequiringNonemptyCollections() {
    assertFalse(MemberCollections.complete(null));
    assertFalse(MemberCollections.complete(new MemberValue.TextValue("  ")));
    assertFalse(MemberCollections.complete(new MemberValue.ElementsValue(List.of("a", ""))));
    assertFalse(
        MemberCollections.complete(
            new MemberValue.RecordsValue(List.of(Map.of("name", new MemberValue.TextValue(""))))));
    assertTrue(MemberCollections.complete(new MemberValue.RecordsValue(List.of(Map.of()))));
    assertTrue(MemberCollections.complete(new MemberValue.IntegerValue(0)));
  }
}
