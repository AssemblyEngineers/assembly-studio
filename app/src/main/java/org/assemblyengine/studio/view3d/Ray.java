package org.assemblyengine.studio.view3d;

import org.jspecify.annotations.Nullable;

/// A half line in block coordinates, which picking walks through the design cells.
///
/// @param origin where it starts, as x, y and z
/// @param direction which way it goes. It need not be a unit vector, but it must not be zero.
public record Ray(double[] origin, double[] direction) {
  public Ray {
    if (origin.length != 3 || direction.length != 3)
      throw new IllegalArgumentException("A ray has three coordinates");
    if (direction[0] == 0 && direction[1] == 0 && direction[2] == 0)
      throw new IllegalArgumentException("A ray needs a direction");
    origin = origin.clone();
    direction = direction.clone();
  }

  /// Where the ray is inside the box from `min` to `max`, as the distances along it, in lengths of
  /// its direction, at which it enters and leaves, or null when it misses. A ray that starts inside
  /// the box enters it at 0, and one behind it misses.
  double @Nullable [] crossing(double[] min, double[] max) {
    double near = 0;
    double far = Double.POSITIVE_INFINITY;
    for (int axis = 0; axis < 3; axis++) {
      if (direction[axis] == 0) {
        if (origin[axis] < min[axis] || origin[axis] > max[axis]) return null;
        continue;
      }
      double a = (min[axis] - origin[axis]) / direction[axis];
      double b = (max[axis] - origin[axis]) / direction[axis];
      near = Math.max(near, Math.min(a, b));
      far = Math.min(far, Math.max(a, b));
      if (near > far) return null;
    }
    return new double[] {near, far};
  }
}
