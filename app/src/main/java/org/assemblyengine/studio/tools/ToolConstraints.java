package org.assemblyengine.studio.tools;

import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ToolClient.Axis;
import org.assemblyengine.studio.serve.ToolClient.HandlePoint;
import org.assemblyengine.studio.serve.ToolClient.HandleSpec;

/// The local drag preview uses the same axis, snap and range order as the engine.
public final class ToolConstraints {
  private ToolConstraints() {}

  public static Point constrain(HandleSpec spec, HandlePoint current, Point candidate) {
    var position = current.position();
    var range = current.range().orElse(null);
    return new Point(
        spec.axes().contains(Axis.X)
            ? coordinate(
                candidate.x(),
                spec.snap(),
                range == null ? Long.MIN_VALUE : range.min().x(),
                range == null ? Long.MAX_VALUE : range.max().x())
            : position.x(),
        spec.axes().contains(Axis.Y)
            ? coordinate(
                candidate.y(),
                spec.snap(),
                range == null ? Long.MIN_VALUE : range.min().y(),
                range == null ? Long.MAX_VALUE : range.max().y())
            : position.y(),
        spec.axes().contains(Axis.Z)
            ? coordinate(
                candidate.z(),
                spec.snap(),
                range == null ? Long.MIN_VALUE : range.min().z(),
                range == null ? Long.MAX_VALUE : range.max().z())
            : position.z());
  }

  private static long coordinate(long value, long snap, long min, long max) {
    long remainder = value % snap;
    long delta;
    if (remainder < 0) {
      delta = -remainder > snap / 2 ? -snap - remainder : -remainder;
    } else {
      delta = remainder >= snap - remainder ? snap - remainder : -remainder;
    }
    // An unbounded rounded coordinate can lie just beyond the signed integer domain.
    long rounded =
        delta > 0 && value > Long.MAX_VALUE - delta
            ? Long.MAX_VALUE
            : delta < 0 && value < Long.MIN_VALUE - delta ? Long.MIN_VALUE : value + delta;
    return Math.clamp(rounded, min, max);
  }
}
