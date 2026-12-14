package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.junit.jupiter.api.Test;

class TypedHandlesTest {
  static final Path ROOT = Path.of(System.getProperty("studio.root", ".."));

  static WorkspaceClient.Members extension() {
    return new WorkspaceClient(
            new RecordedServe(ROOT.resolve("fixtures/test-extension/recordings")))
        .members("piece.ae", new WorkspaceEdit.Position(0, 0))
        .join();
  }

  static WorkspaceClient.Members kernel() {
    return new WorkspaceClient(new RecordedServe(ROOT.resolve("demo/serve")))
        .members("decks.ae", new WorkspaceEdit.Position(36, 0))
        .join();
  }

  static ElementShapes shapes(WorkspaceClient.Members reply) {
    var shapes = new ElementShapes();
    shapes.rebuild(reply, ElementShapes::fallbackName);
    return shapes;
  }

  private static TypedHandles model(WorkspaceClient.Members members, boolean readOnly) {
    return new TypedHandles(shapes(members), readOnly);
  }

  @Test
  void nestedAndDirectGeometryKeepDeclarationOrderProviderNamesAndSelectionOnRefresh() {
    var earthwork = DesignOutlineScreenshotTest.earthwork();
    var members = new java.util.ArrayList<>(earthwork.members());
    var points =
        extension().members().stream()
            .filter(m -> m.name().equals("points"))
            .findFirst()
            .orElseThrow();
    var fits =
        new org.assemblyengine.studio.serve.Member(
            "fitted_landforms",
            org.assemblyengine.studio.serve.MemberType.RECORDS,
            false,
            List.of(),
            List.of(
                new org.assemblyengine.studio.serve.Member.Field(
                    "path", points.type(), true, List.of())),
            java.util.Optional.of(
                new org.assemblyengine.studio.serve.Member.Written(
                    new MemberValue.RecordsValue(
                        List.of(java.util.Map.of("path", points.written().orElseThrow().value()))),
                    points.written().orElseThrow().range())));
    members.add(fits);
    members.add(points);
    var shapes = new ElementShapes();
    java.util.function.BiFunction<org.assemblyengine.studio.serve.Member, Boolean, String> names =
        (member, singular) ->
            member == fits && singular ? "Landform" : ElementShapes.fallbackName(member, singular);
    shapes.rebuild(members, names);
    assertEquals(
        List.of("Area 1", "Pad 1", "Landform 1", "Points"),
        shapes.shapes().stream().map(ElementShapes.Shape::name).toList());
    var id = new ElementShapes.ShapeId("fitted_landforms", 0, "path");
    shapes.select(id, this);
    shapes.rebuild(members, names);
    assertEquals(id, shapes.current().orElseThrow());
    assertEquals(ElementShapes.ShapeKind.POINTS, shapes.currentShape().orElseThrow().kind());
    assertEquals(new ElementShapes.ShapeId("points", -1, null), shapes.shapes().getLast().id());
  }

  @Test
  void aNestedGripSendsTheEntireMemberToPrintWithoutRewritingOtherFields() {
    var client = new WorkspaceClient(new RecordedServe(ROOT.resolve("fixtures/record-fields")));
    var target = new WorkspaceClient.ElementTarget("valid.ae", new WorkspaceEdit.Position(1, 0));
    var reply = client.members(target.path(), target.start()).join();
    var shapes = shapes(reply);
    var original =
        (MemberValue.RecordsValue) reply.members().getFirst().written().orElseThrow().value();
    shapes.select(new ElementShapes.ShapeId("rows", 1, "box"), this);
    var model = new TypedHandles(shapes, false);
    model.begin(model.handles().getFirst());
    model.move(-2, 0, 0);
    var next = model.release();
    var print = WorkspaceClient.PrintRequest.set(target, next.member(), next.value());
    assertEquals("rows", print.member());
    var rows = (List<?>) print.value().orElseThrow().toJson();
    var before = (List<?>) original.toJson();
    assertEquals(before.size(), rows.size());
    assertEquals(before.getFirst(), rows.getFirst());
    var edited = (java.util.Map<?, ?>) rows.getLast();
    var untouched = (java.util.Map<?, ?>) before.getLast();
    assertEquals(untouched.keySet(), edited.keySet());
    untouched.forEach((field, value) -> {
      if (!field.equals("box")) assertEquals(value, edited.get(field));
    });
    assertNotEquals(untouched.get("box"), edited.get("box"));
  }

  @Test
  void recordedKernelAndExtensionNeedNoToolOrExtensionImplementation() {
    var kernel = model(kernel(), false);
    assertEquals(14, kernel.handles().size());
    assertEquals(
        8, kernel.handles().stream().filter(h -> h.shape() == TypedHandles.Shape.CORNER).count());
    assertEquals(
        6, kernel.handles().stream().filter(h -> h.shape() == TypedHandles.Shape.FACE).count());
    var shapes = shapes(extension());
    assertEquals(2, shapes.shapes().size());
    assertEquals(14, new TypedHandles(shapes, false).handles().size());
    shapes.select(shapes.shapes().getLast().id(), this);
    var extension = new TypedHandles(shapes, false);
    assertEquals(2, extension.handles().size());
    assertEquals(
        List.of(0, 1),
        extension.handles().stream()
            .filter(h -> h.shape() == TypedHandles.Shape.POINT)
            .map(TypedHandles.Handle::index)
            .toList());
    assertArrayEquals(new double[] {2, 4, 4}, extension.position(extension.handles().getFirst()));
  }

  @Test
  void cornersResizeInclusiveCellsAndClampRatherThanInvert() {
    var model = model(extension(), false);
    var corner = model.handles().get(0);
    var before = model.value();
    model.begin(corner);
    model.move(-0.5, -1.5, 0.49);
    assertEquals(
        new MemberValue.BoxValue(new Span(new Point(2, 2, 4), new Point(6, 3, 8))), model.value());
    // Rounding is relative to the press, not accumulated rounded movement.
    model.move(0.49, 0.49, 0.49);
    assertEquals(before, model.value());
    model.move(100, 100, 100);
    assertEquals(
        new MemberValue.BoxValue(new Span(new Point(6, 3, 8), new Point(6, 3, 8))), model.value());
    model.cancel();
    assertEquals(before, model.value());
    assertNull(model.release());
  }

  @Test
  void facesOnlyMoveTheirAxisAndReleaseExactlyOneMemberChange() {
    var model = model(extension(), false);
    var topFace = model.handles().get(11);
    assertEquals(2, topFace.axes());
    model.begin(topFace);
    model.move(100, 1.5, -100);
    assertEquals(
        new TypedHandles.Change(
            "box", new MemberValue.BoxValue(new Span(new Point(2, 3, 4), new Point(6, 5, 8)))),
        model.release());
    assertNull(model.release());
    assertArrayEquals(new double[] {4.5, 6, 6.5}, model.position(topFace));
  }

  @Test
  void eachPositionSnapsIndependentlyAndClickDoesNotCommit() {
    var shapes = shapes(extension());
    shapes.cycle(1, this);
    var model = new TypedHandles(shapes, false);
    model.begin(model.handles().getFirst());
    assertNull(model.release());
    model.begin(model.handles().getLast());
    model.move(-1.5, 0.5, 2.49);
    var change = model.release();
    assertNotNull(change);
    assertEquals("points", change.member());
    assertEquals(
        new MemberValue.PositionsValue(List.of(new Point(2, 4, 4), new Point(5, 5, 10))),
        change.value());
  }

  @Test
  void onlyReadOnlyMembersLoseHandlesNotOnesTheEngineMarksStaleForFindings() {
    var members = extension();
    assertTrue(model(members, true).handles().isEmpty());
    var old = members.retained();
    var withFindings =
        new WorkspaceClient.Members(
            new Retained(old.compile(), old.snapshot(), old.versions(), true),
            members.element(),
            members.members(),
            members.solved(),
            members.presentation(),
            members.groups());
    assertEquals(model(members, false).handles(), model(withFindings, false).handles());
    assertFalse(model(withFindings, false).handles().isEmpty());
  }

  @Test
  void halfCellsRoundTowardPositiveInfinityAndNonFiniteCoordinatesAreRefused() {
    assertEquals(0, TypedHandles.snap(-0.5));
    assertEquals(1, TypedHandles.snap(0.5));
    assertEquals(-1, TypedHandles.snap(-1.5));
    assertEquals(0, TypedHandles.snap(-0.499));
    assertThrows(IllegalArgumentException.class, () -> TypedHandles.snap(Double.NaN));
    assertThrows(IllegalArgumentException.class, () -> TypedHandles.snap(Double.POSITIVE_INFINITY));
  }
}
