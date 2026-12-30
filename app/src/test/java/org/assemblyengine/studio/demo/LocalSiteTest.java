package org.assemblyengine.studio.demo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.studio.ConvertedWorld;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalSiteTest {
  @TempDir Path temp;

  @Test
  void opensLocalFilesWithoutDemoData() throws Exception {
    var root = Files.createDirectory(temp.resolve("site"));
    Files.writeString(root.resolve("site.ae"), "site");
    Files.createDirectories(root.resolve("designs"));
    Files.writeString(root.resolve("designs/one.ae"), "one");
    Files.createDirectories(root.resolve("designs/.hidden"));
    Files.writeString(root.resolve("designs/.hidden/secret.ae"), "hidden");
    var site = DemoSite.openLocal(root);
    assertFalse(site.isDemo());
    assertEquals(
        java.util.List.of(Path.of("site.ae"), Path.of("designs/one.ae")), site.designFiles());
    assertEquals("one", site.read(Path.of("designs/one.ae")));
    assertTrue(site.lsp().elements().isEmpty());
    assertNotNull(site.lsp().complete(Path.of("site.ae"), "", 0).note());
    assertTrue(site.check("anything").isEmpty());
  }

  @Test
  void theTreeLeavesOutToolAndEngineFolders() throws Exception {
    var root = Files.createDirectory(temp.resolve("site"));
    Files.writeString(root.resolve("site.ae"), "site");
    Files.writeString(root.resolve("notes.txt"), "notes");
    // An agent's settings, the engine's ownership index and its receipts are not the builder's.
    Files.createDirectories(root.resolve(".claude"));
    Files.writeString(root.resolve(".claude/settings.local.json"), "{}");
    Files.createDirectories(root.resolve("index"));
    Files.writeString(root.resolve("index/manifest.json"), "{}");
    Files.createDirectories(root.resolve("receipts/r-000000000001"));
    Files.writeString(root.resolve("receipts/r-000000000001/receipt.json"), "{}");
    var site = DemoSite.openLocal(root);
    assertEquals(
        java.util.List.of(Path.of("notes.txt"), Path.of("site.ae")),
        site.editorFiles().stream().sorted().toList());

    // A design file in either folder is the builder's: it is listed and opens, so the folder
    // shows with it, and the engine's records beside it stay out.
    Files.writeString(root.resolve("index/kept.ae"), "cells k {}");
    Files.writeString(root.resolve("receipts/old.ae"), "cells o {}");
    var withDesigns = DemoSite.openLocal(root);
    assertEquals(
        java.util.List.of(
            Path.of("index/kept.ae"),
            Path.of("notes.txt"),
            Path.of("receipts/old.ae"),
            Path.of("site.ae")),
        withDesigns.editorFiles().stream().sorted().toList());
    assertTrue(withDesigns.designFiles().contains(Path.of("index/kept.ae")));
    assertEquals("cells k {}", withDesigns.read(Path.of("index/kept.ae")));
  }

  @Test
  void rejectsMissingSiteAndPathsOutsideSite() throws Exception {
    var root = Files.createDirectory(temp.resolve("site"));
    assertThrows(UncheckedIOException.class, () -> DemoSite.openLocal(root));
    Files.writeString(root.resolve("site.ae"), "site");
    var outside = Files.writeString(temp.resolve("outside.ae"), "outside");
    Files.createSymbolicLink(root.resolve("link.ae"), outside);
    var site = DemoSite.openLocal(root);
    assertThrows(UncheckedIOException.class, () -> site.read(Path.of("../outside.ae")));
    assertThrows(UncheckedIOException.class, () -> site.read(Path.of("link.ae")));
    assertFalse(site.designFiles().contains(Path.of("link.ae")));
  }

  @Test
  void aConvertedFolderIsRefusedForWhatItIsAndASiteStillOpens() throws Exception {
    var converted = ConvertedWorld.convert(temp.resolve("hall"));
    var refused = assertThrows(UncheckedIOException.class, () -> DemoSite.openLocal(converted));
    assertInstanceOf(NewerWorld.Refused.class, refused.getCause());

    Files.writeString(converted.resolve("site.ae"), "site = {}\n");
    assertNotNull(DemoSite.openLocal(converted));
  }

  @Test
  void aLegacyWindowRefusesToListTheWorldThatReplacedItsSite() throws Exception {
    var root = Files.createDirectory(temp.resolve("hall"));
    Files.writeString(root.resolve("site.ae"), "site");
    var site = DemoSite.openLocal(root);
    ConvertedWorld.convert(root);
    for (var scan :
        java.util.List.<Runnable>of(
            site::discoverEditorFiles,
            site::discoverDesignFiles,
            () -> site.discoverDesignFiles(() -> java.util.List.of(Path.of("world.ae"))))) {
      var failure = assertThrows(UncheckedIOException.class, scan::run);
      assertInstanceOf(NewerWorld.Refused.class, failure.getCause());
    }
    assertEquals(java.util.List.of(Path.of("site.ae")), site.editorFiles());
  }

  @Test
  void interruptedSiteScanFailsWithoutClearingTheInterruptOrReturningPartialFiles()
      throws Exception {
    var root = Files.createDirectory(temp.resolve("interrupted-site"));
    Files.writeString(root.resolve("site.ae"), "site");
    Files.createDirectories(root.resolve("designs/nested"));
    Files.writeString(root.resolve("designs/nested/one.ae"), "one");
    var result = new AtomicReference<DemoSite>();
    var failure = new AtomicReference<Throwable>();
    var interruptPreserved = new AtomicReference<Boolean>();
    var scanner =
        new Thread(() -> {
          Thread.currentThread().interrupt();
          try {
            result.set(DemoSite.openLocal(root));
          } catch (Throwable thrown) {
            failure.set(thrown);
          } finally {
            interruptPreserved.set(Thread.currentThread().isInterrupted());
          }
        });

    scanner.start();
    scanner.join(5000);

    assertFalse(scanner.isAlive(), "an already-interrupted scan exits promptly");
    assertNull(result.get(), "an interrupted scan must not return a partial site");
    assertInstanceOf(UncheckedIOException.class, failure.get());
    assertInstanceOf(java.io.InterruptedIOException.class, failure.get().getCause());
    assertTrue(interruptPreserved.get(), "the scan must preserve the cancellation interrupt");
  }
}
