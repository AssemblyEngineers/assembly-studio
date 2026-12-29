package org.assemblyengine.studio.view3d;

import java.util.List;
import org.jspecify.annotations.Nullable;

/// Supplies the atlas and meshes for the tiles in view.
///
/// The renderer reads the source on its render thread. The event thread can read published
/// snapshots such as [#meshes()] and status such as [#designCells()] while updates are in progress.
public interface SceneSource {
  /// The texture atlas, or null while there is none.
  @Nullable TextureAtlas atlas();

  /// Returns the published world mesh snapshot without blocking or building meshes. A caller can
  /// capture the list reference on the event thread and sample its geometry on a worker.
  ///
  /// Publish replacement lists safely across threads. The list and its meshes, including vertex
  /// buffers, must remain unchanged after publication because readers can retain an old snapshot.
  /// The same list reference identifies the same snapshot. A new list can contain the same meshes.
  ///
  /// The renderer uses tile keys to decide which meshes to upload or free.
  List<TileMesh> meshes();

  /// The tiles of the design layer, drawn over the world with their marks. None by default.
  default List<TileMesh> designMeshes() {
    return List.of();
  }

  /// Builds cells as blocks with the textures of [#atlas], or null while there are none. The object
  /// changes when the textures do, and meshes made with the one before no longer match them.
  default @Nullable BlockMeshes blocks() {
    return null;
  }

  enum DesignCells {
    NONE,
    CURRENT,
    OLDER
  }

  /// Which design cells are drawn now, readable on the event thread for the viewport caption.
  default DesignCells designCells() {
    return designMeshes().isEmpty() ? DesignCells.NONE : DesignCells.CURRENT;
  }

  /// The boxes that mark the selected element's cells, drawn last as a translucent tint. None by
  /// default.
  default List<TileMesh> highlightMeshes() {
    return List.of();
  }

  /// The world before and after a change, drawn in place of the design. While there is one,
  /// [#designMeshes] gives the blocks of the side in view, for a pick to read, and the renderer
  /// draws the blocks from here.
  default SceneComparison comparison() {
    return SceneComparison.NONE;
  }

  /// The boxes of a review's changed cells, drawn over the design. None by default.
  default List<TileMesh> planMeshes() {
    return List.of();
  }

  /// The boxes that mark the cells findings point at, drawn last. None by default.
  default List<TileMesh> findingMeshes() {
    return List.of();
  }

  /// Pins anchored to annotations, drawn after the other marks.
  default List<TileMesh> annotationMeshes() {
    return List.of();
  }

  /// Whether annotation pins ignore terrain depth.
  default boolean annotationsThroughTerrain() {
    return true;
  }

  /// Registers a listener for scene updates. It can run on the event thread or a background thread.
  void onChange(Runnable listener);

  /// Stops calling `listener`, the same instance given to [#onChange]. A call already under way on
  /// another thread may still finish, so a listener that must not run after its owner closes keeps
  /// its own guard. A source that keeps no listeners has none to remove.
  default void removeChangeListener(Runnable listener) {}
}
