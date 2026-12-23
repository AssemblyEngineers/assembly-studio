package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.view3d.PickMeshes.Box;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The cell under a ray, from faces as the engine sends them.
class WorldCellPickTest {
  private static final int GRAY = 0x808080;

  // A block at (5, 3, 7) of a tile at the origin, and one at (-70, 10, -3) of the tile west and
  // north of it, whose cell 58, 61 it is.
  private static final List<TileMesh> MESHES =
      List.of(
          PickMeshes.tile("a", 0, 0, List.of(Box.block(5, 3, 7, GRAY))),
          PickMeshes.tile("b", -128, -64, List.of(Box.block(58, 10, 61, GRAY))));

  private static Point pick(double[] from, double[] toward, Integer cut, List<TileMesh> meshes) {
    var region = cut == null ? null : CutRegion.above(cut);
    var hit =
        WorldCellPick.pick(
            new Ray(
                from, new double[] {toward[0] - from[0], toward[1] - from[1], toward[2] - from[2]}),
            region,
            meshes);
    return hit == null ? null : hit.cell();
  }

  private static Point pick(double[] from, double[] toward) {
    return pick(from, toward, null, MESHES);
  }

  @Test
  void aFaceBelongsToItsBlockFromEverySide() {
    var cell = new Point(5, 3, 7);
    double[] middle = {5.5, 3.5, 7.5};
    // A face lies on the boundary of two cells, and each of the six is the block's, not the air's
    // beside it.
    assertEquals(cell, pick(new double[] {5.5, 20, 7.5}, middle), "from above");
    assertEquals(cell, pick(new double[] {5.5, -20, 7.5}, middle), "from below");
    assertEquals(cell, pick(new double[] {30, 3.5, 7.5}, middle), "from the east");
    assertEquals(cell, pick(new double[] {-30, 3.5, 7.5}, middle), "from the west");
    assertEquals(cell, pick(new double[] {5.5, 3.5, 30}, middle), "from the south");
    assertEquals(cell, pick(new double[] {5.5, 3.5, -30}, middle), "from the north");
    assertEquals(cell, pick(new double[] {12.3, 15.1, 19.7}, new double[] {5.9, 3.9, 7.9}));
    // Just inside a corner and just past it.
    assertEquals(cell, pick(new double[] {5.01, 20, 7.01}, new double[] {5.01, 0, 7.01}));
    assertNull(pick(new double[] {4.99, 20, 7.5}, new double[] {4.99, 0, 7.5}));
    assertNull(pick(new double[] {5.5, 20, 8.01}, new double[] {5.5, 0, 8.01}));
    // Behind the ray is not under the pointer.
    assertNull(pick(new double[] {5.5, 20, 7.5}, new double[] {5.5, 40, 7.5}));
  }

  @Test
  void cellsWestAndNorthOfTheOriginKeepTheirNegativeCoordinates() {
    var cell = new Point(-70, 10, -3);
    assertEquals(cell, pick(new double[] {-69.5, 40, -2.5}, new double[] {-69.5, 0, -2.5}));
    assertEquals(cell, pick(new double[] {-40, 10.5, -2.5}, new double[] {-69.5, 10.5, -2.5}));
    assertEquals(cell, pick(new double[] {-69.5, 10.5, -40}, new double[] {-69.5, 10.5, -2.5}));
  }

  @Test
  void theNearestBlockWinsWhateverTheOrderOfTheTiles() {
    var near = PickMeshes.tile("near", 0, 0, List.of(Box.block(5, 9, 7, GRAY)));
    var far = MESHES.get(0);
    double[] from = {5.5, 20, 7.5};
    double[] toward = {5.5, 0, 7.5};
    assertEquals(new Point(5, 9, 7), pick(from, toward, null, List.of(near, far)));
    assertEquals(new Point(5, 9, 7), pick(from, toward, null, List.of(far, near)));
    assertEquals(
        new Point(5, 3, 7), pick(new double[] {5.5, -20, 7.5}, from, null, List.of(far, near)));
  }

  @Test
  void aCutawayHidesWhatIsAboveItFromThePointerAsItDoesFromTheEye() {
    var tower =
        List.of(
            PickMeshes.tile(
                "tower", 0, 0, List.of(Box.block(5, 3, 7, GRAY), Box.block(5, 9, 7, GRAY))));
    double[] from = {5.5, 20, 7.5};
    double[] toward = {5.5, 0, 7.5};
    assertEquals(new Point(5, 9, 7), pick(from, toward, null, tower));
    // Within one tile too the nearer block wins, whichever the tile lists first.
    assertEquals(new Point(5, 3, 7), pick(new double[] {5.5, -20, 7.5}, from, null, tower));
    assertEquals(new Point(5, 9, 7), pick(from, toward, 9, tower), "the cut level is drawn");
    // The view still draws the underside of the block above the cut, where nothing is under it,
    // and the pointer names what the eye sees.
    assertEquals(new Point(5, 9, 7), pick(from, toward, 8, tower));
    assertEquals(new Point(5, 3, 7), pick(from, toward, 7, tower));
    assertEquals(new Point(5, 3, 7), pick(from, toward, 3, tower));
    assertNull(pick(from, toward, 1, tower));
  }

  /// The pick stops where the picture does: it passes through what the cut took away, and a face
  /// the view still draws is the cell named, never one hidden behind it.
  @Test
  void aFaceTheCutawayRemovedDoesNotHideWhatShowsThroughDimmedGround() {
    var column =
        List.of(
            PickMeshes.tile(
                "column", 0, 0, List.of(Box.block(5, 40, 7, GRAY), Box.block(5, 60, 7, GRAY))));
    var ray = new Ray(new double[] {5.5, 100, 7.5}, new double[] {0, -1, 0});
    var cut = CutRegion.above(50);
    var ground = WorldCellPick.pick(ray, cut, column);
    assertEquals(new Point(5, 40, 7), ground.cell(), "the block above the cut is not there");
    // Only the ground is dimmed, so the removed block would hide the cell if it were read.
    assertTrue(
        WorldCellPick.showsThrough(
            ray, cut, column, ground, 90, distance -> distance > 50, () -> false));
  }

  @Test
  void aCutawayPickStopsAtTheFirstThingTheViewStillDraws() {
    var tower =
        List.of(
            PickMeshes.tile(
                "tower",
                0,
                0,
                List.of(
                    Box.block(5, 8, 7, GRAY), Box.block(5, 9, 7, GRAY), Box.block(9, 2, 7, GRAY))));
    // A slanting ray that enters where the block above the cut was and comes down on the block
    // at the cut: its top is the first thing drawn, though three hidden faces come before it.
    assertEquals(
        new Point(5, 8, 7),
        pick(new double[] {6.4, 10.4, 7.5}, new double[] {5.4, 8.9, 7.5}, 8, tower));
    assertEquals(
        new Point(5, 9, 7),
        pick(new double[] {6.4, 10.4, 7.5}, new double[] {5.4, 8.9, 7.5}, null, tower),
        "with no cut the block above is in the way");
    // The side of a block at the cut is drawn up to the cut, and is that block's.
    assertEquals(
        new Point(5, 8, 7),
        pick(new double[] {20, 8.5, 7.5}, new double[] {0, 8.5, 7.5}, 8, tower));
    // A level ray above the cut meets nothing that is drawn.
    assertNull(pick(new double[] {20, 9.5, 7.5}, new double[] {0, 9.5, 7.5}, 8, tower));
    // Far below the cut, through all the space it emptied, the ground is still found.
    assertEquals(
        new Point(9, 2, 7),
        pick(new double[] {9.5, 300, 7.5}, new double[] {9.5, 0, 7.5}, 8, tower));
  }

  /// The contract lets a model whose `from` is past its `to` list a face's corners the other way
  /// round. Such a face on the edge of its cell names the cell beside it. This pins the limit: a
  /// face inside its cell is unaffected, and so is every face listed as the contract's table has
  /// it.
  @Test
  void aFaceWithItsCornersReversedOnACellsEdgeNamesTheCellBesideIt() {
    var block = PickMeshes.reversed(MESHES.get(0));
    assertEquals(
        new Point(5, 4, 7),
        pick(new double[] {5.5, 20, 7.5}, new double[] {5.5, 0, 7.5}, null, List.of(block)),
        "the limit: one above the block at 5, 3, 7");
    var slab =
        PickMeshes.reversed(
            PickMeshes.tile("slab", 0, 0, List.of(new Box(64, 136, 64, 128, 160, 128, GRAY))));
    assertEquals(
        new Point(1, 2, 1),
        pick(new double[] {1.5, 20, 1.5}, new double[] {1.5, 0, 1.5}, null, List.of(slab)),
        "inside its cell the order of the corners does not matter");
  }

  @Test
  void aBlockThinnerThanItsCellIsStillThatCell() {
    // A slab's top is half way up its cell and a plant's faces cross the middle of theirs.
    var slab = PickMeshes.tile("slab", 0, 0, List.of(new Box(64, 128, 64, 128, 160, 128, GRAY)));
    assertEquals(
        new Point(1, 2, 1),
        pick(new double[] {1.5, 20, 1.5}, new double[] {1.5, 0, 1.5}, null, List.of(slab)));
    assertEquals(
        new Point(1, 2, 1),
        pick(new double[] {1.5, -20, 1.5}, new double[] {1.5, 9, 1.5}, null, List.of(slab)));
    var post = PickMeshes.tile("post", 0, 0, List.of(new Box(88, 0, 88, 104, 64, 104, GRAY)));
    assertEquals(
        new Point(1, 0, 1),
        pick(new double[] {20, 0.5, 1.5}, new double[] {0, 0.5, 1.5}, null, List.of(post)));
    assertEquals(
        new Point(1, 0, 1),
        pick(new double[] {-20, 0.5, 1.5}, new double[] {9, 0.5, 1.5}, null, List.of(post)));
  }

  @TempDir java.nio.file.Path site;

  private static WorldCellPick.Hit hit(double[] from, double[] toward, List<TileMesh> meshes) {
    return WorldCellPick.pick(
        new Ray(from, new double[] {toward[0] - from[0], toward[1] - from[1], toward[2] - from[2]}),
        null,
        meshes);
  }

  /// A far tile is drawn as a skin: each two by two blocks at the height of the highest. A face of
  /// it says where the ground is across and not how high, so the pick says its level is not a
  /// cell's.
  @Test
  void aSkinOfUnevenGroundGivesTheColumnAndSaysItsLevelIsNotACells() throws Exception {
    // One block stands five high and the three beside it three high.
    var tops =
        List.of(
            TestTiles.flat(0, 0, -1, GRAY, 0, 5 * 64, 0, 64),
            TestTiles.flat(0, 0, -1, GRAY, 64, 3 * 64, 0, 64),
            TestTiles.flat(0, 0, -1, GRAY, 0, 3 * 64, 64, 64),
            TestTiles.flat(0, 0, -1, GRAY, 64, 3 * 64, 64, 64));
    var tile = TestTiles.read(site, TestTiles.json("world", null, 0, 0, 0, List.of(), tops));
    var atlas = new AtlasBuilder("none", java.util.Optional.empty());
    var whole = MeshBuilder.build("whole", tile, atlas).mesh();
    var skin = MeshBuilder.build("skin", tile, atlas, MeshBuilder.Form.SKIN).mesh();
    assertEquals(TilePlan.SKIN, skin.detail());
    double[] above = {1.5, 40, 1.5};
    double[] below = {1.5, 0, 1.5};

    var near = hit(above, below, List.of(whole));
    assertEquals(new Point(1, 2, 1), near.cell(), "drawn whole, the ground there is three high");
    assertTrue(near.exact());

    var far = hit(above, below, List.of(skin));
    assertFalse(far.exact(), "the skin shows the highest of the four over all of them");
    assertEquals(1, far.cell().x());
    assertEquals(1, far.cell().z());
    assertEquals(4, far.cell().y(), "which is why its level is not shown or copied");
  }

  /// The zoomed-out view stands walls between the columns of a skin. A wall is no block's side, and
  /// the column behind it is the one named.
  @Test
  void aWallOfASkinGivesTheColumnBehindItAndNoLevel() {
    var column = PickMeshes.tile("far", 0, 0, List.of(new Box(0, 0, 0, 128, 320, 128, GRAY)));
    var skin =
        new TileMesh(
            column.key(),
            TilePlan.SKIN,
            column.vertices(),
            column.quadCount(),
            column.translucentQuads(),
            column.bounds());
    var east = hit(new double[] {30, 1.5, 1.5}, new double[] {0, 1.5, 1.5}, List.of(skin));
    assertFalse(east.exact());
    assertEquals(1, east.cell().x());
    assertEquals(1, east.cell().z());
    var north = hit(new double[] {0.5, 2.5, -30}, new double[] {0.5, 2.5, 0}, List.of(skin));
    assertFalse(north.exact());
    assertEquals(0, north.cell().x());
    assertEquals(0, north.cell().z());
    // A whole tile in front of a skin is exact, and behind one is not reached.
    var block = PickMeshes.tile("near", 0, 0, List.of(Box.block(5, 1, 1, GRAY)));
    var both = hit(new double[] {30, 1.5, 1.5}, new double[] {0, 1.5, 1.5}, List.of(skin, block));
    assertTrue(both.exact());
    assertEquals(new Point(5, 1, 1), both.cell());
  }

  /// A known limit, held here as it is. A cutaway can open the ground a skin's wall is the side of,
  /// and the wall is then seen from inside. Nothing in the wall says which side of it is the higher
  /// ground, so the pick takes it to be seen from outside and names the column past it: one block
  /// across from the wall's own, in a reading that already says it is no cell's.
  @Test
  void aWallOfASkinSeenFromInsideUnderACutawayNamesTheColumnPastIt() {
    var column = PickMeshes.tile("far", 0, 0, List.of(new Box(0, 0, 0, 128, 320, 128, GRAY)));
    var skin =
        new TileMesh(
            column.key(),
            TilePlan.SKIN,
            column.vertices(),
            column.quadCount(),
            column.translucentQuads(),
            column.bounds());
    // From inside the column, which stands from x 0 to 2 and five blocks high and is cut open at
    // level 3, toward its east wall at x = 2.
    var out =
        WorldCellPick.pick(
            new Ray(new double[] {1, 3.5, 1.5}, new double[] {1, -0.5, 0}),
            CutRegion.above(3),
            List.of(skin));
    assertFalse(out.exact());
    assertEquals(2, out.cell().x(), "the column past the wall, where the wall's own ends at 1");
    assertEquals(1, out.cell().z());
  }

  private static final int BLOCK = 64;

  /// A side of a block one block wide and high on the plane x = `x` blocks, which looks toward
  /// lower x: the side the column at `x` shows where nothing stands beside it.
  private static TestTiles.Quad westSide(int x, int y, int z) {
    int px = x * BLOCK;
    int low = y * BLOCK;
    int high = low + BLOCK;
    int north = z * BLOCK;
    int south = north + BLOCK;
    return new TestTiles.Quad(
        0,
        1,
        0,
        -1,
        new int[] {
          px, low, south, 1024, 0, px, high, south, 1024, 1024, px, high, north, 0, 1024, px, low,
          north, 0, 0
        });
  }

  private static TestTiles.Quad ground(int x, int height, int z) {
    return TestTiles.flat(0, 1, 0, -1, x * BLOCK, height * BLOCK, z * BLOCK, BLOCK);
  }

  private TileMesh built(List<TestTiles.Quad> quads, MeshBuilder.Form form) {
    var tile =
        TestTiles.read(site, TestTiles.json(null, 0, 0, 0, List.of("minecraft:block/a"), quads));
    return MeshBuilder.build("k", tile, AtlasBuilder.flat("none", GRAY), form).mesh();
  }

  /// A whole tile as the view draws it: ground 40 high over the columns 5 to 7 at z 5, and under it
  /// a face 20 high that the shell leaves out as buried. The floor is a sixty-fourth under that
  /// face, twenty blocks under the bounds of what the tile draws.
  private TileMesh shellWithAFloor() {
    return built(
        List.of(ground(5, 40, 5), ground(6, 40, 5), ground(7, 40, 5), ground(6, 20, 5)),
        MeshBuilder.Form.SHELL);
  }

  /// The view lays a dark floor under every tile, for the mouth of a cave to end on. It is under
  /// the lowest cell the tile has, so a ray that ends on it names no cell, and it is still the end
  /// of the ray.
  @Test
  void theFloorUnderATileIsNoCellAndStillEndsTheRay() {
    var shell = shellWithAFloor();
    assertEquals(40, shell.bounds().minY(), "the bounds are of the tile's own faces");
    // Down onto the ground from above: the ground, as ever.
    var top = hit(new double[] {6.5, 60, 5.5}, new double[] {6.5, 0, 5.5}, List.of(shell));
    assertEquals(new Point(6, 39, 5), top.cell());
    assertTrue(top.exact());

    // In under the ground from its open side, where the shell drew nothing, and down to the floor.
    var under = hit(new double[] {2, 30, 5.5}, new double[] {6.5, 19.9, 5.5}, List.of(shell));
    assertNull(under.cell(), "the cell under the lowest face is not one the tile has");
    assertFalse(under.exact());
    assertTrue(under.named().isEmpty());
    assertTrue(top.named().isPresent());
    // From under the world, a ray that stops short of the bounds of the tile's own faces.
    var below = hit(new double[] {6.5, 0, 5.5}, new double[] {6.5, 19.9, 5.5}, List.of(shell));
    assertNull(below.cell());
    assertEquals(20 - 1.0 / 64, below.distance() * 19.9, 1e-9, "it ends on the floor itself");

    // Ground of another tile behind the floor is hidden by it and is not named.
    var behind = PickMeshes.tile("behind", 0, 0, List.of(Box.block(8, 15, 5, GRAY)));
    var through =
        hit(new double[] {2, 30, 5.5}, new double[] {6.5, 19.9, 5.5}, List.of(behind, shell));
    assertNull(through.cell(), "the floor is drawn in front of it");
    // And ground in front of the floor is.
    var front = PickMeshes.tile("front", 0, 0, List.of(Box.block(4, 24, 5, GRAY)));
    assertEquals(
        new Point(4, 24, 5),
        hit(new double[] {2, 30, 5.5}, new double[] {6.5, 19.9, 5.5}, List.of(front, shell))
            .cell());
  }

  /// A skin has the same floor, and the same answer.
  @Test
  void theFloorUnderASkinIsNoCell() {
    var skin = built(List.of(ground(10, 10, 10), ground(12, 3, 10)), MeshBuilder.Form.SKIN);
    assertEquals(TilePlan.SKIN, skin.detail());

    var below = hit(new double[] {12.5, -5, 10.5}, new double[] {12.5, 2, 10.5}, List.of(skin));

    assertNull(below.cell());
    assertEquals((3 - 1.0 / 64 + 5) / 7, below.distance(), 1e-9);
  }

  /// Where the terrain ends, the view closes a cave the cut goes through with caps, drawn as the
  /// side of the ground is. A cap stands on the side of the cell it closes, which is a cell of the
  /// snapshot like the ones above and below it, so it names that cell as their sides name theirs.
  /// What the cell holds is the engine's to say, and the readout does not say it.
  @Test
  void aCapOverACaveAtTheEdgeOfTheTerrainNamesTheCellItCloses() {
    // The column at 5, 5 with the side it shows toward lower x: ground at 40, the bottom of the
    // world at 0, and a cave from 10 to 14.
    var quads = new java.util.ArrayList<TestTiles.Quad>();
    quads.add(ground(5, 40, 5));
    quads.add(ground(5, 0, 5));
    for (int cell = 0; cell < 40; cell++)
      if (cell < 10 || cell > 14) quads.add(westSide(5, cell, 5));
    var shell = built(quads, MeshBuilder.Form.SHELL);
    var open = built(quads, MeshBuilder.Form.ALL);

    double[] west = {-20, 12.5, 5.5};
    double[] cave = {5.5, 12.5, 5.5};
    // Without the cap the ray goes in at the cave and meets nothing of this column.
    assertNull(hit(west, cave, List.of(open)));
    var cap = hit(west, cave, List.of(shell));
    assertEquals(new Point(5, 12, 5), cap.cell());
    assertTrue(cap.exact(), "a whole tile's cells are the cells drawn");
    // The side of solid ground beside it is named the same way.
    assertEquals(
        new Point(5, 20, 5),
        hit(new double[] {-20, 20.5, 5.5}, new double[] {5.5, 20.5, 5.5}, List.of(shell)).cell());
  }

  /// The walls a skin stands between its tops are made by the view, in flat colors. Like its tops
  /// they give a column and no level.
  @Test
  void aWallTheMeshBuilderStandsInASkinGivesAColumnAndNoLevel() {
    // Two cells of two by two blocks side by side along x, 10 high and 3 high.
    var skin = built(List.of(ground(10, 10, 10), ground(12, 3, 10)), MeshBuilder.Form.SKIN);

    // From over the lower ground toward the step between them.
    var wall = hit(new double[] {30, 6.5, 11.5}, new double[] {0, 6.5, 11.5}, List.of(skin));

    assertFalse(wall.exact());
    assertEquals(18, wall.distance() * 30, 1e-9, "the wall stands where the higher cell ends");
    assertEquals(11, wall.cell().x(), "the column of the higher ground, whose side it is");
    assertEquals(11, wall.cell().z());
    // The top of the lower cell is stretched over its two by two blocks, and gives the column
    // under the pointer.
    var top = hit(new double[] {13.5, 40, 11.5}, new double[] {13.5, 0, 11.5}, List.of(skin));
    assertFalse(top.exact());
    assertEquals(13, top.cell().x());
    assertEquals(11, top.cell().z());
  }

  @Test
  void aCellOfTheDesignIsMeasuredAlongTheSameRay() {
    var ray = new Ray(new double[] {5.5, 20, 7.5}, new double[] {0, -1, 0});
    assertEquals(16, WorldCellPick.distance(ray, 5, 3, 7), 1e-9);
    assertEquals(16, WorldCellPick.pick(ray, null, MESHES).distance(), 1e-9);
    assertEquals(Double.POSITIVE_INFINITY, WorldCellPick.distance(ray, 6, 3, 7));
  }
}
