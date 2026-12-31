package org.assemblyengine.studio.workspace;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.Callable;
import java.util.function.Function;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.extensions.ExtensionCalls;
import org.assemblyengine.studio.theme.StudioTheme;

/// A module's profile source, with every call into it inside the guard that stops one failing
/// module without the others. A part that fails, or that the chart cannot draw, is left empty and
/// the rest of the source is still drawn.
record GuardedProfile(
    String component, String id, ProfileSource source, Function<String, String> qualified)
    implements ProfileSource {
  @Override
  public List<Line> lines() {
    return read(() -> drawableLines(List.copyOf(source.lines())), List.of());
  }

  @Override
  public List<Band> bands() {
    return read(() -> drawableBands(List.copyOf(source.bands())), List.of());
  }

  @Override
  public List<Marker> markers() {
    return read(() -> distinct(List.copyOf(source.markers())), List.of());
  }

  @Override
  public Optional<String> element() {
    return read(() -> Objects.requireNonNull(source.element()).map(qualified), Optional.empty());
  }

  @Override
  public OptionalDouble selectedAt() {
    return read(() -> onSection(source.selectedAt()), OptionalDouble.empty());
  }

  @Override
  public boolean sideOn() {
    return read(source::sideOn, false);
  }

  @Override
  public void picked(Pick pick) {
    ExtensionCalls.run(component, "action profile " + id, () -> source.picked(pick));
  }

  @Override
  public Registration listen(Runnable changed) {
    var subscription =
        ExtensionCalls.call(
            component,
            "subscribe to profile " + id,
            () -> Objects.requireNonNull(source.listen(changed)),
            () -> null);
    return () -> {
      if (subscription != null)
        ExtensionCalls.run(component, "close profile " + id, subscription::close);
    };
  }

  private <T> T read(Callable<T> call, T fallback) {
    return ExtensionCalls.call(component, "profile " + id, call, () -> fallback);
  }

  private static List<Line> drawableLines(List<Line> lines) {
    for (var line : lines) known(line.colorToken());
    return lines;
  }

  private static List<Band> drawableBands(List<Band> bands) {
    for (var band : bands) known(band.colorToken());
    return bands;
  }

  /// A color no token names would fail every paint of the chart, so it fails here, once.
  private static void known(String colorToken) {
    if (!colorToken.isEmpty()) StudioTheme.color(colorToken);
  }

  private static List<Marker> distinct(List<Marker> markers) {
    var seen = new HashSet<String>();
    for (var marker : markers)
      if (!seen.add(marker.id()))
        throw new IllegalArgumentException("Two profile markers have the id " + marker.id() + ".");
    return markers;
  }

  private static OptionalDouble onSection(OptionalDouble at) {
    if (at.isPresent() && !(at.getAsDouble() >= 0 && Double.isFinite(at.getAsDouble())))
      throw new IllegalArgumentException(
          "The selected distance of a profile must be finite and not negative.");
    return at;
  }
}
