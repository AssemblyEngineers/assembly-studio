package org.assemblyengine.studio.view3d;

/// Where a tile sits and how tall it is, all in blocks.
///
/// @param ox the tile origin's x, which its vertex positions are relative to
/// @param oz the tile origin's z, which its vertex positions are relative to
/// @param minY the lowest block of the tile's geometry
/// @param maxY the top of the tile's geometry, as a height: a tile whose highest cell is at level
///   70 has `maxY` 71, which is what the mesher and highlight meshes write and what [Frustum] reads
/// @param minX the lowest X reached by the tile or its geometry
/// @param maxX the highest X reached by the tile or its geometry
/// @param minZ the lowest Z reached by the tile or its geometry
/// @param maxZ the highest Z reached by the tile or its geometry
public record Bounds(
    int ox, int oz, int minY, int maxY, long minX, long maxX, long minZ, long maxZ) {
  public Bounds(int ox, int oz, int minY, int maxY) {
    this(
        ox,
        oz,
        minY,
        maxY,
        ox,
        (long) ox + TilePlan.TILE_BLOCKS,
        oz,
        (long) oz + TilePlan.TILE_BLOCKS);
  }
}
