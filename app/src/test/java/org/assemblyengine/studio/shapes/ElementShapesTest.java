package org.assemblyengine.studio.shapes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.junit.jupiter.api.Test;

final class ElementShapesTest {
  private static final ShapeId ROUTE = new ShapeId("routes", 0, "points");
  private static final MemberValue.BoxValue BOX =
      new MemberValue.BoxValue(AddressFixtures.span(0, 3));
  private static final MemberValue.PositionsValue POINTS =
      new MemberValue.PositionsValue(List.of(new Point(Long.MIN_VALUE, -57, Long.MAX_VALUE)));

  @Test
  void anUnwrittenFieldIsInsertedInDeclarationOrderWithTheExactAuthoredCoordinates() {
    var grade = new MemberValue.NumberValue("1/6");
    var width = new MemberValue.NumberValue("0.50");
    Map<String, MemberValue> untouched = Map.of("grade", width);
    var shapes =
        shapes(
            routes(
                new MemberValue.RecordsValue(
                    List.of(Map.of("grade", grade, "width", width), untouched))));
    assertTrue(shapes.shapes().isEmpty());

    MemberValue edit = shapes.withValue(ROUTE, POINTS);
    var rows = assertInstanceOf(MemberValue.RecordsValue.class, edit).rows();
    var edited = rows.getFirst();
    assertEquals(List.of("grade", "points", "width"), List.copyOf(edited.keySet()));
    assertSame(POINTS, edited.get("points"));
    assertEquals(untouched, rows.getLast());
    assertEquals(
        List.of(
            Map.of(
                "grade", "1/6",
                "points", List.of(List.of(Long.MIN_VALUE, -57L, Long.MAX_VALUE)),
                "width", "0.50"),
            Map.of("grade", "0.50")),
        edit.toJson());
  }

  @Test
  void aGeometryEditChecksTheCurrentMemberAndFieldTypes() {
    var area = new Member("area", MemberType.BOX, false, List.of(), List.of(), Optional.empty());
    var height = AddressFixtures.height(2);
    var shapes = shapes(area, height, routes(new MemberValue.RecordsValue(List.of(Map.of()))));
    var areaId = new ShapeId("area", -1, null);

    assertSame(BOX, shapes.withValue(areaId, BOX));
    assertThrows(IllegalArgumentException.class, () -> shapes.withValue(areaId, POINTS));
    assertThrows(IllegalArgumentException.class, () -> shapes.withValue(ROUTE, BOX));
    assertThrows(
        IllegalArgumentException.class,
        () -> shapes.withValue(new ShapeId("routes", 0, "grade"), POINTS));
    assertThrows(
        IllegalArgumentException.class,
        () -> shapes.withValue(new ShapeId("height", -1, null), BOX));
  }

  @Test
  void aDraftCannotWriteToARowOrFieldThatDisappeared() {
    var shapes = shapes(routes(new MemberValue.RecordsValue(List.of(Map.of("points", POINTS)))));
    assertEquals(ROUTE, shapes.currentShape().orElseThrow().id());

    shapes.rebuild(
        List.of(routes(new MemberValue.RecordsValue(List.of()))), ElementShapes::fallbackName);
    assertThrows(IllegalArgumentException.class, () -> shapes.withValue(ROUTE, POINTS));

    var changed = AddressFixtures.areas(BOX.span());
    var renamedFields =
        new Member(
            "routes",
            changed.type(),
            changed.required(),
            changed.words(),
            changed.fields(),
            changed.written());
    shapes.rebuild(List.of(renamedFields), ElementShapes::fallbackName);
    assertThrows(IllegalArgumentException.class, () -> shapes.withValue(ROUTE, POINTS));
  }

  private static ElementShapes shapes(Member... declared) {
    var shapes = new ElementShapes();
    shapes.rebuild(List.of(declared), ElementShapes::fallbackName);
    return shapes;
  }

  private static Member routes(MemberValue.RecordsValue value) {
    return new Member(
        "routes",
        MemberType.RECORDS,
        false,
        List.of(),
        List.of(
            new Member.Field("grade", MemberType.NUMBER, false, List.of()),
            new Member.Field("points", MemberType.POSITIONS, false, List.of()),
            new Member.Field("offset", MemberType.INTEGER, false, List.of()),
            new Member.Field("width", MemberType.NUMBER, false, List.of())),
        Optional.of(new Member.Written(value, new Range(new Position(0, 0), new Position(0, 1)))));
  }
}
