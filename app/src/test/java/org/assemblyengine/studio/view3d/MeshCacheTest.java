package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.studio.serve.SceneTile.Layer;
import org.assemblyengine.studio.view3d.MeshCache.Entry;
import org.assemblyengine.studio.view3d.TilePlan.Id;
import org.junit.jupiter.api.Test;

class MeshCacheTest {
  private static Entry entry(long tx, long tz, int bytes) {
    var mesh =
        new TileMesh(
            "k" + tx + "," + tz,
            0,
            ByteBuffer.allocateDirect(bytes),
            bytes / 64,
            new Bounds((int) tx * 64, (int) tz * 64, 0, 0));
    return new Entry(new Id(Layer.WORLD, tx, tz, 0), mesh);
  }

  private static List<String> keys(List<Entry> entries) {
    return entries.stream().map(e -> e.mesh().key()).toList();
  }

  @Test
  void theFarthestTileFromTheCameraGoesFirstWhateverOrderTheyArrivedIn() {
    var cache = new MeshCache(192);
    assertEquals(List.of(), cache.put(entry(5, 0, 64), 0, 0));
    assertEquals(List.of(), cache.put(entry(1, 0, 64), 0, 0));
    assertEquals(List.of(), cache.put(entry(3, 0, 64), 0, 0));
    assertEquals(192, cache.bytes());

    var removed = cache.put(entry(2, 0, 64), 0, 0);

    assertEquals(List.of("k5,0"), keys(removed));
    assertEquals(192, cache.bytes());
    assertNull(cache.get("k5,0"));
    assertNotNull(cache.get("k1,0"));
    assertNotNull(cache.get("k2,0"));
    assertNotNull(cache.get("k3,0"));
  }

  @Test
  void tilesTheCameraNoLongerWantsGoBeforeAWantedTileThatIsFarther() {
    var cache = new MeshCache(128);
    // The camera moved on: tile 1 is next to it and no longer wanted, tile 9 is wanted and far.
    cache.put(entry(9, 0, 64), 0, 0);
    cache.put(entry(1, 0, 64), 0, 0);

    var removed = cache.put(entry(5, 0, 64), 0, 0, e -> e.id().tx() != 1);

    assertEquals(List.of("k1,0"), keys(removed));
    assertNotNull(cache.get("k9,0"));
    assertNotNull(cache.get("k5,0"));
  }

  @Test
  void aTileFartherThanEverythingKeptIsTheOneThatIsRefused() {
    var cache = new MeshCache(128);
    cache.put(entry(1, 0, 64), 0, 0);
    cache.put(entry(2, 0, 64), 0, 0);

    var removed = cache.put(entry(9, 0, 64), 0, 0);

    assertEquals(List.of("k9,0"), keys(removed));
    assertEquals(2, cache.size());
  }

  @Test
  void aLargeTileRemovesAsManyFarTilesAsItTakes() {
    var cache = new MeshCache(192);
    cache.put(entry(4, 0, 64), 0, 0);
    cache.put(entry(3, 0, 64), 0, 0);
    cache.put(entry(2, 0, 64), 0, 0);

    var removed = cache.put(entry(1, 0, 128), 0, 0);

    assertEquals(List.of("k4,0", "k3,0"), keys(removed));
    assertEquals(192, cache.bytes());
  }

  @Test
  void theCameraDecidesWhatIsFarNotTheOrderOfTheKeys() {
    var cache = new MeshCache(128);
    cache.put(entry(0, 0, 64), 640, 0);
    cache.put(entry(10, 0, 64), 640, 0);

    var removed = cache.put(entry(5, 0, 64), 640, 0);

    assertEquals(List.of("k0,0"), keys(removed));
  }

  @Test
  void replacingATileDoesNotCountItTwice() {
    var cache = new MeshCache(128);
    cache.put(entry(1, 0, 64), 0, 0);
    cache.put(entry(1, 0, 128), 0, 0);

    assertEquals(128, cache.bytes());
    assertEquals(1, cache.size());
  }

  @Test
  void aTileRemovedIsNotCounted() {
    var cache = new MeshCache(1000);
    cache.put(entry(1, 0, 64), 0, 0);
    cache.remove("k1,0");
    cache.remove("k1,0");

    assertEquals(0, cache.bytes());
  }
}
