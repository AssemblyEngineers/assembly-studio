package org.assemblyengine.studio.cli;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/** Registration and delivery of notices keyed by site path. Callers resolve aliases. */
public final class SiteListeners<T> {
  private final Map<Path, List<Registration<T>>> sites = new HashMap<>();

  private static final class Registration<T> {
    private final T listener;

    private Registration(T listener) {
      this.listener = Objects.requireNonNull(listener);
    }
  }

  /** Returns an idempotent removal for this registration. */
  public synchronized Runnable add(Path site, T listener) {
    var registration = new Registration<>(listener);
    sites
        .computeIfAbsent(Objects.requireNonNull(site), ignored -> new ArrayList<>())
        .add(registration);
    return () -> remove(site, registration);
  }

  private synchronized void remove(Path site, Registration<T> registration) {
    var current = sites.get(site);
    // An old handle only removes its own registration, even if the same listener was added again.
    if (current != null && current.remove(registration) && current.isEmpty()) sites.remove(site);
  }

  public synchronized int size() {
    return sites.values().stream().mapToInt(List::size).sum();
  }

  private synchronized List<Registration<T>> snapshot(Path site) {
    return List.copyOf(sites.getOrDefault(site, List.of()));
  }

  /// Call outside the event owner's locks. A removal leaves a snapshot already in flight intact.
  public void publish(Path site, Consumer<? super T> deliver) {
    for (var registration : snapshot(site)) {
      try {
        deliver.accept(registration.listener);
      } catch (RuntimeException ignored) {
        // An observer cannot prevent other observers from seeing a published state change.
      }
    }
  }
}
