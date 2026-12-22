package org.assemblyengine.studio.view3d;

import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Consumer;
import org.assemblyengine.studio.api.ProfileSource;

/// What one profile source supplied, as Studio last read it.
///
/// @param sideOn whether the source asked for one scale on both axes
/// @param picked hands a pick back to the source, and does nothing once the source has gone
record ProfileData(
    List<ProfileView.Series> series,
    List<ProfileSource.Band> bands,
    List<ProfileSource.Marker> markers,
    boolean sideOn,
    Optional<String> element,
    OptionalDouble selectedAt,
    Consumer<ProfileSource.Pick> picked) {
  /// A source that has not been read.
  static final ProfileData NONE =
      new ProfileData(
          List.of(),
          List.of(),
          List.of(),
          false,
          Optional.empty(),
          OptionalDouble.empty(),
          pick -> {});

  /// Whether the source gives the chart anything to draw. A selected distance alone is not a chart.
  boolean draws() {
    return !series.isEmpty() || !bands.isEmpty() || !markers.isEmpty();
  }
}
