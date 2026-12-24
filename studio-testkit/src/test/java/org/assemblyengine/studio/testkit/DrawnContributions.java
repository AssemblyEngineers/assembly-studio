package org.assemblyengine.studio.testkit;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;

/// Overlays and profile sources whose contents a test sets.
final class DrawnContributions {
  private DrawnContributions() {}

  static final class Source implements ProfileSource {
    List<Line> lines = List.of();
    List<Band> bands = List.of();
    List<Marker> markers = List.of();
    String element;
    OptionalDouble selectedAt = OptionalDouble.empty();
    boolean sideOn;
    RuntimeException failure;
    final List<Pick> picks = new ArrayList<>();
    final List<Runnable> listeners = new ArrayList<>();
    final List<String> reads = new ArrayList<>();
    Runnable onPick = () -> {};
    Runnable onRead = () -> {};

    @Override
    public List<Line> lines() {
      reads.add("lines");
      if (failure != null) throw failure;
      var read = lines;
      onRead.run();
      return read;
    }

    @Override
    public List<Band> bands() {
      reads.add("bands");
      return bands;
    }

    @Override
    public List<Marker> markers() {
      reads.add("markers");
      return markers;
    }

    @Override
    public Optional<String> element() {
      reads.add("element");
      return Optional.ofNullable(element);
    }

    @Override
    public OptionalDouble selectedAt() {
      reads.add("selectedAt");
      return selectedAt;
    }

    @Override
    public boolean sideOn() {
      reads.add("sideOn");
      return sideOn;
    }

    @Override
    public void picked(Pick pick) {
      picks.add(pick);
      onPick.run();
    }

    @Override
    public Registration listen(Runnable changed) {
      reads.add("listen");
      listeners.add(changed);
      return () -> listeners.remove(changed);
    }

    void signal() {
      List.copyOf(listeners).forEach(Runnable::run);
    }
  }

  static Source line(String label) {
    var source = new Source();
    source.lines = List.of(run(label, 0, 10));
    return source;
  }

  static ProfileSource.Line run(String label, double from, double to) {
    return new ProfileSource.Line(
        label, List.of(new ProfileSource.Point(from, 1), new ProfileSource.Point(to, 2)));
  }

  static ProfileSource.Marker marker(String id, double along) {
    return new ProfileSource.Marker(
        id, along, 0, 4, id.toUpperCase(java.util.Locale.ROOT), ProfileSource.MarkerState.NORMAL);
  }

  static Workspace.Point at(double x, double y, double z) {
    return new Workspace.Point(x, y, z);
  }

  static Workspace.Selected selected(String... elements) {
    return new Workspace.Selected(
        java.util.Arrays.stream(elements)
            .map(name -> new Workspace.Element(name, Optional.of("site.ae")))
            .toList());
  }

  static void close(FakeStudioContext context) {
    Edt.call(() -> {
      context.close();
      return null;
    });
  }

  static Viewport.Overlay overlay(Viewport.Primitive... primitives) {
    return new Viewport.Overlay(List.of(primitives));
  }
}
