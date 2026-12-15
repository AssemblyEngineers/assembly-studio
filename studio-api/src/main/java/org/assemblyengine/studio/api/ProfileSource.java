package org.assemblyengine.studio.api;

import java.util.List;
import java.util.Objects;

/// Supplies a read-only vertical section for Studio's profile view. All lines share the same
/// distance and height axes. Studio reads and subscribes on the EDT. Publish prepared snapshots so
/// reads and subscription can return promptly.
public interface ProfileSource {
  /// A point on the shared profile axes, measured in blocks.
  ///
  /// @param distance the finite, nonnegative distance from the start of the section
  /// @param height the finite vertical coordinate, increasing upward
  record Point(double distance, double height) {
    /// Creates a point with a nonnegative distance and finite coordinates.
    ///
    /// @param distance the distance from the start of the section, in blocks
    /// @param height the vertical coordinate, in blocks
    /// @throws IllegalArgumentException if either coordinate is nonfinite or the distance is
    ///   negative
    public Point {
      if (!Double.isFinite(distance) || distance < 0 || !Double.isFinite(height)) {
        throw new IllegalArgumentException(
            "A profile point needs a nonnegative distance and finite coordinates.");
      }
    }
  }

  /// One continuous run of a profile series. Use several runs with the same label for a series with
  /// gaps.
  ///
  /// @param label the nonblank legend label that groups this run within its source
  /// @param points an immutable copy of at least two points in nondecreasing distance order. Equal
  ///   distances allow a vertical segment.
  /// @param colorToken the [Tokens#color(String) Studio color token], or an empty string to use the
  ///   chart's series palette
  record Line(String label, List<Point> points, String colorToken) {
    /// Captures one continuous run of the series.
    ///
    /// @param label the nonblank legend label
    /// @param points the section coordinates in drawing order
    /// @param colorToken the token for the run's color, or an empty string for the series palette
    /// @throws IllegalArgumentException if the label is null or blank, there are fewer than two
    ///   points, or a distance decreases
    /// @throws NullPointerException if the color token, point list or a point is null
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

    /// Creates a run using the chart's series palette.
    ///
    /// @param label the nonblank legend label
    /// @param points at least two points in nondecreasing distance order
    public Line(String label, List<Point> points) {
      this(label, points, "");
    }
  }

  /// Matching labels in this source share one legend entry in first-seen order and use the first
  /// run's color token. The runs are drawn separately. Other sources have their own series even if
  /// their labels match.
  ///
  /// @return a snapshot of the runs in display order, or an empty list to clear this source
  List<Line> lines();

  /// Subscribes before Studio takes its initial snapshot. Publish new values before signalling a
  /// change. Studio rereads the runs and scale preference on the EDT and may coalesce signals.
  ///
  /// @param changed the Studio callback to signal from any thread when the source changes
  /// @return an idempotent unsubscribe registration that Studio closes on the EDT
  Registration listen(Runnable changed);

  /// Requests a common scale for distance and height so a shape keeps its proportions. Studio can
  /// use this scale when every series being drawn requests it and the axes can share a scale.
  ///
  /// @return whether this source requests equal scale on both axes
  default boolean sideOn() {
    return false;
  }
}
