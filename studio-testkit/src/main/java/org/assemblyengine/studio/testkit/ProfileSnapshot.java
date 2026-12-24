package org.assemblyengine.studio.testkit;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.stream.Stream;
import org.assemblyengine.studio.api.ProfileSource;

/// What one profile source supplied when [FakeStudioContext] last read it.
///
/// @param lines the runs in the source's order
/// @param bands the fills in drawing order
/// @param markers the markers, whose ids are distinct
/// @param element the element the source is tied to, or empty for a source shown whatever is
///   selected
/// @param selectedAt where the source marks the current selection, or empty
/// @param sideOn whether the source asked for one scale on both axes
public record ProfileSnapshot(
    List<ProfileSource.Line> lines,
    List<ProfileSource.Band> bands,
    List<ProfileSource.Marker> markers,
    Optional<String> element,
    OptionalDouble selectedAt,
    boolean sideOn) {
  /// Copies the lists so that a source that changes its own cannot change what was read.
  ///
  /// @param lines the runs
  /// @param bands the fills
  /// @param markers the markers
  /// @param element the element, or empty
  /// @param selectedAt the marked distance, or empty
  /// @param sideOn the scale request
  /// @throws NullPointerException if a list, an entry or an optional is null
  public ProfileSnapshot {
    lines = List.copyOf(lines);
    bands = List.copyOf(bands);
    markers = List.copyOf(markers);
    Objects.requireNonNull(element, "element");
    Objects.requireNonNull(selectedAt, "selectedAt");
  }

  // Where the section ends: the furthest distance anything here reaches.
  double length() {
    var ends =
        Stream.of(
            lines.stream().map(line -> line.points().getLast()),
            bands.stream().map(band -> band.upper().getLast()),
            bands.stream().map(band -> band.lower().getLast()));
    double runs =
        ends.flatMap(end -> end).mapToDouble(ProfileSource.Point::distance).max().orElse(0);
    return Math.max(
        runs, markers.stream().mapToDouble(ProfileSource.Marker::distance).max().orElse(0));
  }

  // A marked distance alone gives the chart nothing to draw.
  boolean draws() {
    return !lines.isEmpty() || !bands.isEmpty() || !markers.isEmpty();
  }
}
