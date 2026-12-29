package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.MemberValue.Geometry;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.jspecify.annotations.Nullable;

/// Level zero handles use only declared, written BOX and POSITIONS values. Coordinates and edits
/// remain whole cells; box handles sit on the outside of the inclusive cells they resize.
public final class TypedHandles {
  public enum Shape {
    CORNER,
    FACE,
    POINT
  }

  /// For boxes, sides chooses the maximum end of each axis and axes limits the movable axes. For
  /// positions, index identifies the point in the member's ordered list.
  public record Handle(String name, Shape shape, int index, int sides, int axes) {
    public String label() {
      return name
          + switch (shape) {
            case POINT -> ", point " + (index + 1);
            case FACE ->
                ", "
                    + switch (axes) {
                      case 1 -> (sides == 0 ? "west" : "east") + " face";
                      case 2 -> (sides == 0 ? "bottom" : "top") + " face";
                      default -> (sides == 0 ? "north" : "south") + " face";
                    };
            case CORNER ->
                ", "
                    + ((axes & 2) == 0 ? "" : (sides & 2) == 0 ? "bottom " : "top ")
                    + ((sides & 4) == 0 ? "north" : "south")
                    + ((sides & 1) == 0 ? " west" : " east")
                    + " corner";
          };
    }
  }

  public record Change(String member, MemberValue value) {}

  private final ElementShapes shapes;
  private final ElementShapes.@Nullable Shape shape;
  private @Nullable Geometry value;
  private final List<Handle> handles;
  private @Nullable Handle dragging;
  private @Nullable Geometry before;

  public TypedHandles(ElementShapes shapes, boolean readOnly) {
    this.shapes = shapes;
    shape = shapes.currentShape().orElse(null);
    value = shape == null ? null : shape.value();
    handles =
        readOnly || shape == null
            ? List.of()
            : switch (Objects.requireNonNull(value)) {
              case MemberValue.BoxValue box -> boxHandles(shape);
              case MemberValue.PositionsValue positions -> pointHandles(shape, positions);
            };
  }

  private static List<Handle> pointHandles(
      ElementShapes.Shape shape, MemberValue.PositionsValue positions) {
    int axes = shape.horizontalPath() ? 5 : 7;
    var generated = new ArrayList<Handle>(positions.points().size());
    for (int index = 0; index < positions.points().size(); index++)
      generated.add(new Handle(shape.name(), Shape.POINT, index, 0, axes));
    return List.copyOf(generated);
  }

  private static List<Handle> boxHandles(ElementShapes.Shape shape) {
    boolean footprint = shape.footprint();
    int axes = footprint ? 5 : 7;
    String name = shape.name();
    var generated = new ArrayList<Handle>();
    for (int corner = 0; corner < 8; corner++) {
      if (footprint && (corner & 2) != 0) continue;
      generated.add(new Handle(name, Shape.CORNER, corner, corner, axes));
    }
    for (int axis = 0; axis < 3; axis++) {
      if ((axes & (1 << axis)) == 0) continue;
      for (int side = 0; side < 2; side++)
        generated.add(new Handle(name, Shape.FACE, axis * 2 + side, side << axis, 1 << axis));
    }
    return List.copyOf(generated);
  }

  public List<Handle> handles() {
    return handles;
  }

  public Geometry value() {
    // A model with a handle or a grip was made for a current shape, which has a value.
    return Objects.requireNonNull(value);
  }

  public double[] position(Handle handle) {
    return switch (value()) {
      case MemberValue.BoxValue box -> boxPosition(handle, box.span());
      case MemberValue.PositionsValue positions -> {
        var point = positions.points().get(handle.index());
        yield new double[] {point.x(), point.y(), point.z()};
      }
    };
  }

  private double[] boxPosition(Handle handle, Span box) {
    var min = coordinates(box.min());
    var max = coordinates(box.max());
    double[] result = new double[3];
    for (int axis = 0; axis < 3; axis++) {
      result[axis] =
          (handle.axes() & (1 << axis)) == 0
              ? (min[axis] + (double) max[axis] + 1) / 2
              : (handle.sides() & (1 << axis)) == 0 ? min[axis] : (double) max[axis] + 1;
    }
    var drawn = Objects.requireNonNull(shape);
    if (drawn.footprint()) result[1] = drawn.footprintY();
    return result;
  }

  Point pointAt(Handle handle) {
    return ((MemberValue.PositionsValue) value()).points().get(handle.index());
  }

  public void begin(Handle handle) {
    cancel();
    if (!handles.contains(handle)) throw new IllegalArgumentException("Unknown handle");
    dragging = handle;
    before = value;
  }

  /// Every update is relative to the press, never to the previous rounded frame.
  public void move(double dx, double dy, double dz) {
    var held = dragging;
    if (held == null) return;
    // The grip's axes define which coordinates may change, including which deltas are validated.
    long[] delta = {delta(held, 1, dx), delta(held, 2, dy), delta(held, 4, dz)};
    value =
        switch (Objects.requireNonNull(before)) {
          case MemberValue.BoxValue box -> moveBox(held, box.span(), delta);
          case MemberValue.PositionsValue points -> movePoint(held, points, delta);
        };
  }

  private MemberValue.PositionsValue movePoint(
      Handle held, MemberValue.PositionsValue points, long[] delta) {
    var next = new ArrayList<>(points.points());
    var old = coordinates(next.get(held.index()));
    for (int axis = 0; axis < 3; axis++) old[axis] = Math.addExact(old[axis], delta[axis]);
    next.set(held.index(), point(old));
    return new MemberValue.PositionsValue(next);
  }

  private MemberValue.BoxValue moveBox(Handle held, Span span, long[] delta) {
    var min = coordinates(span.min());
    var max = coordinates(span.max());
    for (int axis = 0; axis < 3; axis++) {
      if ((held.axes() & (1 << axis)) == 0) continue;
      if ((held.sides() & (1 << axis)) == 0)
        min[axis] = Math.min(max[axis], Math.addExact(min[axis], delta[axis]));
      else max[axis] = Math.max(min[axis], Math.addExact(max[axis], delta[axis]));
    }
    return new MemberValue.BoxValue(new Span(point(min), point(max)));
  }

  private long delta(Handle held, int axisMask, double movement) {
    return (held.axes() & axisMask) == 0 ? 0 : snap(movement);
  }

  /// Returns the single member change, or null for a click or a drag back to the starting cell.
  public @Nullable Change release() {
    if (dragging == null) return null;
    var change = value().equals(before) ? null : changed(Objects.requireNonNull(shape).id());
    dragging = null;
    before = null;
    return change;
  }

  private Change changed(ElementShapes.ShapeId id) {
    return new Change(id.member(), shapes.withValue(id, value()));
  }

  public void cancel() {
    if (dragging != null) value = before;
    dragging = null;
    before = null;
  }

  /// The engine rounds a half cell toward positive infinity, including negative coordinates.
  public static long snap(double value) {
    if (!Double.isFinite(value) || Math.abs(value) >= Long.MAX_VALUE)
      throw new IllegalArgumentException("The handle is outside the coordinate range.");
    return Math.round(value);
  }

  private static long[] coordinates(Point point) {
    return new long[] {point.x(), point.y(), point.z()};
  }

  private static Point point(long[] coordinates) {
    return new Point(coordinates[0], coordinates[1], coordinates[2]);
  }
}
