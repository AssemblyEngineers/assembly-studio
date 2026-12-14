package org.assemblyengine.studio.api;

import java.util.List;
import java.util.Objects;

/// Supplies a read-only vertical section for Studio's profile view. All lines share the same
/// distance and height axes. Studio reads and subscribes on the event dispatch thread; neither
/// operation should block.
public interface ProfileSource {
  /// Distance along the section and height, both in blocks. Distance is nonnegative and both
  /// coordinates are finite.
  record Point(double distance, double height) {
    public Point {
      if (!Double.isFinite(distance) || distance < 0 || !Double.isFinite(height)) {
        throw new IllegalArgumentException(
            "A profile point needs a nonnegative distance and finite coordinates.");
      }
    }
  }

  /// One continuous run with a nonblank legend label and at least two points in nondecreasing
  /// distance order. Equal distances describe a vertical segment. The points are defensively
  /// copied.
  record Line(String label, List<Point> points, String colorToken) {
    public Line {
      if (label == null || label.isBlank()) {
        throw new IllegalArgumentException("A profile line needs a label.");
      }
      Objects.requireNonNull(colorToken);
      points = List.copyOf(points);
      if (points.size() < 2) {
        throw new IllegalArgumentException(
            "The profile line " + label + " needs at least two points.");
      }
      double previous = points.getFirst().distance();
      for (int i = 1; i < points.size(); i++) {
        double distance = points.get(i).distance();
        if (distance < previous) {
          throw new IllegalArgumentException(
              "The profile line " + label + " has decreasing distances.");
        }
        previous = distance;
      }
    }

    /// Uses the host's ordinary series palette when no token is supplied.
    public Line(String label, List<Point> points) {
      this(label, points, "");
    }
  }

  /// Returns immutable runs, or an empty list. Within this source, runs with the same label share a
  /// color and legend entry in first-seen order but are never joined. Supply the same color token
  /// for all runs in a series. Matching labels from different sources are separate series.
  List<Line> lines();

  /// Subscribes to changes and returns an idempotent unsubscribe registration closed on the event
  /// dispatch thread. After publishing a new snapshot, the source may signal `changed` from any
  /// thread. A signal requests a fresh snapshot; Studio may coalesce multiple signals.
  Registration listen(Runnable changed);

  /// Whether Studio draws this source side on, with a block along the distance as long as a block
  /// of height, so a shape such as a structure's outline keeps its proportions. Studio draws side
  /// on only while every source on the chart asks for it; otherwise each axis fills the chart.
  default boolean sideOn() {
    return false;
  }
}
