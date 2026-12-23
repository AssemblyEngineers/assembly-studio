package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// A kit that another program writes is told to the engine, and counts as a change of the design
/// that uses it.
class WatchedKitTest {
  @TempDir Path directory;

  // One where the engine reads a site's kits, and one outside the data folder.
  @ParameterizedTest
  @ValueSource(strings = {"data/kits/wall.aekit", "kits/wall.aekit"})
  void aKitChangedByAnotherProgramIsANewSourceEdit(String path) throws Exception {
    var site = Files.createDirectories(directory.resolve("site")).toRealPath();
    var kit = site.resolve(path);
    Files.createDirectories(kit.getParent());
    Files.writeString(kit, "before\n");
    var heard = new AtomicInteger();
    var serve = WatchedSourceChangeTest.command(directory);
    try (var server = new LiveLanguageServer(serve, site)) {
      server.onDesignChange(heard::incrementAndGet);
      EngineWaits.awaitReady(server);
      long before = server.designSourceRevision();
      var watched = SiteWatchTestSupport.nextObservation(server, kit);

      Files.writeString(kit, "changed elsewhere\n");

      assertTrue(watched.get(30, TimeUnit.SECONDS), "the engine is told of the kit");
      assertTrue(server.designSourceRevision() > before, "the change is a source edit");
      assertTrue(heard.get() > 0, "and listeners hear of it");
    }
  }
}
