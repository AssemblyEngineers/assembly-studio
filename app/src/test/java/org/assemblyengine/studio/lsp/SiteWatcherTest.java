package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SiteWatcherTest {
  @TempDir Path site;

  @Test
  void onlyTheInspectedWorldLockAndAssemblyDataCountAsInputs() throws Exception {
    try (var watcher =
        new SiteWatcher(site, Path.of("bay"), ignored -> {}, () -> {}, ignored -> {}, false)) {
      assertTrue(watcher.relevant(site.resolve("world.lock")));
      assertFalse(watcher.relevant(site.resolve("ae.lock")));
      assertTrue(watcher.relevant(site.resolve("bay/data/shape.bin")));
      assertFalse(watcher.relevant(site.resolve("data/shape.bin")));
      assertFalse(watcher.relevant(site.resolve("bay/Data/shape.bin")));
    }
  }

  @Test
  void generatedOutputsNeverInvalidateTheirOwnDesign() throws Exception {
    try (var watcher = new SiteWatcher(site, ignored -> {}, () -> {}, ignored -> {})) {
      for (String path :
          List.of(
              ".ae/jobs",
              ".ae/jobs/serve-1/compile.json",
              ".ae/scene",
              ".ae/scene/tiles/tile.json",
              ".ae/scene/cells/cell.json",
              ".ae/studio",
              ".ae/studio/annotations.json",
              ".ae-world/jobs/serve-1/compile.json",
              ".ae-world/scene/tiles/tile.json",
              ".ae-world/scene/cells/cell.json",
              ".ae-world/studio/annotations.json",
              // The agent's runtime writes here while a turn runs, and git keeps its own files.
              ".claude/.cc-writes/x.ae",
              ".git/objects/ab/cd")) {
        assertFalse(watcher.relevant(site.resolve(path)), path);
      }
      for (String path :
          List.of(
              "site.ae",
              "plots/road.ae",
              "ae.lock",
              "data/road.json",
              ".ae/protections.json",
              ".ae/components/component.jar",
              ".ae/manifests/capture.json",
              ".ae/snapshots/capture.json",
              ".ae/registry/blocks.json",
              ".ae-world/snapshots/capture.json",
              ".ae-world/plans/p-0000000000000000/manifest.json",
              ".ae-world/history/entries/r-000000000001/receipt.json",
              ".ae/plans/p-0000000000000000/manifest.json",
              ".ae/plans/p-0000000000000000/renders/renders.json",
              "receipts",
              "receipts/r-000000000001/receipt.json",
              "index/manifest.json")) {
        assertTrue(watcher.relevant(site.resolve(path)), path);
      }
    }
  }

  @Test
  void diskEventsIncludeNewPlansAndPublicReceiptsButNotGeneratedDirectories() throws Exception {
    for (String path : List.of(".ae/scene/tiles", ".ae/jobs", ".ae/studio"))
      Files.createDirectories(site.resolve(path));
    var changes = new LinkedBlockingQueue<List<Map<String, Object>>>();
    var failures = new LinkedBlockingQueue<Exception>();
    var watcher = new SiteWatcher(site, changes::add, () -> {}, failures::add);
    try {
      var thread = Thread.ofVirtual().start(watcher::run);
      assertTrue(changes.poll(5, TimeUnit.SECONDS) != null, "Initial watches registered");
      var plan = Files.createDirectories(site.resolve(".ae/plans/p-0000000000000000"));
      Files.writeString(plan.resolve("manifest.json"), "{}");
      awaitPath(changes, ".ae/plans");
      var receipt = Files.createDirectories(site.resolve("receipts/r-000000000001"));
      Files.writeString(receipt.resolve("receipt.json"), "{}");
      awaitPath(changes, "receipts");
      watcher.close();
      thread.join(5000);
      assertFalse(thread.isAlive());
      assertTrue(failures.isEmpty(), failures.toString());
      assertTrue(
          changes.stream()
              .flatMap(List::stream)
              .noneMatch(change -> change.get("uri").toString().contains("/.ae/scene/")));
    } finally {
      watcher.close();
    }
  }

  @Test
  void generatedWritesDoNotPublishChanges() throws Exception {
    Files.createDirectories(site.resolve(".ae/scene/tiles"));
    Files.createDirectories(site.resolve(".ae/jobs"));
    Files.createDirectories(site.resolve(".ae/studio"));
    var changes = new LinkedBlockingQueue<List<Map<String, Object>>>();
    try (var watcher = new SiteWatcher(site, changes::add, () -> {}, ignored -> {})) {
      Thread.ofVirtual().start(watcher::run);
      assertTrue(changes.poll(5, TimeUnit.SECONDS) != null);
      Files.writeString(site.resolve(".ae/scene/tiles/tile.json"), "{}");
      Files.writeString(site.resolve(".ae/jobs/job.json"), "{}");
      Files.writeString(site.resolve(".ae/studio/annotations.json"), "{}");
      assertTrue(changes.poll(400, TimeUnit.MILLISECONDS) == null);
    }
  }

  /// A folder's own modification only echoes an entry added or removed inside it. The first job
  /// folder changes `.ae`, which must not reach the engine as a change of `.ae` itself, while a
  /// watched file added there still does.
  @Test
  void aFolderChangedByAnEntryInsideItIsNotReported() throws Exception {
    Files.createDirectories(site.resolve(".ae"));
    var changes = new LinkedBlockingQueue<List<Map<String, Object>>>();
    try (var watcher = new SiteWatcher(site, changes::add, () -> {}, ignored -> {})) {
      Thread.ofVirtual().start(watcher::run);
      assertTrue(changes.poll(5, TimeUnit.SECONDS) != null);
      Files.createDirectories(site.resolve(".ae/jobs/serve-1"));
      // Long enough for a polling watcher to report the folder.
      var echo = changes.poll(4, TimeUnit.SECONDS);
      assertTrue(echo == null, String.valueOf(echo));
      Files.writeString(site.resolve(".ae/protections.json"), "{}");
      awaitPath(changes, ".ae/protections.json");
    }
  }

  @Test
  void wrongCaseReservedDataNamesAreNotWatchedAsData() throws Exception {
    try (var watcher = new SiteWatcher(site, ignored -> {}, () -> {}, ignored -> {})) {
      assertFalse(watcher.relevant(site.resolve("Data/solved/road.profile")));
      assertFalse(watcher.relevant(site.resolve("data/Solved/road.profile")));
      assertFalse(watcher.relevant(site.resolve("data/STORES/example.road/road/shape")));
      assertTrue(watcher.relevant(site.resolve("data/solved/road.profile")));
    }
  }

  /// A folder can be gone by the time its creation is read: a restore makes a folder for a file and
  /// an undo of it takes the folder away again. The walk that would watch it fails on a name that
  /// is no longer there, which ended the watch and the engine with it. Nothing is there to watch,
  /// and the watch goes on. What else fails is still told.
  @Test
  void aFolderGoneBeforeItIsWatchedDoesNotEndTheWatch() throws Exception {
    Files.createDirectories(site.resolve("plots"));
    try (var watcher = new SiteWatcher(site, ignored -> {}, () -> {}, ignored -> {})) {
      watcher.watchTree(site.resolve("plots/gone"));
      watcher.watchTree(site.resolve("plots"));

      // A folder that cannot be read is another matter, and is not passed over.
      var closed = Files.createDirectories(site.resolve("plots/closed"));
      var open = Files.getPosixFilePermissions(closed);
      Files.setPosixFilePermissions(closed, java.util.Set.of());
      try {
        org.junit.jupiter.api.Assertions.assertThrows(
            java.nio.file.AccessDeniedException.class,
            () -> watcher.watchTree(site.resolve("plots")));
      } finally {
        Files.setPosixFilePermissions(closed, open);
      }
    }
  }

  /// The walk reads a folder and then watches it, and a restore can take the folder away between
  /// the two, or leave a file of its name. There is nothing to watch, the folders beside it are
  /// watched all the same, and the watch goes on. Under `data` the folder is also looked at again
  /// before it is watched, and is gone there.
  @Test
  void aFolderRemovedBetweenBeingReadAndBeingWatchedIsPassedOver() throws Exception {
    for (String folder : List.of("plots/a", "plots/b", "plots/c", "data/a", "data/b"))
      Files.createDirectories(site.resolve(folder));
    try (var watcher = new SiteWatcher(site, ignored -> {}, () -> {}, ignored -> {})) {
      watcher.beforeWatching =
          directory -> {
            try {
              if (directory.equals(site.resolve("plots/a"))
                  || directory.equals(site.resolve("data/a"))) Files.delete(directory);
              if (directory.equals(site.resolve("plots/b"))) {
                Files.delete(directory);
                Files.writeString(directory, "a file now");
              }
            } catch (java.io.IOException failure) {
              throw new java.io.UncheckedIOException(failure);
            }
          };
      watcher.watchTree(site);
      for (String gone : List.of("plots/a", "plots/b", "data/a"))
        assertFalse(watcher.watches(site.resolve(gone)), gone);
      for (String there : List.of("plots", "plots/c", "data", "data/b"))
        assertTrue(watcher.watches(site.resolve(there)), there);
    }
  }

  /// A folder removed and made again between two looks at its parent is told of only as modified,
  /// and so is one made and filled before the first. Nothing watches the new folder, so what is
  /// saved in it would never be told. It is watched when its modification is read. A folder that is
  /// watched already is left as it is, and its modification is not reported either way.
  @Test
  void aFolderToldOfOnlyAsModifiedIsWatchedWhenNothingWatchesIt() throws Exception {
    Files.createDirectories(site.resolve("plots/old"));
    try (var watcher = new SiteWatcher(site, ignored -> {}, () -> {}, ignored -> {})) {
      watcher.watchTree(site);
      var made = Files.createDirectories(site.resolve("plots/made/inner"));
      assertFalse(watcher.watches(made.getParent()));

      var modify = java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY;
      assertTrue(watcher.folderEvent(modify, made.getParent()), "not reported");
      assertTrue(watcher.watches(made.getParent()));
      assertTrue(watcher.watches(made), "with the folders in it");

      var walked = new java.util.ArrayList<Path>();
      watcher.beforeWatching = walked::add;
      assertTrue(watcher.folderEvent(modify, site.resolve("plots/old")));
      assertEquals(List.of(), walked, "a watched folder is not walked again");

      // A file's modification is the file's to report, and scratch output is never watched.
      var file = Files.writeString(site.resolve("plots/road.ae"), "");
      assertFalse(watcher.folderEvent(modify, file));
      var jobs = Files.createDirectories(site.resolve(".ae/jobs"));
      assertTrue(watcher.folderEvent(modify, jobs));
      assertFalse(watcher.watches(jobs));
    }
  }

  private void awaitPath(LinkedBlockingQueue<List<Map<String, Object>>> changes, String relative)
      throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (System.nanoTime() < deadline) {
      var batch = changes.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
      if (batch == null) break;
      if (batch.stream()
          .anyMatch(change ->
              change.get("uri").toString().startsWith(site.resolve(relative).toUri().toString())))
        return;
    }
    throw new AssertionError("No disk event for " + relative);
  }

  /// A write in `.claude` or `.git` at the top of the site is no change to the site, and neither
  /// folder takes a watch: each write there refreshed the window, and a large `.git` used up the
  /// folders a watch may take.
  @Test
  void theAgentsAndGitsFoldersAreNotWatched() throws Exception {
    Files.createDirectories(site.resolve(".claude/.cc-writes"));
    Files.createDirectories(site.resolve(".git/objects"));
    var changes = new LinkedBlockingQueue<List<Map<String, Object>>>();
    try (var watcher = SiteWatcher.forWorkspace(site, changes::add, () -> {}, ignored -> {})) {
      Thread.ofVirtual().start(watcher::run);
      assertTrue(changes.poll(5, TimeUnit.SECONDS) != null, "Initial watches registered");
      Files.writeString(site.resolve(".claude/.cc-writes/write.json"), "{}");
      Files.writeString(site.resolve(".claude/settings.json"), "{}");
      Files.writeString(site.resolve(".git/objects/ab"), "x");
      assertTrue(changes.poll(400, TimeUnit.MILLISECONDS) == null, "no change published");
    }
    assertTrue(SiteWatcher.unwatched(Path.of(".claude/.cc-writes/x")));
    // Only the folders at the top of the site: a design folder may have any name.
    assertFalse(SiteWatcher.unwatched(Path.of("plots/.claude/x")));
    assertFalse(SiteWatcher.unwatched(Path.of(".ae/plans")));
  }
}
