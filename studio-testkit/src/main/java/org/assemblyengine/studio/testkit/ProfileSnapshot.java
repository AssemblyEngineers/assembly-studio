package org.assemblyengine.studio.testkit;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.stream.Stream;
import org.assemblyengine.studio.api.ProfileSource;

/// What one profile source supplied when [FakeStudioContext] last read it. Compare its parts: two
/// snapshots are equal only if they are one object.
public final class ProfileSnapshot {
  private final List<ProfileSource.Line> lines;
  private final List<ProfileSource.Band> bands;
  private final List<ProfileSource.Marker> markers;
  private final Optional<String> element;
  private final OptionalDouble selectedAt;
  private final boolean sideOn;

  // Copies the lists so that a source that changes its own cannot change what was read.
  ProfileSnapshot(
      List<ProfileSource.Line> lines,
      List<ProfileSource.Band> bands,
      List<ProfileSource.Marker> markers,
      Optional<String> element,
      OptionalDouble selectedAt,
      boolean sideOn) {
    this.lines = List.copyOf(lines);
    this.bands = List.copyOf(bands);
    this.markers = List.copyOf(markers);
    this.element = Objects.requireNonNull(element, "element");
    this.selectedAt = Objects.requireNonNull(selectedAt, "selectedAt");
    this.sideOn = sideOn;
  }

  /// {@return the runs in the source's order}
  public List<ProfileSource.Line> lines() {
    return lines;
  }

  /// {@return the fills in drawing order}
  public List<ProfileSource.Band> bands() {
    return bands;
  }

  /// {@return the markers, whose ids are distinct}
  public List<ProfileSource.Marker> markers() {
    return markers;
  }

  /// {@return the element the source is tied to, or empty for a source shown whatever is selected}
  public Optional<String> element() {
    return element;
  }

  /// {@return where the source marks the current selection, or empty}
  public OptionalDouble selectedAt() {
    return selectedAt;
  }

  /// {@return whether the source asked for one scale on both axes}
  public boolean sideOn() {
    return sideOn;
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
