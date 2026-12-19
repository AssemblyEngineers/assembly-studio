package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The skin of a tile: what a camera far away sees, at a few quads for each two by two blocks.
class SkinTest {
  @TempDir Path temp;

  private static final int BLOCK = 64;

  /// A quad standing on the plane x = `x`, facing sideways, one block wide and `height` blocks
  /// tall.
  private static TestTiles.Quad wall(int x, int y, int z, int height) {
    return new TestTiles.Quad(
        0,
        1,
        0,
        -1,
        new int[] {
          x,
          y,
          z,
          0,
          0,
          x,
          y + height * BLOCK,
          z,
          0,
          1024,
          x,
          y + height * BLOCK,
          z + BLOCK,
          1024,
          1024,
          x,
          y,
          z + BLOCK,
          1024,
          0
        });
  }

  private TileMesh build(boolean skin) {
    var quads =
        List.of(
            // The column at block 0,0: a surface at height 10, a floor under it at 5, and water
            // over it at 11.
            TestTiles.flat(0, 1, 0, -1, 0, 10 * BLOCK, 0, BLOCK),
            TestTiles.flat(0, 1, 0, -1, 0, 5 * BLOCK, 0, BLOCK),
            TestTiles.flat(0, 1, 0, -1, 0, 11 * BLOCK, 0, BLOCK).water(),
            // The column at block 1,0 shares its cell of two by two blocks with the first and is
            // lower, so it goes. The one at block 2,0 and a wall beside it are in the next cell.
            TestTiles.flat(0, 1, 0, -1, BLOCK, 12 * BLOCK, 0, BLOCK).water(),
            TestTiles.flat(0, 1, 0, -1, 2 * BLOCK, 3 * BLOCK, 0, BLOCK),
            wall(2 * BLOCK, 3 * BLOCK, 0, 7));
    var tile =
        TestTiles.read(temp, TestTiles.json(null, 1, 0, 0, List.of("minecraft:block/a"), quads));
    return MeshBuilder.build(
            "k",
            tile,
            AtlasBuilder.flat("none", 0x808080),
            skin ? MeshBuilder.Form.SKIN : MeshBuilder.Form.ALL)
        .mesh();
  }

  @Test
  void aSkinKeepsTheHighestFaceUpOfEachTwoByTwoCellAndTheHighestWaterOverIt() {
    var whole = build(false);
    var skin = build(true);

    assertEquals(6, whole.quadCount());
    // The first cell is in the tile's corner, so it also has a wall on each of the tile's two
    // edges, down to the floor under its surface.
    assertEquals(
        6,
        boxes(skin).size(),
        "the surface, the next cell's surface, the wall between them, two walls at the tile's"
            + " edges and the highest water");
    assertEquals(1, skin.translucentQuads());
    assertEquals(TilePlan.SKIN, skin.detail());
    assertEquals(1, whole.detail());
  }

  @Test
  void aSkinsQuadFillsItsCellAndItsBoundsHoldItsOwnQuadsOnly() {
    var skin = build(true);

    // The surfaces are at heights 10 and 3 and the highest water at 12.
    assertEquals(3, skin.bounds().minY());
    assertEquals(12, skin.bounds().maxY());
    // The first quad is the surface of block 0,0, stretched to the two blocks of its cell. Its
    // first vertex is at x 0 and its third at x 2 blocks.
    var vertices = skin.vertices().duplicate().order(ByteOrder.LITTLE_ENDIAN);
    assertEquals(0, vertices.getShort(0));
    assertEquals(2 * BLOCK, vertices.getShort(2 * TileMesh.VERTEX_BYTES));
    assertEquals(2 * BLOCK, vertices.getShort(2 * TileMesh.VERTEX_BYTES + 4));
  }

  /// One quad of a mesh, as the least and greatest of its corners on each axis, in units.
  private record Box(int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
    boolean wall() {
      return minY != maxY;
    }
  }

  /// The quads of a mesh but for the floor under it.
  private static List<Box> boxes(TileMesh mesh) {
    return boxes(mesh, false);
  }

  /// The quads of a mesh that are the floor under it, or those that are not.
  private static List<Box> boxes(TileMesh mesh, boolean floor) {
    var vertices = mesh.vertices().duplicate().order(ByteOrder.LITTLE_ENDIAN);
    var boxes = new ArrayList<Box>();
    for (int quad = 0; quad < mesh.quadCount(); quad++) {
      int flags = vertices.getShort(quad * 4 * TileMesh.VERTEX_BYTES + 10) & 0xffff;
      if (((flags & VertexLayout.FLAG_BACKSTOP) != 0) != floor) continue;
      int[] low = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE};
      int[] high = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
      for (int k = 0; k < 4; k++) {
        for (int axis = 0; axis < 3; axis++) {
          int value = vertices.getShort((quad * 4 + k) * TileMesh.VERTEX_BYTES + 2 * axis);
          low[axis] = Math.min(low[axis], value);
          high[axis] = Math.max(high[axis], value);
        }
      }
      boxes.add(new Box(low[0], high[0], low[1], high[1], low[2], high[2]));
    }
    return boxes;
  }

  private TileMesh skin(List<TestTiles.Quad> quads) {
    var tile =
        TestTiles.read(
            temp,
            TestTiles.json(
                null, 0, 0, 0, List.of("minecraft:block/a", "minecraft:block/b"), quads));
    return MeshBuilder.build("k", tile, AtlasBuilder.flat("none", 0x808080), MeshBuilder.Form.SKIN)
        .mesh();
  }

  /// A face up of `size` units on a side, at `y` units, whose corner is `inset` units inside the
  /// block at `x`, `z`.
  private static TestTiles.Quad top(int x, int z, int y, int inset, int size) {
    return TestTiles.flat(0, 1, 0, -1, x * BLOCK + inset, y, z * BLOCK + inset, size);
  }

  @Test
  void aSkinsTopIsTheSnowLyingOnABlockAndNeverTheTopOfATorchOrAPost() {
    // The engine's tile of detail 0 has every quad. A layer of snow is an eighth of a block high
    // and covers its block. A torch on the next block is higher and covers an eighth of it.
    int snow = 69 * BLOCK + 8;
    var skin =
        skin(
            List.of(
                top(10, 10, snow, 0, BLOCK),
                top(11, 10, 69 * BLOCK, 0, BLOCK),
                top(11, 10, 69 * BLOCK + 40, 28, 8)));

    var tops = boxes(skin).stream().filter(box -> !box.wall()).toList();
    assertEquals(1, tops.size());
    assertEquals(snow, tops.get(0).minY(), "the snow, which the cell is as high as");
    assertEquals(10 * BLOCK, tops.get(0).minX());
    assertEquals(12 * BLOCK, tops.get(0).maxX());
  }

  @Test
  void aWallClosesTheStepBetweenTwoTopsAndLooksLikeMostOfWhatStandsOnItsSide() {
    // Two cells side by side along x, at heights 10 and 3. The higher one has the sides of its
    // blocks where they face the lower one: the block at the surface, the trunk under it, which is
    // nearest the middle of the wall, and four blocks of leaves, which are the second texture and
    // most of the wall.
    var quads = new ArrayList<TestTiles.Quad>();
    quads.add(top(10, 10, 10 * BLOCK, 0, BLOCK));
    quads.add(top(12, 10, 3 * BLOCK, 0, BLOCK));
    quads.add(wall(12 * BLOCK, 9 * BLOCK, 10 * BLOCK, 1));
    quads.add(wall(12 * BLOCK, 6 * BLOCK, 10 * BLOCK, 1));
    for (int cell : new int[] {4, 5, 7, 8}) {
      var leaves = wall(12 * BLOCK, cell * BLOCK, 10 * BLOCK, 1);
      quads.add(new TestTiles.Quad(0, 1, 1, 0x123456, leaves.vertices()));
    }
    // A face under the lower top is no part of the wall, however much of it there is.
    quads.add(wall(12 * BLOCK, 0, 10 * BLOCK, 3));
    var skin = skin(quads);

    var walls = boxes(skin).stream().filter(Box::wall).toList();
    var between =
        walls.stream().filter(box -> box.minX() == 12 * BLOCK && box.maxX() == 12 * BLOCK).toList();
    assertEquals(1, between.size(), walls.toString());
    assertEquals(3 * BLOCK, between.get(0).minY(), "down to the lower top");
    assertEquals(10 * BLOCK, between.get(0).maxY(), "up to its own top");
    assertEquals(10 * BLOCK, between.get(0).minZ());
    assertEquals(12 * BLOCK, between.get(0).maxZ(), "as wide as the cell");
    // The wall is the color of the leaves, not of the strip at the surface or of the trunk: the
    // mean color of their texture, which is the gray these tiles are drawn with, in their tint.
    assertEquals(tinted(0x808080, 0x123456), color(skin, boxes(skin).indexOf(between.get(0))));
    assertEquals(0, skin.translucentQuads(), "a wall is opaque");
  }

  /// The color of a quad of a mesh, as RGB.
  private static int color(TileMesh mesh, int quad) {
    var vertices = mesh.vertices().duplicate().order(ByteOrder.LITTLE_ENDIAN);
    int at = quad * 4 * TileMesh.VERTEX_BYTES + 12;
    return (vertices.get(at) & 0xff) << 16
        | (vertices.get(at + 1) & 0xff) << 8
        | (vertices.get(at + 2) & 0xff);
  }

  private static int tinted(int color, int tint) {
    int rgb = 0;
    for (int shift = 16; shift >= 0; shift -= 8)
      rgb |= (((color >> shift) & 0xff) * ((tint >> shift) & 0xff) / 255) << shift;
    return rgb;
  }

  @Test
  void aTallWallIsDrawnInBandsOfWhatStandsOnItsSide() {
    // One block of ground 40 high at the edge of the terrain: twenty blocks of one rock under
    // twenty of another, as stone lies over deepslate, with a vein of ore one block high in the
    // upper and a cave three blocks high in the lower.
    var quads = new ArrayList<TestTiles.Quad>();
    quads.add(top(10, 10, 40 * BLOCK, 0, BLOCK));
    for (int cell = 0; cell < 40; cell++) {
      if (cell >= 10 && cell <= 12) continue;
      var face = wall(10 * BLOCK, cell * BLOCK, 10 * BLOCK, 1);
      int tint = cell == 30 ? 0xFF0000 : cell < 20 ? 0x404040 : 0xC0C0C0;
      quads.add(new TestTiles.Quad(0, 1, 0, tint, face.vertices()));
    }
    var skin = skin(quads);

    var walls = boxes(skin).stream().filter(Box::wall).toList();
    assertEquals(2, walls.size(), walls.toString());
    var lower = walls.get(0).minY() == 0 ? walls.get(0) : walls.get(1);
    var upper = walls.get(0).minY() == 0 ? walls.get(1) : walls.get(0);
    assertEquals(0, lower.minY());
    assertEquals(20 * BLOCK, lower.maxY(), "the cave is passed over");
    assertEquals(20 * BLOCK, upper.minY());
    assertEquals(40 * BLOCK, upper.maxY(), "the vein is part of the band it lies in");
    assertEquals(tinted(0x808080, 0x404040), color(skin, boxes(skin).indexOf(lower)));
    assertEquals(tinted(0x808080, 0xC0C0C0), color(skin, boxes(skin).indexOf(upper)));
  }

  @Test
  void twoTopsOfOneHeightHaveNoWallBetweenThem() {
    var skin = skin(List.of(top(10, 10, 5 * BLOCK, 0, BLOCK), top(12, 10, 5 * BLOCK, 0, BLOCK)));

    assertEquals(2, boxes(skin).size());
  }

  @Test
  void aWallGoesDownTheSideOfTheGroundWhereTheTileHoldsNothingBeside() {
    // One block of ground from height 0 to 4, with nothing round it: the edge of a snapshot. The
    // block's four sides are in the tile, one face a block.
    var quads = new ArrayList<TestTiles.Quad>();
    quads.add(top(10, 10, 4 * BLOCK, 0, BLOCK));
    quads.add(wall(10 * BLOCK, 0, 10 * BLOCK, 4));
    quads.add(wall(11 * BLOCK, 0, 10 * BLOCK, 4));
    var skin = skin(quads);

    // The top is stretched over its two by two blocks, and a wall stands at each end of them along
    // x, from the top to the foot of the ground. Without one a camera looking across the ground
    // saw through the edge of it.
    var walls = boxes(skin).stream().filter(Box::wall).toList();
    assertEquals(2, walls.size(), walls.toString());
    for (var wall : walls) {
      assertEquals(0, wall.minY());
      assertEquals(4 * BLOCK, wall.maxY());
      assertEquals(wall.minX(), wall.maxX());
    }
    assertEquals(
        Set.of(10 * BLOCK, 12 * BLOCK), walls.stream().map(Box::minX).collect(Collectors.toSet()));
  }

  @Test
  void aWallAtTheTilesEdgeReachesTheLowestGroundOfTheCellsBlocksAlongIt() {
    // The cell in the tile's corner: its block at the edge x = 0 is at height 6 and the one behind
    // it at 9, so the top is at 9 and is stretched to the edge. The next tile's top there is at
    // least 6, and nothing in this tile says it is higher.
    var skin = skin(List.of(top(0, 0, 6 * BLOCK, 0, BLOCK), top(1, 0, 9 * BLOCK, 0, BLOCK)));

    var west = boxes(skin).stream().filter(box -> box.wall() && box.maxX() == 0).toList();
    assertEquals(1, west.size());
    assertEquals(6 * BLOCK, west.get(0).minY());
    assertEquals(9 * BLOCK, west.get(0).maxY());
  }

  @Test
  void aWallAtTheTilesEdgeUnderATreeReachesTheGroundUnderItsLeaves() {
    // Leaves at height 9 hang over ground at height 3 in the blocks along the edge x = 0. The next
    // tile has no leaves, and its ground is at 3 too, so a wall that stopped under the leaves left
    // a gap six blocks high. The sides of the leaves are in the tile and the air under them has
    // none.
    var quads = new ArrayList<TestTiles.Quad>();
    for (int z = 0; z < 2; z++) {
      quads.add(top(0, z, 9 * BLOCK, 0, BLOCK));
      quads.add(top(0, z, 3 * BLOCK, 0, BLOCK));
      quads.add(wall(0, 8 * BLOCK, z * BLOCK, 1));
    }
    var skin = skin(quads);

    var west = boxes(skin).stream().filter(box -> box.wall() && box.maxX() == 0).toList();
    assertEquals(1, west.size());
    assertEquals(3 * BLOCK, west.get(0).minY());
    assertEquals(9 * BLOCK, west.get(0).maxY());
  }

  @Test
  void flatGroundAtTheTilesEdgeHasNoWall() {
    var quads = new ArrayList<TestTiles.Quad>();
    for (int z = 0; z < 2; z++)
      for (int x = 0; x < 2; x++) quads.add(top(x, z, 6 * BLOCK, 0, BLOCK));
    var skin = skin(quads);

    assertEquals(1, boxes(skin).size());
  }

  /// A column of the ground: a face up at `height` blocks in the block at `x`, `z`.
  private static TestTiles.Quad ground(int x, int height, int z) {
    return TestTiles.flat(0, 1, 0, -1, x * BLOCK, height * BLOCK, z * BLOCK, BLOCK);
  }

  private TileMesh shell(boolean on) {
    return shellOf(on ? MeshBuilder.Form.SHELL : MeshBuilder.Form.ALL);
  }

  private TileMesh shellOf(MeshBuilder.Form form) {
    var quads =
        List.of(
            ground(5, 100, 5),
            ground(6, 60, 5),
            ground(7, 100, 5),
            ground(8, 100, 5),
            // A floor 30 blocks under the ground of its column, which is a cave.
            ground(5, 70, 5),
            // A face 5 blocks under it, which is a tree's trunk or a ledge.
            ground(5, 95, 5),
            // The wall of a cliff, between the ground at 100 and the ground at 60.
            wall(6 * BLOCK, 60 * BLOCK, 5 * BLOCK, 40),
            // The wall of a cave, between two columns of ground at 100, at the height of 50.
            wall(8 * BLOCK, 50 * BLOCK, 5 * BLOCK, 1));
    var tile =
        TestTiles.read(temp, TestTiles.json(null, 1, 0, 0, List.of("minecraft:block/a"), quads));
    return MeshBuilder.build("k", tile, AtlasBuilder.flat("none", 0x808080), form).mesh();
  }

  @Test
  void aFullWorldTileKeepsTheInteriorsAShellDropsAndHasTheSameFloor() {
    var full = shellOf(MeshBuilder.Form.FULL);

    assertEquals(
        8 + 1, full.quadCount(), "every quad of the tile, and the floor the shell has as well");
    assertEquals(1, full.detail());
  }

  @Test
  void aShellLeavesOutWhatIsBuriedDeeperThanTheGroundAndKeepsTheRestAndEveryCliff() {
    assertEquals(8, shell(false).quadCount());

    var shell = shell(true);

    assertEquals(
        6 + 1, shell.quadCount(), "the cave floor and the cave wall are gone, and it has a floor");
    assertEquals(1, shell.detail());
  }

  /// The quads of a mesh that are the floor under it, as the columns they cover and their height.
  private static List<Box> floors(TileMesh mesh) {
    return boxes(mesh, true);
  }

  @Test
  void aShellAndASkinHaveADarkFloorUnderTheirGroundJustUnderTheLowestFace() {
    var floors = floors(shell(true));

    // The ground is the four columns from 5 to 8 at z 5, and the lowest face of the tile is the
    // wall of the cave, from 50 blocks up.
    assertEquals(1, floors.size(), floors.toString());
    var floor = floors.get(0);
    assertEquals(5 * BLOCK, floor.minX());
    assertEquals(9 * BLOCK, floor.maxX());
    assertEquals(5 * BLOCK, floor.minZ());
    assertEquals(6 * BLOCK, floor.maxZ());
    // A sixty-fourth of a block under that face, so the two are never in one plane.
    assertEquals(50 * BLOCK - 1, floor.minY());
    assertEquals(50 * BLOCK - 1, floor.maxY());
    // It is opaque. A skin has one too, and a whole tile with nothing left out has none.
    assertEquals(0, shell(true).translucentQuads());
    assertEquals(List.of(), floors(shell(false)));
    var under = floors(skin(List.of(top(10, 10, 10 * BLOCK, 0, BLOCK))));
    assertEquals(1, under.size());
    assertEquals(10 * BLOCK, under.get(0).minX());
    assertEquals(11 * BLOCK, under.get(0).maxX());
  }

  @Test
  void theFloorCoversTheColumnsThatHaveGroundAndNoOthers() {
    // Ground in the shape of an L: three columns along x at z 2, and two more under the first.
    var quads = new ArrayList<TestTiles.Quad>();
    for (int x = 2; x < 5; x++) quads.add(ground(x, 20, 2));
    quads.add(ground(2, 20, 3));
    quads.add(ground(2, 20, 4));
    var tile =
        TestTiles.read(temp, TestTiles.json(null, 0, 0, 0, List.of("minecraft:block/a"), quads));
    var floors =
        floors(
            MeshBuilder.build(
                    "k", tile, AtlasBuilder.flat("none", 0x808080), MeshBuilder.Form.SHELL)
                .mesh());

    var covered = new HashSet<String>();
    for (var floor : floors)
      for (int x = floor.minX() / BLOCK; x < floor.maxX() / BLOCK; x++)
        for (int z = floor.minZ() / BLOCK; z < floor.maxZ() / BLOCK; z++)
          assertTrue(covered.add(x + "," + z), "column " + x + "," + z + " has two floors");
    assertEquals(Set.of("2,2", "3,2", "4,2", "2,3", "2,4"), covered);
    assertEquals(2, floors.size(), "a rectangle for the row and one for the two columns under it");
  }

  /// A column of terrain at block 5, 5 with the side it shows toward lower x: its lowest cell at 0,
  /// its ground at 40, a cave from 10 to 14 and another from 30 to 32. With `beside`, the column
  /// beside it on that side has ground too, so the side is between two columns of terrain.
  private TileMesh cut(boolean beside) {
    var quads = new ArrayList<TestTiles.Quad>();
    quads.add(ground(5, 40, 5));
    // The face under the lowest cell, which the engine keeps at the bottom of the world.
    quads.add(ground(5, 0, 5));
    for (int cell = 0; cell < 40; cell++)
      if (!(cell >= 10 && cell <= 14) && !(cell >= 30 && cell <= 32))
        quads.add(wall(5 * BLOCK, cell * BLOCK, 5 * BLOCK, 1));
    if (beside) quads.add(ground(4, 40, 5));
    var tile =
        TestTiles.read(temp, TestTiles.json(null, 0, 0, 0, List.of("minecraft:block/a"), quads));
    return MeshBuilder.build("k", tile, AtlasBuilder.flat("none", 0x808080), MeshBuilder.Form.SHELL)
        .mesh();
  }

  /// The cells of the plane x = 5 blocks, at z = 5 blocks, that a quad of the mesh covers.
  private static BitSet covered(TileMesh mesh) {
    return covered(mesh, 5);
  }

  /// The cells of the plane x = 5 blocks, at z = `block` blocks, that a quad of the mesh covers.
  private static BitSet covered(TileMesh mesh, int block) {
    var cells = new BitSet();
    var vertices = mesh.vertices().duplicate().order(ByteOrder.LITTLE_ENDIAN);
    for (int quad = 0; quad < mesh.quadCount(); quad++) {
      int low = Integer.MAX_VALUE;
      int high = Integer.MIN_VALUE;
      boolean onPlane = true;
      for (int k = 0; k < 4; k++) {
        int at = (quad * 4 + k) * TileMesh.VERTEX_BYTES;
        onPlane &= vertices.getShort(at) == 5 * BLOCK;
        int z = vertices.getShort(at + 4);
        onPlane &= z == block * BLOCK || z == (block + 1) * BLOCK;
        low = Math.min(low, vertices.getShort(at + 2));
        high = Math.max(high, vertices.getShort(at + 2));
      }
      if (onPlane) cells.set(low / BLOCK, high / BLOCK);
    }
    return cells;
  }

  @Test
  void aCaveCutByTheEdgeOfTheTerrainIsClosedHoweverDeepItIs() {
    var mesh = cut(false);

    // Every cell of the side has a face, up to the ground: the five of the deep cave, whose
    // inside a shell leaves out, and the three of the one near the ground, which runs on under
    // other columns where its inside is left out too.
    assertEquals(40, covered(mesh).nextClearBit(0), "the first cell with no face");
    // The ground, the 32 faces of the side, the eight caps and the floor. The face under the column
    // is buried.
    assertEquals(1 + 32 + 8 + 1, mesh.quadCount());
    assertEquals(0, mesh.translucentQuads());
  }

  @Test
  void theAirUnderTheLeavesOfATreeAtTheEdgeOfTheTerrainIsLeftOpen() throws Exception {
    // Stone, and leaves with a see-through pixel, as the game's are.
    var zip = temp.resolve("assets.zip");
    TestTiles.archive(
        zip,
        Map.of(
            "assets/minecraft/textures/block/a.png",
            TestTiles.image(1, 1, 0xFF808080),
            "assets/minecraft/textures/block/leaves.png",
            TestTiles.image(2, 2, 0xFF208020, 0x00000000, 0xFF208020, 0xFF208020)));
    var quads = new ArrayList<TestTiles.Quad>();
    quads.add(ground(5, 10, 5));
    quads.add(ground(5, 0, 5));
    for (int cell = 0; cell < 10; cell++)
      if (cell != 4) quads.add(wall(5 * BLOCK, cell * BLOCK, 5 * BLOCK, 1));
    // The leaves of a tree that stands in the next column: four blocks of air under them.
    quads.add(leaves(ground(5, 16, 5)));
    for (int cell = 14; cell < 16; cell++)
      quads.add(leaves(wall(5 * BLOCK, cell * BLOCK, 5 * BLOCK, 1)));
    var tile =
        TestTiles.read(
            temp,
            TestTiles.json(
                null, 0, 0, 0, List.of("minecraft:block/a", "minecraft:block/leaves"), quads));
    var atlas = new AtlasBuilder("test", Optional.of(zip));

    var cells = covered(MeshBuilder.build("k", tile, atlas, MeshBuilder.Form.SHELL).mesh());

    assertEquals(true, cells.get(4), "the cave in the ground is closed");
    for (int cell = 10; cell < 14; cell++)
      assertEquals(false, cells.get(cell), "the air at " + cell + " is closed");
    assertEquals(true, cells.get(14));
  }

  /// Three columns in a row along the cut side of the terrain, at x 5 and z 4, 5 and 6, each with
  /// its ground at 10 and its side toward lower x. The middle one has a bridge over it, solid at 14
  /// and 15, with four blocks of air under it. With `across`, the bridge goes over all three.
  private TileMesh bridge(boolean across) {
    var quads = new ArrayList<TestTiles.Quad>();
    for (int z = 4; z <= 6; z++) {
      quads.add(ground(5, 10, z));
      quads.add(ground(5, 0, z));
      for (int cell = 0; cell < 10; cell++) quads.add(wall(5 * BLOCK, cell * BLOCK, z * BLOCK, 1));
      if (z != 5 && !across) continue;
      quads.add(ground(5, 16, z));
      for (int cell = 14; cell < 16; cell++) quads.add(wall(5 * BLOCK, cell * BLOCK, z * BLOCK, 1));
    }
    var tile =
        TestTiles.read(temp, TestTiles.json(null, 0, 0, 0, List.of("minecraft:block/a"), quads));
    return MeshBuilder.build("k", tile, AtlasBuilder.flat("none", 0x808080), MeshBuilder.Form.SHELL)
        .mesh();
  }

  @Test
  void theAirUnderABridgeAtTheEdgeOfTheTerrainIsLeftOpenWhereItReachesTheSkySideways() {
    var mesh = bridge(false);

    // The air under the bridge is joined to the air over the columns on either side of it, along
    // the cut, so it is no cave, and the bridge has no wall under it.
    var cells = covered(mesh, 5);
    for (int cell = 10; cell < 14; cell++)
      assertEquals(false, cells.get(cell), "the air at " + cell + " is closed");
    assertEquals(true, cells.get(9));
    assertEquals(true, cells.get(14));
  }

  @Test
  void theAirUnderABridgeThatReachesTheSkyNowhereInTheTileIsClosedAsACaveIs() {
    var mesh = bridge(true);

    // The limit of reading the cut inside one tile: this bridge goes on to columns the tile does
    // not know as part of the cut, so its air is shut in as far as the tile can tell.
    for (int z = 4; z <= 6; z++)
      for (int cell = 10; cell < 14; cell++)
        assertTrue(covered(mesh, z).get(cell), "the air at " + cell + " of the column at z " + z);
  }

  @Test
  void aCaveUnderABlockWithASecondSeeThroughFaceOnItsSideIsClosed() throws Exception {
    var zip = temp.resolve("assets.zip");
    TestTiles.archive(
        zip,
        Map.of(
            "assets/minecraft/textures/block/a.png",
            TestTiles.image(1, 1, 0xFF808080),
            "assets/minecraft/textures/block/leaves.png",
            TestTiles.image(2, 2, 0xFF208020, 0x00000000, 0xFF208020, 0xFF208020)));
    var quads = new ArrayList<TestTiles.Quad>();
    quads.add(ground(5, 10, 5));
    quads.add(ground(5, 0, 5));
    for (int cell = 0; cell < 10; cell++)
      if (cell < 6 || cell > 8) quads.add(wall(5 * BLOCK, cell * BLOCK, 5 * BLOCK, 1));
    // The block of grass at the top, right over the cave: the grass that hangs over its side is
    // drawn after its earth,
    // and it has pixels that are see-through.
    quads.add(leaves(wall(5 * BLOCK, 9 * BLOCK, 5 * BLOCK, 1)));
    var tile =
        TestTiles.read(
            temp,
            TestTiles.json(
                null, 0, 0, 0, List.of("minecraft:block/a", "minecraft:block/leaves"), quads));
    var atlas = new AtlasBuilder("test", Optional.of(zip));

    var cells = covered(MeshBuilder.build("k", tile, atlas, MeshBuilder.Form.SHELL).mesh());

    assertEquals(10, cells.nextClearBit(0), "the first cell with no face");
  }

  /// The quad with the second texture of its tile, which the test makes leaves.
  private static TestTiles.Quad leaves(TestTiles.Quad quad) {
    return new TestTiles.Quad(quad.mark(), quad.shade(), 1, quad.tint(), quad.vertices());
  }

  @Test
  void aCaveBetweenTwoColumnsOfTerrainIsNotClosed() {
    var mesh = cut(true);

    // The lowest cell shows its side here because the test says so, but a column with ground
    // stands beside it, so this is not where the terrain ends.
    assertEquals(false, covered(mesh).get(12));
  }
}
