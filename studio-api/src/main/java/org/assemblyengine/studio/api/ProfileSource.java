package org.assemblyengine.studio.api;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.regex.Pattern;

/// Supplies a read-only vertical section for Studio's profile chart, which shows in the preview's
/// Profile view and in the profile panel below it. Lines, bands and markers share the same distance
/// and height axes. Studio reads and subscribes on the EDT. Publish prepared snapshots so reads and
/// subscription can return promptly.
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

  /// One continuous fill between an upper and a lower run, such as ground, cover or water. Studio
  /// fills it where both runs have a value, which is between the later of their first distances and
  /// the earlier of their last ones, and takes each run to be straight between its points. Bands
  /// are translucent and lie under every line and marker, a later band over an earlier one. Use
  /// several bands with the same label for a fill with gaps.
  ///
  /// @param label the nonblank legend label that groups this band within its source
  /// @param upper an immutable copy of at least two points in nondecreasing distance order
  /// @param lower an immutable copy of at least two points in nondecreasing distance order
  /// @param colorToken the [Tokens#color(String) Studio color token], or an empty string to use the
  ///   chart's series palette
  record Band(String label, List<Point> upper, List<Point> lower, String colorToken) {
    /// Captures one continuous fill.
    ///
    /// @param label the nonblank legend label
    /// @param upper the top of the fill, in distance order
    /// @param lower the bottom of the fill, in distance order
    /// @param colorToken the token for the fill, or an empty string for the series palette
    /// @throws IllegalArgumentException if the label is null or blank, a run has fewer than two
    ///   points, or a distance decreases
    /// @throws NullPointerException if the color token, a run or a point is null
    public Band {
      if (label == null || label.isBlank()) {
        throw new IllegalArgumentException("A profile band needs a label.");
      }
      Objects.requireNonNull(colorToken);
      upper = run("The upper run of the profile band " + label, upper);
      lower = run("The lower run of the profile band " + label, lower);
    }

    private static List<Point> run(String name, List<Point> points) {
      var copy = List.copyOf(points);
      if (copy.size() < 2) {
        throw new IllegalArgumentException(name + " needs at least two points.");
      }
      for (int i = 1; i < copy.size(); i++) {
        if (copy.get(i).distance() < copy.get(i - 1).distance()) {
          throw new IllegalArgumentException(name + " has decreasing distances.");
        }
      }
      return copy;
    }
  }

  /// What became of the thing a marker stands for. The chart tells the states apart by the shape of
  /// the marker's head and the style of its stem as well as by color.
  enum MarkerState {
    /// Where the design puts it.
    NORMAL,
    /// Somewhere other than where the design asks for it.
    MOVED,
    /// Left out. The stem is dashed.
    SKIPPED,
    /// In need of attention.
    WARNING
  }

  /// A vertical mark at one distance, such as a bridge support. The builder can point at it, click
  /// it, or choose it by its label from the keyboard.
  ///
  /// @param id names the marker within its source, so ids must be unique in one [#markers()] list
  /// @param distance the finite, nonnegative distance from the start of the section, in blocks
  /// @param low the finite height the mark starts at
  /// @param high the finite height the mark ends at, not below `low`
  /// @param label a short nonblank name on one line. Studio leaves it off the chart where it would
  ///   cover another label or a marker, and keeps it in the hover text
  /// @param state what became of the thing
  /// @param cells the cells the marker stands for, with both corners included. Studio frames them
  ///   in 3D when the builder picks the marker
  record Marker(
      String id,
      double distance,
      double low,
      double high,
      String label,
      MarkerState state,
      Optional<Jobs.Box> cells) {
    private static final Pattern BREAK = Pattern.compile("\\R");

    /// Captures one marker.
    ///
    /// @param id the id, unique in its source
    /// @param distance the distance from the start of the section
    /// @param low the lower height
    /// @param high the upper height
    /// @param label one line of text
    /// @param state the state the chart draws
    /// @param cells the cells to frame, or empty
    /// @throws IllegalArgumentException if the id or label is blank, the label has a line break, a
    ///   number is nonfinite, the distance is negative, `high` is below `low`, or the box has a
    ///   lowest corner above its highest one
    /// @throws NullPointerException if the id, label, state, cells or a corner of the box is null
    public Marker {
      Objects.requireNonNull(id, "id");
      Objects.requireNonNull(label, "label");
      Objects.requireNonNull(state, "state");
      Objects.requireNonNull(cells, "cells");
      if (id.isBlank()) throw new IllegalArgumentException("A profile marker needs an id.");
      if (label.isBlank() || BREAK.matcher(label).find()) {
        throw new IllegalArgumentException(
            "The profile marker " + id + " needs a label of one line.");
      }
      if (!Double.isFinite(distance)
          || distance < 0
          || !Double.isFinite(low)
          || !Double.isFinite(high)
          || high < low) {
        throw new IllegalArgumentException(
            "The profile marker "
                + id
                + " needs a nonnegative distance and finite heights, the lower one first.");
      }
      cells.ifPresent(box -> requireOrdered(id, box));
    }

    private static void requireOrdered(String id, Jobs.Box box) {
      var min = Objects.requireNonNull(box.min(), "min");
      var max = Objects.requireNonNull(box.max(), "max");
      if (min.x() > max.x() || min.y() > max.y() || min.z() > max.z()) {
        throw new IllegalArgumentException(
            "The cells of the profile marker " + id + " have their corners the wrong way round.");
      }
    }

    /// Creates a marker that stands for no cells.
    ///
    /// @param id the id, unique in its source
    /// @param distance the distance from the start of the section
    /// @param low the lower height
    /// @param high the upper height
    /// @param label one line of text
    /// @param state the state the chart draws
    public Marker(
        String id, double distance, double low, double high, String label, MarkerState state) {
      this(id, distance, low, high, label, state, Optional.empty());
    }
  }

  /// What the builder picked on the chart.
  ///
  /// @param distance the distance picked, or the distance of the picked marker
  /// @param marker the id of the picked marker, or empty when a distance was picked
  record Pick(double distance, Optional<String> marker) {
    /// Requires the marker choice.
    ///
    /// @param distance the distance, in blocks
    /// @param marker the marker's id, or empty
    /// @throws NullPointerException if the optional is null
    public Pick {
      Objects.requireNonNull(marker, "marker");
    }
  }

  /// Matching labels in this source share one legend entry in first-seen order and use the first
  /// run's color token. The runs are drawn separately. Other sources have their own series even if
  /// their labels match.
  ///
  /// @return a snapshot of the runs in display order, or an empty list to clear this source
  List<Line> lines();

  /// Subscribes before Studio takes its initial snapshot. Publish new values before signalling a
  /// change. Studio rereads the runs, bands, markers, element, selected distance and scale
  /// preference on the EDT and may coalesce signals.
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

  /// Read on the EDT with [#lines()], at the start and after each change signal.
  ///
  /// @return a snapshot of the fills in drawing order, or an empty list for none. Bands with one
  ///   label share a legend entry and the first band's color token
  default List<Band> bands() {
    return List.of();
  }

  /// Read on the EDT with [#lines()], at the start and after each change signal.
  ///
  /// @return a snapshot of the markers, or an empty list for none. Ids must be unique in it
  default List<Marker> markers() {
    return List.of();
  }

  /// Ties the source to one element, so that the chart can follow the selection. Studio shows the
  /// sources of the element the builder selected last among those that have a source, together with
  /// every source that names no element. Selecting nothing, or an element no source names, leaves
  /// the chart as it was. Read on the EDT with [#lines()].
  ///
  /// @return the element's name as the design declares it, or empty to show the source whatever is
  ///   selected
  default Optional<String> element() {
    return Optional.empty();
  }

  /// Marks where the current selection lies on the section. Signal a change through [#listen] when
  /// it moves. Read on the EDT with [#lines()].
  ///
  /// @return a finite, nonnegative distance for the chart to draw a line at, or empty for none
  default OptionalDouble selectedAt() {
    return OptionalDouble.empty();
  }

  /// Called on the EDT when the builder picks on the chart: a marker, by clicking it or choosing it
  /// from the keyboard, or a distance, by clicking elsewhere in the chart. A marker reaches only
  /// the source that supplied it, after Studio has asked the 3D view to frame its cells. A distance
  /// reaches every source the chart shows. Return quickly.
  ///
  /// @param pick what was picked
  default void picked(Pick pick) {}
}
