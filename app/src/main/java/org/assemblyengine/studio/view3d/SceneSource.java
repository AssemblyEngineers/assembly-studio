package org.assemblyengine.studio.view3d;

import java.util.List;

/// What the 3D view draws: an atlas and the meshes of the tiles in view.
///
/// The view reads the source on its render thread, never on the event thread, and a source may
/// change from any thread.
public interface SceneSource {
  /// The texture atlas, or null while there is none.
  TextureAtlas atlas();

  /// The tiles to draw. The renderer compares them with the ones it has by key, uploads new or
  /// replaced ones and frees the ones that are gone.
  List<TileMesh> meshes();

  /// The tiles of the design layer, drawn over the world with their marks. None by default.
  default List<TileMesh> designMeshes() {
    return List.of();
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

  /// The boxes of the cells the selected plan changes, drawn over the design. None by default.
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

  /// Calls the listener, off the event thread, whenever the meshes or the atlas change.
  void onChange(Runnable listener);
}
