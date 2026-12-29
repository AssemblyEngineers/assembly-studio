package org.assemblyengine.studio.view3d;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.jspecify.annotations.Nullable;

/// A [SceneSource] whose source can be replaced while the pane that draws it keeps running.
///
/// The pane subscribes to its source once, so a scene that is rebuilt (a streamer for another
/// snapshot) cannot be handed to the pane again. This stands in for it: it draws whatever [#use]
/// last gave it, shows nothing before that, and tells the pane to look again at each change of
/// source or of what the source holds.
public final class SwitchingScene implements SceneSource {
  private static final SceneSource NOTHING =
      new SceneSource() {
        @Override
        public @Nullable TextureAtlas atlas() {
          return null;
        }

        @Override
        public List<TileMesh> meshes() {
          return List.of();
        }

        @Override
        public void onChange(Runnable listener) {}
      };

  private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
  private volatile SceneSource current;

  /// Starts with `first`, or with nothing to draw for null.
  public SwitchingScene(@Nullable SceneSource first) {
    current = first == null ? NOTHING : first;
    subscribe(current);
  }

  /// Draws `next` from now on, or nothing for null. Its meshes replace the old source's in the
  /// view, and a change in the old source is no longer passed on.
  public void use(@Nullable SceneSource next) {
    var replacement = next == null ? NOTHING : next;
    current = replacement;
    subscribe(replacement);
    fire();
  }

  private void subscribe(SceneSource source) {
    source.onChange(() -> {
      // A source that was replaced still calls its listener, and must not redraw the view.
      if (current == source) fire();
    });
  }

  private void fire() {
    for (var listener : listeners) listener.run();
  }

  @Override
  public @Nullable TextureAtlas atlas() {
    return current.atlas();
  }

  @Override
  public List<TileMesh> meshes() {
    return current.meshes();
  }

  @Override
  public List<TileMesh> designMeshes() {
    return current.designMeshes();
  }

  @Override
  public @Nullable BlockMeshes blocks() {
    return current.blocks();
  }

  @Override
  public DesignCells designCells() {
    return current.designCells();
  }

  @Override
  public List<TileMesh> highlightMeshes() {
    return current.highlightMeshes();
  }

  @Override
  public SceneComparison comparison() {
    return current.comparison();
  }

  @Override
  public List<TileMesh> planMeshes() {
    return current.planMeshes();
  }

  @Override
  public List<TileMesh> findingMeshes() {
    return current.findingMeshes();
  }

  @Override
  public void onChange(Runnable listener) {
    listeners.add(listener);
  }

  @Override
  public void removeChangeListener(Runnable listener) {
    listeners.remove(listener);
  }
}
