package org.assemblyengine.studio.workspace.dock;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The panes of one workspace window.
///
/// Each workspace owns its own registry, so a second window never sees the first one's panes. Hosts
/// read the registry to build the layout, the stripe and the View menu; nothing else lists panes.
public final class PaneRegistry {
  /// Changes after subscription only, delivered synchronously on the caller's event thread.
  public interface Listener {
    void added(PaneSpec spec);

    void removed(PaneSpec spec);
  }

  private final List<PaneSpec> panes = new ArrayList<>();
  private final List<Listener> listeners = new ArrayList<>();

  /// Adds a pane.
  ///
  /// @throws IllegalArgumentException when a pane with this id is already registered
  public void register(PaneSpec spec) {
    if (find(spec.id()) != null) {
      throw new IllegalArgumentException("Pane " + spec.id() + " is already registered.");
    }
    panes.add(spec);
    for (var listener : List.copyOf(listeners)) listener.added(spec);
  }

  /// Removes only this pane.
  public boolean remove(String id) {
    var spec = find(id);
    if (spec == null) return false;
    panes.remove(spec);
    for (var listener : List.copyOf(listeners)) listener.removed(spec);
    return true;
  }

  /// Subscribes to future changes. Read [#panes()] for initial contents before subscribing.
  /// Registration, subscription and removal belong on the EDT once a host owns the registry. The
  /// returned operation unsubscribes and may be called more than once.
  public Runnable subscribe(Listener listener) {
    listeners.add(listener);
    return () -> listeners.remove(listener);
  }

  /// Every pane, in registration order.
  public List<PaneSpec> panes() {
    return List.copyOf(panes);
  }

  /// The panes of a region, lowest order first. Panes of equal order keep their registration order.
  public List<PaneSpec> inRegion(PaneRegion region) {
    return panes.stream()
        .filter(spec -> spec.region() == region)
        .sorted(Comparator.comparingInt(PaneSpec::order))
        .toList();
  }

  /// The pane with this id, or null.
  public @Nullable PaneSpec find(String id) {
    for (var spec : panes) {
      if (spec.id().equals(id)) return spec;
    }
    return null;
  }

  /// The task panes the rail switches between.
  public List<PaneSpec> stripeEntries() {
    var left = inRegion(PaneRegion.LEFT);
    return left.size() > 1 ? left : List.of();
  }

  /// The drawer's tabs, which the rail toggles from its foot.
  public List<PaneSpec> drawerEntries() {
    return inRegion(PaneRegion.BOTTOM);
  }

  /// The ids of the actions that show a pane, for the View menu, in registration order.
  public List<String> viewActions() {
    return panes.stream().map(PaneSpec::viewAction).filter(a -> a != null).toList();
  }

  /// The default layout the registry describes.
  public PaneLayout defaultLayout() {
    return PaneLayout.of(this);
  }
}
