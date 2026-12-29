package org.assemblyengine.studio.view3d;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.ToIntFunction;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.assemblyengine.studio.serve.SceneTile;
import org.jspecify.annotations.Nullable;

/// Builds design cells as the blocks they set, for a design the engine draws no tiles of, such as a
/// checkpoint's.
///
/// The meshes sample the atlas this was made with, so they belong with that atlas alone. A scene
/// that changes its atlas gives another instance, which tells a caller to build its cells again.
///
/// A face its `cullface` side's neighbor covers is left out, as the engine leaves it out, looking
/// only at the cells given. Building reads the archive, so call it off the event thread. Safe from
/// any thread.
public final class BlockMeshes {
  /// The most quads one build makes. The cells past it keep their boxes, so a design that fills a
  /// site stays a mesh of bounded size.
  private static final int MAX_QUADS = 1 << 19;

  /// What a build made.
  ///
  /// @param left the runs that were not built: cells that set no block, cells held out of the plan
  ///   or in conflict, and liquids
  record Built(List<TileMesh> meshes, List<Run> left) {}

  /// What [#paint] made.
  ///
  /// @param plain the blocks drawn as cubes of their paint color, for want of a model of their own,
  ///   in the order the runs name them
  record Painted(List<TileMesh> meshes, List<String> plain) {}

  private final AtlasBuilder atlas;
  private final BlockModels models;
  private final boolean textured;

  BlockMeshes(AtlasBuilder atlas, Optional<Path> archive) {
    this.atlas = atlas;
    this.models = new BlockModels(archive);
    this.textured = archive.isPresent();
  }

  /// The atlas the meshes sample, as it is now.
  TextureAtlas atlas() {
    return atlas.atlas();
  }

  /// Whether there is an asset archive to read models from. With none, every block is a plain cube.
  boolean textured() {
    return textured;
  }

  /// Builds the cells the runs set, one mesh for each tile they lie in. `key` starts every mesh's
  /// key.
  Built build(String key, List<Run> runs) {
    return build(key, runs, drawings(runs), null);
  }

  /// Builds the cells as [#build] does, except that a block the archive has no model for, or none
  /// that can be drawn, is a cube in the color `paint` gives its run, rather than the engine's gray
  /// cube or nothing at all.
  Painted paint(String key, List<Run> runs, ToIntFunction<Run> paint) {
    var drawings = new HashMap<>(drawings(runs));
    var plain = new LinkedHashSet<String>();
    for (var run : runs) {
      if (!setsBlock(run)) continue;
      // A liquid has no drawing at all.
      var drawing =
          drawings.computeIfAbsent(state(run), state -> BlockModels.cube(BlockModels.NO_MODEL));
      if (BlockModels.isCube(drawing)) plain.add(run.block());
    }
    return new Painted(build(key, runs, drawings, paint).meshes(), List.copyOf(plain));
  }

  /// @param paint the color of a run drawn as a plain cube, or null to leave such cubes gray
  private Built build(
      String key,
      List<Run> runs,
      Map<BlockModels.State, BlockModels.Drawing> drawings,
      @Nullable ToIntFunction<Run> paint) {
    var left = new ArrayList<Run>();
    var drawn = new ArrayList<Run>();
    for (var run : runs)
      (setsBlock(run) && drawings.containsKey(state(run)) ? drawn : left).add(run);

    var beside = new RunIndex(drawn);
    var tiles = new LinkedHashMap<Tile, Quads>();
    int quads = 0;
    for (var run : drawn) {
      if (quads >= MAX_QUADS) {
        left.add(run);
        continue;
      }
      // Only runs whose state is a key are in this list.
      var drawing = Objects.requireNonNull(drawings.get(state(run)));
      if (paint != null && BlockModels.isCube(drawing))
        drawing = BlockModels.cube(paint.applyAsInt(run));
      var shown = drawing;
      for (int x = run.x(); x <= run.lastX(); x++) {
        var tile = Tile.of(x, run.z());
        quads +=
            tiles
                .computeIfAbsent(tile, t -> new Quads())
                .add(shown, x, run, side -> hidden(side, beside, drawings));
      }
    }
    var meshes = new ArrayList<TileMesh>();
    for (var entry : tiles.entrySet())
      meshes.add(entry.getValue().mesh(key, entry.getKey(), atlas));
    return new Built(List.copyOf(meshes), List.copyOf(left));
  }

  /// How the blocks the runs set are drawn, by state. A liquid has no drawing.
  Map<BlockModels.State, BlockModels.Drawing> drawings(List<Run> runs) {
    var states = new HashSet<BlockModels.State>();
    for (var run : runs) if (setsBlock(run)) states.add(state(run));
    return models.drawings(states, atlas);
  }

  /// Builds plain faces, each turned the way `side` says at the edge of its cell, for faces whose
  /// block is not known.
  List<TileMesh> plainFaces(String key, List<Face> faces) {
    var tiles = new LinkedHashMap<Tile, Quads>();
    for (var face : faces)
      tiles.computeIfAbsent(Tile.of(face.x(), face.z()), t -> new Quads()).add(face);
    return tiles.entrySet().stream()
        .map(entry -> entry.getValue().mesh(key, entry.getKey(), atlas))
        .toList();
  }

  /// The face of a cell on one side.
  record Face(int x, int y, int z, BlockSide side) {}

  private static boolean setsBlock(Run run) {
    return run.role() == Role.WRITE && !run.held();
  }

  static BlockModels.State state(Run run) {
    return new BlockModels.State(run.block(), run.properties());
  }

  private record Neighbor(BlockSide side, int x, int y, int z) {}

  private static boolean hidden(
      Neighbor of, RunIndex cells, Map<BlockModels.State, BlockModels.Drawing> drawings) {
    var side = of.side();
    var run = cells.at(of.x() + side.dx, of.y() + side.dy, of.z() + side.dz);
    if (run == null) return false;
    // The index holds drawn runs only, each with a drawing. This runs for every face, so no check.
    @SuppressWarnings("NullAway")
    boolean hides = drawings.get(state(run)).hides(side.opposite());
    return hides;
  }

  private record Tile(int x, int z) {
    static Tile of(int x, int z) {
      return new Tile(
          Math.floorDiv(x, TilePlan.TILE_BLOCKS), Math.floorDiv(z, TilePlan.TILE_BLOCKS));
    }
  }

  private interface Hiding {
    boolean hides(Neighbor neighbor);
  }

  /// The quads of one tile, with the textures they index in the order they were first named.
  private static final class Quads {
    private final SceneTile.QuadsBuilder quads = new SceneTile.QuadsBuilder();
    private final Map<String, Integer> textures = new HashMap<>();
    private final List<String> names = new ArrayList<>();

    int add(BlockModels.Drawing drawing, int x, Run run, Hiding hiding) {
      int added = 0;
      for (var face : drawing.faces()) {
        if (face.cull() != null && hiding.hides(new Neighbor(face.cull(), x, run.y(), run.z())))
          continue;
        int texture = face.texture() == null ? -1 : index(face.texture());
        int color = face.tintIndex() < 0 ? -1 : drawing.color();
        quads.add(x, run.y(), run.z(), face.shade(), texture, color, face.numbers());
        added++;
      }
      return added;
    }

    void add(Face face) {
      var plain = BlockFace.plain(face.side());
      quads.add(face.x(), face.y(), face.z(), true, -1, BlockModels.NO_MODEL, plain.numbers());
    }

    private int index(String texture) {
      return textures.computeIfAbsent(
          texture,
          name -> {
            names.add(name);
            return names.size() - 1;
          });
    }

    TileMesh mesh(String key, Tile at, AtlasBuilder atlas) {
      var tile =
          new SceneTile(
              Optional.empty(),
              TilePlan.ENGINE_DETAIL,
              SceneTile.Layer.DESIGN,
              at.x(),
              at.z(),
              0,
              names,
              quads.build());
      return MeshBuilder.build(key + ":" + at.x() + ":" + at.z(), tile, atlas).mesh();
    }
  }
}
