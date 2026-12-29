package org.assemblyengine.studio.view3d;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Registration;
import org.jspecify.annotations.Nullable;

/// The profile lines for the demo workspace. Tests can replace them and publish a change.
///
/// It describes a stretch of road that enters a hill by a tunnel: the ground above, the road's
/// surface and the tunnel's ceiling.
public final class TestProfile implements ProfileSource {
  private final List<Listener> listeners = new CopyOnWriteArrayList<>();
  private volatile List<Line> lines;

  /// The road and the hill above it.
  public TestProfile() {
    this(road());
  }

  /// Draws `lines`, which a test can change with [#set].
  public TestProfile(List<Line> lines) {
    this.lines = List.copyOf(lines);
  }

  /// Replaces the lines and tells the listeners.
  public void set(List<Line> next) {
    lines = List.copyOf(next);
    for (var listener : listeners) listener.signal();
  }

  private static List<Line> road() {
    double groundAtBend = 80 + Math.hypot(40, 10);
    double hillStep = Math.hypot(40, 20);
    double roadAtBend = 60 + Math.hypot(60, 10);
    double roadInHill = roadAtBend + Math.hypot(60, 30);
    double ceilingAtBend = Math.hypot(40, 10);
    return List.of(
        new Line(
            "Ground",
            List.of(
                new Point(0, 70),
                new Point(40, 74),
                new Point(80, 86),
                new Point(groundAtBend, 92),
                new Point(groundAtBend + hillStep, 88),
                new Point(groundAtBend + 2 * hillStep, 78),
                new Point(groundAtBend + 2 * hillStep + 40, 72))),
        new Line(
            "Road",
            List.of(
                new Point(0, 70),
                new Point(60, 71),
                new Point(roadAtBend, 72),
                new Point(roadInHill, 73),
                new Point(roadInHill + Math.hypot(60, 10), 72))),
        new Line(
            "Tunnel ceiling",
            List.of(
                new Point(0, 77),
                new Point(ceilingAtBend, 77),
                new Point(ceilingAtBend + Math.hypot(50, 25), 78))));
  }

  @Override
  public List<Line> lines() {
    return lines;
  }

  @Override
  public Registration listen(Runnable changed) {
    var listener = new Listener(Objects.requireNonNull(changed));
    listeners.add(listener);
    return listener;
  }

  private final class Listener implements Registration {
    private @Nullable Runnable changed;

    Listener(Runnable changed) {
      this.changed = changed;
    }

    synchronized void signal() {
      if (changed != null) changed.run();
    }

    @Override
    public synchronized void close() {
      changed = null;
      listeners.remove(this);
    }
  }
}
