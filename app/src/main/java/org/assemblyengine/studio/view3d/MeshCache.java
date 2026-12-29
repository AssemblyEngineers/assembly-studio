package org.assemblyengine.studio.view3d;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/// The meshes of tiles, by the engine's key for the tile, held within a budget of bytes.
///
/// When a mesh does not fit, the tile farthest from the camera goes first, the one just added
/// included, of the tiles the owner lets go: a camera that sees more than the budget holds keeps
/// what is near it. The budget is the vertex bytes, which are direct memory and the largest part of
/// a tile.
///
/// Not thread-safe; the owner holds a lock.
final class MeshCache {
  /// A mesh and the tile it is of.
  record Entry(TilePlan.Id id, TileMesh mesh) {
    long bytes() {
      return mesh.vertices().capacity();
    }
  }

  private final long budget;
  private final Map<String, Entry> entries = new HashMap<>();
  private long bytes;

  MeshCache(long budget) {
    this.budget = budget;
  }

  @Nullable Entry get(String key) {
    return entries.get(key);
  }

  long bytes() {
    return bytes;
  }

  int size() {
    return entries.size();
  }

  Collection<Entry> entries() {
    return entries.values();
  }

  /// Adds a mesh, then removes the farthest tiles from the camera until the cache is within its
  /// budget. Returns what it removed, farthest first.
  List<Entry> put(Entry entry, double x, double z) {
    return put(entry, x, z, e -> false);
  }

  /// As [#put(Entry, double, double)], but only the tiles `kept` does not name are removed, the
  /// farthest first, so the cache may be left over its budget. Tiles the camera left behind and the
  /// other detail of a tile that has its own must not push out a tile in view, and what to give up
  /// of a view that does not fit is for the owner to say: a whole tile's detail before any ground.
  List<Entry> put(Entry entry, double x, double z, Predicate<Entry> kept) {
    Entry old = entries.put(entry.mesh().key(), entry);
    if (old != null) bytes -= old.bytes();
    bytes += entry.bytes();
    var removed = new ArrayList<Entry>();
    while (bytes > budget) {
      var farthest =
          entries.values().stream()
              .filter(kept.negate())
              .max(
                  Comparator.comparingDouble((Entry e) -> distance(e, x, z))
                      .thenComparing(e -> e.mesh().key()));
      if (farthest.isEmpty()) break;
      remove(farthest.get().mesh().key());
      removed.add(farthest.get());
    }
    return removed;
  }

  void remove(String key) {
    Entry gone = entries.remove(key);
    if (gone != null) bytes -= gone.bytes();
  }

  void clear() {
    entries.clear();
    bytes = 0;
  }

  private static double distance(Entry e, double x, double z) {
    return TilePlan.centerDistance(x, z, e.id().tx(), e.id().tz());
  }
}
