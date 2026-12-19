package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.stream.Collectors;
import org.assemblyengine.studio.serve.SceneTile.Layer;
import org.assemblyengine.studio.view3d.TilePlan.Id;
import org.assemblyengine.studio.view3d.TilePlan.Wanted;
import org.junit.jupiter.api.Test;

class TilePlanTest {
  private static final List<Layer> WORLD = List.of(Layer.WORLD);

  private static Wanted find(List<Wanted> wanted, long tx, long tz) {
    return wanted.stream()
        .filter(w -> w.id().tx() == tx && w.id().tz() == tz)
        .findFirst()
        .orElseThrow();
  }

  @Test
  void aTileWithinTheNearDistanceIsWholeAndAnyOtherIsASkin() {
    // The camera is in the middle of tile (0, 0). Tile (3, 0) starts 160 blocks away and tile
    // (4, 0) 224, and whole tiles reach 192.
    var wanted = TilePlan.wanted(32, 32, 500, 192, 400, WORLD);

    assertEquals(TilePlan.WHOLE, find(wanted, 0, 0).id().detail());
    assertEquals(TilePlan.WHOLE, find(wanted, 3, 0).id().detail());
    assertEquals(160.0, find(wanted, 3, 0).distance(), 1e-9);
    assertEquals(TilePlan.SKIN, find(wanted, 4, 0).id().detail());
    assertEquals(224.0, find(wanted, 4, 0).distance(), 1e-9);
    assertEquals(TilePlan.WHOLE, find(wanted, -3, 0).id().detail());
    assertEquals(TilePlan.SKIN, find(wanted, 0, -4).id().detail());
    for (var w : wanted) {
      int expected = w.distance() <= 192 ? TilePlan.WHOLE : TilePlan.SKIN;
      assertEquals(expected, w.id().detail(), w.toString());
    }
  }

  @Test
  void howFarTheCameraIsNeverChangesHowATileIsDrawn() {
    // A camera 230, 288, 450 and 563 blocks from the middle of a site of 4 by 4 tiles asks for
    // views of twice that. The site was whole at the first and lost its snow, its sides and the
    // walls of its corner tiles at the others.
    for (double distance : new double[] {230, 288, 450, 563, 4000}) {
      var wanted = TilePlan.wanted(128, 128, 2 * distance, 256, 1024, WORLD);
      for (long tz = 0; tz < 4; tz++)
        for (long tx = 0; tx < 4; tx++)
          assertEquals(
              TilePlan.WHOLE,
              find(wanted, tx, tz).id().detail(),
              tx + "," + tz + " at " + distance);
    }
  }

  /// Limit tile requests to the captured area even when the camera sees far beyond it.
  @Test
  void aFarViewWantsOnlyTheSnapshotsWorldTilesAndEveryDesignTile() {
    TilePlan.Tiles snapshot = (tx, tz) -> tx >= 0 && tx < 4 && tz >= 0 && tz < 4;
    var wanted =
        TilePlan.wanted(
            -153,
            110,
            8000,
            256,
            256,
            (tx, tz) -> false,
            snapshot,
            1024,
            List.of(Layer.WORLD, Layer.DESIGN));
    var world = wanted.stream().filter(w -> w.id().layer() == Layer.WORLD).toList();
    assertEquals(16, world.size());
    for (var w : world) assertTrue(snapshot.has(w.id().tx(), w.id().tz()), w.toString());
    for (int i = 1; i < world.size(); i++)
      assertTrue(world.get(i - 1).distance() <= world.get(i).distance(), "nearest first");
    assertEquals(1024, wanted.stream().filter(w -> w.id().layer() == Layer.DESIGN).count());
  }

  @Test
  void aWholeTileStaysWholeALittleBeyondTheNearDistanceAndASkinIsNotMadeWholeThere() {
    // Tile (4, 0) starts 224 blocks from a camera at x 32 and 200 from one at x 56. Whole tiles
    // reach 192, and one that is whole already is kept to 208.
    TilePlan.Tiles wasWhole = (tx, tz) -> tx == 4 && tz == 0;
    TilePlan.Tiles none = (tx, tz) -> false;

    var kept = TilePlan.wanted(56, 32, 500, 192, 208, wasWhole, 400, WORLD);
    assertEquals(200.0, find(kept, 4, 0).distance(), 1e-9);
    assertEquals(TilePlan.WHOLE, find(kept, 4, 0).id().detail());
    // The tile beside it is within the same distance and was a skin, so it is one still.
    assertTrue(find(kept, 4, 1).distance() < 208, "distance " + find(kept, 4, 1).distance());
    assertEquals(TilePlan.SKIN, find(kept, 4, 1).id().detail());

    var fresh = TilePlan.wanted(56, 32, 500, 192, 208, none, 400, WORLD);
    assertEquals(TilePlan.SKIN, find(fresh, 4, 0).id().detail());

    var beyond = TilePlan.wanted(32, 32, 500, 192, 208, wasWhole, 400, WORLD);
    assertEquals(TilePlan.SKIN, find(beyond, 4, 0).id().detail());
    assertEquals(16.0, TilePlan.KEEP_MARGIN);
  }

  @Test
  void everyTileIsASkinOnceABlockIsUnderHalfAPixelAndWholeAgainOnlyWellOverThat() {
    assertFalse(TilePlan.allSkins(0.5, false));
    assertTrue(TilePlan.allSkins(0.49, false));
    // Between the two sizes the tiles stay as they were, so the switch has no flicker.
    assertTrue(TilePlan.allSkins(0.6, true));
    assertFalse(TilePlan.allSkins(0.6, false));
    assertFalse(TilePlan.allSkins(0.625, true));

    // A near distance below zero makes every tile a skin, the one under the camera too.
    var wanted = TilePlan.wanted(32, 32, 300, -1, -1, (tx, tz) -> true, 400, WORLD);
    assertTrue(wanted.stream().allMatch(w -> w.id().detail() == TilePlan.SKIN));
    assertEquals(0.0, wanted.get(0).distance());
  }

  @Test
  void everyTileIsAskedOfTheEngineAtDetailZero() {
    // The engine's detail 1 has no snow layer, so a skin made from it was bare.
    assertEquals(0, TilePlan.ENGINE_DETAIL);
    assertEquals(TilePlan.SKIN, TilePlan.otherDetail(TilePlan.WHOLE));
    assertEquals(TilePlan.WHOLE, TilePlan.otherDetail(TilePlan.SKIN));
  }

  @Test
  void tilesComeNearestFirstAndNoneBeyondTheViewDistanceIsWanted() {
    var wanted = TilePlan.wanted(32, 32, 200, 64, 400, WORLD);

    assertEquals(new Id(Layer.WORLD, 0, 0, 0), wanted.get(0).id());
    for (int i = 1; i < wanted.size(); i++)
      assertTrue(wanted.get(i - 1).distance() <= wanted.get(i).distance());
    assertTrue(wanted.stream().allMatch(w -> w.distance() <= 200));
    assertTrue(wanted.stream().anyMatch(w -> w.distance() > 100));
  }

  @Test
  void theNearestTilesAreKeptWhenThereAreMoreThanTheLimit() {
    var wanted = TilePlan.wanted(32, 32, 10_000, 64, 9, WORLD);

    assertEquals(9, wanted.size());
    assertEquals(9, new HashSet<>(wanted.stream().map(Wanted::id).toList()).size());
    assertTrue(
        wanted.stream().allMatch(w -> Math.abs(w.id().tx()) <= 1 && Math.abs(w.id().tz()) <= 1));
  }

  @Test
  void aCameraAtANegativeCoordinateIsInTheTileBelowZero() {
    var wanted = TilePlan.wanted(-1, -1, 0, 64, 9, WORLD);

    assertEquals(List.of(new Id(Layer.WORLD, -1, -1, 0)), wanted.stream().map(Wanted::id).toList());
  }

  @Test
  void everyLayerGetsTheTilesInView() {
    var wanted = TilePlan.wanted(32, 32, 64, 64, 9, List.of(Layer.WORLD, Layer.DESIGN));

    var layers = wanted.stream().map(w -> w.id().layer()).collect(Collectors.toSet());
    assertEquals(java.util.Set.of(Layer.WORLD, Layer.DESIGN), layers);
    assertEquals(
        wanted.stream().filter(w -> w.id().layer() == Layer.WORLD).count(),
        wanted.stream().filter(w -> w.id().layer() == Layer.DESIGN).count());
  }

  @Test
  void manyMissingTilesAreRequestedInBlocksOfAtMostTwentyFiveATileOnce() {
    var wanted = TilePlan.wanted(32, 32, 64 * 6, 64 * 2, 400, WORLD);
    assertTrue(wanted.size() > 100);

    var batches = TilePlan.batches(wanted);

    var seen = new HashSet<Id>();
    for (var batch : batches) {
      assertTrue(batch.tiles() <= 25, batch.toString());
      assertTrue(batch.tiles() >= batch.missing().size());
      for (var w : batch.missing()) {
        assertTrue(seen.add(w.id()), "asked for twice: " + w);
        assertTrue(w.id().tx() >= batch.txMin() && w.id().tx() <= batch.txMax());
        assertTrue(w.id().tz() >= batch.tzMin() && w.id().tz() <= batch.tzMax());
      }
    }
    assertEquals(wanted.stream().map(Wanted::id).collect(Collectors.toSet()), seen);
    for (int i = 1; i < batches.size(); i++)
      assertTrue(batches.get(i - 1).distance() <= batches.get(i).distance());
  }

  @Test
  void aBatchNamesTheCellsOfItsTilesAndNothingBeyond() {
    var batches =
        TilePlan.batches(
            List.of(
                new Wanted(new Id(Layer.WORLD, -1, 2, 0), 1),
                new Wanted(new Id(Layer.WORLD, -3, 3, 0), 2)),
            TilePlan.CELLS_BLOCK_TILES);

    assertEquals(1, batches.size());
    var region = batches.get(0).region();
    assertEquals(-192, region.min().x());
    assertEquals(128, region.min().z());
    assertEquals(-1, region.max().x());
    assertEquals(255, region.max().z());
    assertEquals(6, batches.get(0).tiles());
  }

  /// The engine builds the tiles of one request one after another and separate requests at the same
  /// time, so tiles are asked for four at a time, the nearest block first.
  @Test
  void tilesAreAskedForInAlignedBlocksOfFourNearestFirst() {
    var wanted = new java.util.ArrayList<Wanted>();
    for (int tz = 0; tz < 4; tz++)
      for (int tx = 0; tx < 4; tx++)
        wanted.add(new Wanted(new Id(Layer.WORLD, tx, tz, 0), Math.hypot(tx - 2.5, tz - 2.5)));

    var batches = TilePlan.batches(wanted);

    assertEquals(4, batches.size(), "a site of 16 tiles is four requests");
    for (var batch : batches) {
      assertEquals(4, batch.tiles());
      assertEquals(0, batch.txMin() % 2);
      assertEquals(0, batch.tzMin() % 2);
    }
    assertEquals(2, batches.getFirst().txMin(), "the block round the camera comes first");
    assertEquals(2, batches.getFirst().tzMin());
  }

  @Test
  void aRequestNamesOneToTwentyFiveTiles() {
    assertThrows(IllegalArgumentException.class, () -> TilePlan.batches(List.of(), 6));
    assertThrows(IllegalArgumentException.class, () -> TilePlan.batches(List.of(), 0));
  }

  @Test
  void aRequestHoldsOneLayerAndTheWholeTilesAndSkinsOfItsBlockTogether() {
    var batches =
        TilePlan.batches(
            List.of(
                new Wanted(new Id(Layer.WORLD, 0, 0, TilePlan.WHOLE), 1),
                new Wanted(new Id(Layer.WORLD, 1, 0, TilePlan.SKIN), 2),
                new Wanted(new Id(Layer.DESIGN, 0, 0, TilePlan.WHOLE), 3)));

    // Both are made from the engine's one file of the tile, so two requests would have had the
    // engine answer for the same rectangle twice.
    assertEquals(2, batches.size());
    assertEquals(Layer.WORLD, batches.get(0).layer());
    assertEquals(2, batches.get(0).missing().size());
    assertEquals(Layer.DESIGN, batches.get(1).layer());
  }

  @Test
  void noTwoRequestsOfAViewNameTheSameTile() {
    // Near tiles whole and the others skins, in every block of the view.
    var batches = TilePlan.batches(TilePlan.wanted(32, 32, 64 * 8, 64 * 2, 400, WORLD));

    var named = new HashSet<String>();
    for (var batch : batches)
      for (long tz = batch.tzMin(); tz <= batch.tzMax(); tz++)
        for (long tx = batch.txMin(); tx <= batch.txMax(); tx++)
          assertTrue(named.add(tx + "," + tz), "tile " + tx + "," + tz + " is in two requests");
  }

  private static TilePlan.Reveal eyeAt(double x, double z) {
    return new TilePlan.Reveal(Optional.of(new WalkingEye(x, z)), Optional.empty());
  }

  private static TilePlan.Reveal cutAt(int level) {
    return new TilePlan.Reveal(Optional.empty(), Optional.of(CutRegion.above(level)));
  }

  @Test
  void noEyeAndNoCutMakeNoTileFull() {
    assertFalse(TilePlan.full(0, 0, TilePlan.Reveal.NONE, OptionalInt.of(200)));
    assertFalse(TilePlan.full(0, 0, TilePlan.Reveal.NONE, OptionalInt.empty()));
  }

  @Test
  void aTileTheEyeIsInOrNearIsFullAndAFarOneIsNot() {
    var top = OptionalInt.of(80);
    // The eye is in tile (0, 0), 10 blocks from its east edge.
    var eye = eyeAt(54, 20);

    assertTrue(TilePlan.full(0, 0, eye, top));
    assertTrue(TilePlan.full(1, 0, eye, top), "the next tile starts 10 blocks away");
    assertFalse(TilePlan.full(2, 0, eye, top), "this one starts 74 blocks away");
    assertFalse(TilePlan.full(-1, 0, eye, top), "this one ends 54 blocks away");
  }

  @Test
  void aTileACutOpensUpIsFullAndAnotherIsNot() {
    assertTrue(TilePlan.full(0, 0, cutAt(60), OptionalInt.of(80)), "a roof above the cut");
    assertFalse(TilePlan.full(0, 0, cutAt(90), OptionalInt.of(80)), "nothing above the cut");
    assertFalse(TilePlan.full(0, 0, cutAt(80), OptionalInt.of(80)), "the top is at the cut");
    assertTrue(
        TilePlan.full(0, 0, cutAt(60), OptionalInt.empty()),
        "a tile not built yet is built in the form the cut needs");
  }

  @Test
  void aTileAgainstAnAlignedRegionSideIsFullSinceTheCutExposesItsWall() {
    // The region ends at the edge of tile 0, so the tile beside it is outside the region but its
    // wall facing the region is what the cut shows. A shell has dropped the rows of that wall
    // that lie far below the tile's top.
    var reveal =
        new TilePlan.Reveal(Optional.empty(), Optional.of(CutRegion.over(0, 63, 60, 0, 63)));

    assertTrue(TilePlan.full(0, 0, reveal, OptionalInt.of(80)));
    assertTrue(TilePlan.full(1, 0, reveal, OptionalInt.of(80)), "against the east side");
    assertTrue(TilePlan.full(0, 1, reveal, OptionalInt.of(80)), "against the south side");
    assertFalse(TilePlan.full(2, 0, reveal, OptionalInt.of(80)), "a tile apart");
    assertFalse(TilePlan.full(-2, 0, reveal, OptionalInt.of(80)), "a tile apart on the west");
  }

  @Test
  void onlyWholeWorldTilesAreWantedFullAndTheDesignNever() {
    var wanted =
        TilePlan.wanted(
            32,
            32,
            500,
            100,
            100,
            (tx, tz) -> false,
            (tx, tz) -> true,
            (tx, tz) -> tx == 0 || tx == 4,
            400,
            List.of(Layer.WORLD, Layer.DESIGN));

    var origin =
        wanted.stream()
            .filter(w -> w.id().layer() == Layer.WORLD && w.id().tx() == 0 && w.id().tz() == 0)
            .findFirst()
            .orElseThrow();
    assertEquals(TilePlan.FULL, origin.id().detail());
    assertTrue(
        wanted.stream()
            .filter(w -> w.id().layer() == Layer.WORLD && w.id().tx() == 4)
            .allMatch(w -> w.id().detail() == TilePlan.SKIN),
        "a skin is not made full");
    assertTrue(
        wanted.stream()
            .filter(w -> w.id().layer() == Layer.DESIGN)
            .noneMatch(w -> w.id().detail() == TilePlan.FULL));
  }

  @Test
  void aFullTileIsStoodInForByItsShellThenItsSkin() {
    assertArrayEquals(new int[] {TilePlan.WHOLE, TilePlan.SKIN}, TilePlan.standIns(TilePlan.FULL));
  }
}
