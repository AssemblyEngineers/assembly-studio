package org.assemblyengine.studio.view3d;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;

/// World tiles for tests, with the faces the engine draws of solid cells.
final class WorldTile {
  private WorldTile() {}

  static TileMesh empty(int x, int z) {
    var none = ByteBuffer.allocateDirect(0).order(ByteOrder.LITTLE_ENDIAN);
    return new TileMesh("world:" + x + ":" + z, 0, none, 0, new Bounds(x, z, 0, 16));
  }

  /// The tiles of stone cells given as runs, with no face between two of them.
  static List<TileMesh> stone(int... xyzLength) {
    var runs = new java.util.ArrayList<Run>();
    for (int i = 0; i < xyzLength.length; i += 4)
      runs.add(run(xyzLength[i], xyzLength[i + 1], xyzLength[i + 2], xyzLength[i + 3], "stone"));
    return AtlasBuilder.flat("world", 0x808080).blocks().build("world", runs).meshes();
  }

  static Run run(int x, int y, int z, int length, String block) {
    return new Run(
        x, y, z, length, Role.WRITE, List.of(), "minecraft:" + block, false, false, Map.of());
  }
}
