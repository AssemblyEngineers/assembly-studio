package org.assemblyengine.studio.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A saved cut region and the older state that held only a cutaway height.
class SiteStateCutRegionTest {
  @TempDir Path temp;

  private SiteStateStore store(String name) throws Exception {
    var site = Files.createDirectories(temp.resolve(name));
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    return SiteStateStore.open(temp.resolve("config").resolve("sites"), site);
  }

  @Test
  void aCutRegionRoundTripsWithItsOpenSidesLeftOut() throws Exception {
    var store = store("one");
    var box = new SiteState.CutBox(10, 20, 64, null, 5, 9, "MIN_Y");
    var view = new SiteState.View(null, null, "SCENE", false, null, null, null, null, box);
    store.save(SiteState.empty().withView(view));

    var read = store.load().view();
    assertEquals(box, read.cutRegion());
    assertNull(read.cutHeight());
    assertFalse(Files.readString(store.file()).contains("maxY"));
  }

  @Test
  void aSiteSavedWithOnlyAHeightStillLoadsItAndHasNoRegion() throws Exception {
    var store = store("two");
    Files.createDirectories(store.file().getParent());
    Files.writeString(
        store.file(), "{\"format\": 1, \"view\": {\"mode\": \"SCENE\", \"cutHeight\": 72}}\n");

    var view = store.load().view();
    assertEquals(72, view.cutHeight());
    assertNull(view.cutRegion());
  }
}
