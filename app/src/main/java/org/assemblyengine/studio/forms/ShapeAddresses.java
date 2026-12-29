package org.assemblyengine.studio.forms;

import java.util.Optional;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.jspecify.annotations.Nullable;

/// Which shape a form address stands for, read from the element's shapes and the form's values.
///
/// An address names a setting, a row or a record field; a shape is what the preview draws. A grip
/// on one vertex of a point list addresses that point, and a record's level field addresses its
/// row's shape. Highlighting, selection and the shape commands all read these answers.
final class ShapeAddresses {
  private final ElementShapes shapes;
  private final FormValues values;

  ShapeAddresses(ElementShapes shapes, FormValues values) {
    this.shapes = shapes;
    this.values = values;
  }

  /// Whether a setting or one of its record fields is drawn in the preview.
  static boolean draws(Member m) {
    return spatial(m.type()) || m.fields().stream().anyMatch(f -> spatial(f.type()));
  }

  static boolean spatial(MemberType type) {
    return type == MemberType.BOX || type == MemberType.POSITIONS;
  }

  /// The address selected in the element's shapes.
  Optional<ShapeId> current() {
    return shapes.current();
  }

  /// The shape drawn for a setting's row, or null.
  @Nullable ShapeId shapeOf(Member m, int row) {
    return shapes.shapes().stream()
        .map(ElementShapes.Shape::id)
        .filter(id -> id.member().equals(m.name()) && id.row() == row)
        .findFirst()
        .orElse(null);
  }

  ElementShapes.@Nullable Shape geometryAt(@Nullable ShapeId address) {
    var m = values.member(address);
    return address == null || m == null
        ? null
        : geometryAt(m, address, values.levelAt(m, address) != null);
  }

  /// @param recordLevel whether a record field address stands for its row's shape
  ElementShapes.@Nullable Shape geometryAt(Member m, ShapeId address, boolean recordLevel) {
    if (!values.applies(m)) return null;
    for (var shape : shapes.shapes()) {
      var id = shape.id();
      if (!matchesShapeAddress(shape, address, recordLevel)) continue;
      if (id.field() != null) {
        var field =
            m.fields().stream().filter(f -> f.name().equals(id.field())).findFirst().orElse(null);
        if (field == null || values.unusedWhen(m, field, values.record(m, id.row())) != null)
          continue;
      }
      var geometry = values.valueAt(m, id);
      if (geometry instanceof MemberValue.BoxValue
          || geometry instanceof MemberValue.PositionsValue) return shape;
    }
    return null;
  }

  private static boolean matchesShapeAddress(
      ElementShapes.Shape shape, ShapeId address, boolean recordLevel) {
    var id = shape.id();
    // A grip on one vertex addresses that point; its strip is the point list's.
    boolean vertex =
        shape.kind() == ElementShapes.ShapeKind.POINTS
            && id.row() < 0
            && address.row() >= 0
            && address.field() == null
            && id.member().equals(address.member());
    return id.equals(address)
        || vertex
        || (id.row() == address.row()
            && id.member().equals(address.member())
            && (address.field() == null || recordLevel));
  }

  /// Whether a box is a footprint, drawn on the ground rather than at a height.
  boolean boxFootprint(Member m, ShapeId id) {
    return (id.field() == null ? values.p(m) : values.p(m).field(id.field())).footprint();
  }

  /// Whether a point list is a path along the ground of an element.
  boolean horizontalPath(Member member) {
    return !values.siteSettings()
        && member.type() == MemberType.POSITIONS
        && values.p(member).footprint();
  }

  boolean pathPoint(Member member, @Nullable ShapeId address) {
    return address != null
        && address.row() >= 0
        && address.field() == null
        && address.member().equals(member.name())
        && horizontalPath(member);
  }
}
