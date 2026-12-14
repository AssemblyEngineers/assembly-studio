package org.assemblyengine.studio.contracts;

import java.util.ArrayList;
import java.util.List;

/// The rules a region of a tiled fetch must meet, and the tiles it cuts into.
///
/// A region is four whole numbers `cx,cz,count-x, count-z` whose chunks all lie within 1,875,000 of
/// the origin, the grid is cells of 32 by 32 chunks cut at multiples of 32, and one fetch cuts into
/// at most 4,096 tiles. Checking here, before `ae fetch` runs, only saves a person a refused
/// command line: the Engine checks the same rules and is the one that decides.
public final class TileGrid {
  /// The chunks along one side of a grid cell.
  public static final int CELL_CHUNKS = 32;

  /// The most tiles one fetch may cut into.
  public static final int MAX_TILES = 4096;

  /// The farthest a chunk's coordinate may be from zero.
  public static final long MAX_COORDINATE = 1_875_000;

  private TileGrid() {}

  /// How many tiles the region cuts into: the product of the grid cells its two sides cross.
  public static long tiles(long cx, long cz, long countX, long countZ) {
    return cells(cx, countX) * cells(cz, countZ);
  }

  private static long cells(long first, long count) {
    return Math.floorDiv(first + count - 1, CELL_CHUNKS) - Math.floorDiv(first, CELL_CHUNKS) + 1;
  }

  /// What is wrong with a region, one sentence each, or nothing when the Engine would take it.
  public static List<String> problems(long cx, long cz, long countX, long countZ) {
    var found = new ArrayList<String>();
    if (countX < 1 || countZ < 1) {
      found.add("Enter a width and depth of at least one chunk.");
      return found;
    }
    if (Math.abs(cx) > MAX_COORDINATE
        || Math.abs(cz) > MAX_COORDINATE
        || Math.abs(cx + countX - 1) > MAX_COORDINATE
        || Math.abs(cz + countZ - 1) > MAX_COORDINATE) {
      found.add("Keep the entire region between -1,875,000 and 1,875,000 on both chunk axes.");
      return found;
    }
    if (tiles(cx, cz, countX, countZ) > MAX_TILES) {
      found.add(
          "This region covers "
              + String.format(java.util.Locale.ROOT, "%,d", tiles(cx, cz, countX, countZ))
              + " tiles. One fetch can cover at most 4,096. Choose a smaller region.");
    }
    return found;
  }

  /// The region as `ae fetch snapshot --region` takes it.
  public static String argument(long cx, long cz, long countX, long countZ) {
    return cx + "," + cz + "," + countX + "," + countZ;
  }
}
