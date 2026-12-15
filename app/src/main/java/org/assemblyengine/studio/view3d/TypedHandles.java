package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.ElementShapes;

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
  private final ElementShapes.Shape shape;
  private MemberValue value;
  private final List<Handle> handles;
  private Handle dragging;
  private MemberValue before;

  public TypedHandles(ElementShapes shapes, boolean readOnly) {
    this.shapes = shapes;
    shape = shapes.currentShape().orElse(null);
    value = shape == null ? null : (MemberValue) shape.value();
    handles = readOnly || shape == null ? List.of() : handlesFor(shape, value);
  }

  private static List<Handle> handlesFor(ElementShapes.Shape shape, MemberValue value) {
    if (value instanceof MemberValue.BoxValue) return boxHandles(shape);
    if (!(value instanceof MemberValue.PositionsValue positions)) return List.of();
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

  public MemberValue value() {
    return value;
  }

  public double[] position(Handle handle) {
    if (value instanceof MemberValue.PositionsValue) {
      var point = pointAt(handle);
      return new double[] {point.x(), point.y(), point.z()};
    }
    var box = ((MemberValue.BoxValue) value).span();
    var min = coordinates(box.min());
    var max = coordinates(box.max());
    double[] result = new double[3];
    for (int axis = 0; axis < 3; axis++) {
      result[axis] =
          (handle.axes() & (1 << axis)) == 0
              ? (min[axis] + (double) max[axis] + 1) / 2
              : (handle.sides() & (1 << axis)) == 0 ? min[axis] : (double) max[axis] + 1;
    }
    if (shape.footprint()) result[1] = shape.footprintY();
    return result;
  }

  Point pointAt(Handle handle) {
    return ((MemberValue.PositionsValue) value).points().get(handle.index());
  }

  public void begin(Handle handle) {
    cancel();
    if (!handles.contains(handle)) throw new IllegalArgumentException("Unknown handle");
    dragging = handle;
    before = value;
  }

  /// Every update is relative to the press, never to the previous rounded frame.
  public void move(double dx, double dy, double dz) {
    if (dragging == null) return;
    // The grip's axes define which coordinates may change, including which deltas are validated.
    long[] delta = {delta(1, dx), delta(2, dy), delta(4, dz)};
    if (before instanceof MemberValue.PositionsValue points) {
      var next = new ArrayList<>(points.points());
      var old = coordinates(next.get(dragging.index()));
      for (int axis = 0; axis < 3; axis++) old[axis] = Math.addExact(old[axis], delta[axis]);
      next.set(dragging.index(), point(old));
      value = new MemberValue.PositionsValue(next);
    } else {
      var span = ((MemberValue.BoxValue) before).span();
      var min = coordinates(span.min());
      var max = coordinates(span.max());
      for (int axis = 0; axis < 3; axis++) {
        if ((dragging.axes() & (1 << axis)) == 0) continue;
        if ((dragging.sides() & (1 << axis)) == 0)
          min[axis] = Math.min(max[axis], Math.addExact(min[axis], delta[axis]));
        else max[axis] = Math.max(min[axis], Math.addExact(max[axis], delta[axis]));
      }
      value = new MemberValue.BoxValue(new Span(point(min), point(max)));
    }
  }

  private long delta(int axisMask, double movement) {
    return (dragging.axes() & axisMask) == 0 ? 0 : snap(movement);
  }

  /// Returns the single member change, or null for a click or a drag back to the starting cell.
  public Change release() {
    if (dragging == null) return null;
    var change =
        value.equals(before)
            ? null
            : new Change(shape.id().member(), (MemberValue) shapes.withValue(shape.id(), value));
    dragging = null;
    before = null;
    return change;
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
