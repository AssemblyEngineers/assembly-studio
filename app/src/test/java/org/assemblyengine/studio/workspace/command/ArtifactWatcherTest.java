package org.assemblyengine.studio.workspace.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.SavedDocumentWrites;
import org.assemblyengine.studio.workspace.ApplyReceiptFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ArtifactWatcherTest {
  @TempDir Path site;

  // A folder moved away and back leaves each file's stamp as it was, and the watch service of
  // macOS reports what stood there in between under the other folder's name.
  @ParameterizedTest
  @ValueSource(strings = {"data/kits/x.aekit", "designs/x.ae"})
  @EnabledOnOs(OS.MAC)
  void aFolderMovedAwayAndBackEndsTheDateOfStudiosSave(String name, @TempDir Path outside)
      throws Exception {
    var file = site.resolve(name);
    var folder = Files.createDirectories(file.getParent());
    var aside = folder.resolveSibling("aside");
    var other = Files.createDirectory(outside.resolve("other"));
    Files.writeString(other.resolve(file.getFileName()), "# another\n");
    var changes = new LinkedBlockingQueue<Long>();
    try (var session = new LanguageServerSession()) {
      var writes = session.savedDocumentWrites();
      try (var watcher =
          new ArtifactWatcher(site, writes::writtenAt, writes::endDates, ignored -> {})) {
        watcher.onDesignChange(changes::add);
        awaitWatch(writes, file, changes);

        Files.move(folder, aside, StandardCopyOption.ATOMIC_MOVE);
        Files.move(other, folder, StandardCopyOption.ATOMIC_MOVE);
        settle(changes);
        long solveStarted = System.nanoTime();
        Files.move(folder, other, StandardCopyOption.ATOMIC_MOVE);
        Files.move(aside, folder, StandardCopyOption.ATOMIC_MOVE);
        settle(changes);

        // A late notice of the save finds the file exactly as the save left it. Whether the real
        // one comes under this name depends on the order the watch service looks at the folders.
        watcher.seen(List.of(file));

        assertTrue(settle(changes) - solveStarted >= 0, "what the solve read is gone");
      }
    }
  }

  // Studio's saves name no design file without a date, so a run of them keeps every date.
  @Test
  void aRunOfStudiosSavesKeepsEveryDate() throws Exception {
    var files =
        Stream.of("site.ae", "designs/east.ae", "data/kits/wall.aekit", "data/kits/roof.aekit")
            .map(site::resolve)
            .toList();
    for (var file : files) Files.createDirectories(file.getParent());
    var ended = new AtomicInteger();
    var changes = new LinkedBlockingQueue<Long>();
    try (var session = new LanguageServerSession()) {
      var writes = session.savedDocumentWrites();
      Runnable endDates =
          () -> {
            ended.incrementAndGet();
            writes.endDates();
          };
      try (var watcher = new ArtifactWatcher(site, writes::writtenAt, endDates, ignored -> {})) {
        watcher.onDesignChange(changes::add);
        awaitWatch(writes, files.getFirst(), changes);
        ended.set(0);

        // Saves are spread over several looks of a watch service that polls.
        for (int round = 0; round < 2; round++)
          for (var file : files) {
            save(writes, file, "# " + round + "\n");
            Thread.sleep(600);
          }
        settle(changes);

        assertEquals(0, ended.get());
        for (var file : files) assertTrue(writes.writtenAt(file).isPresent(), file.toString());
      }
    }
  }

  @Test
  void lostEventsEndEveryDate() throws Exception {
    var file = site.resolve("site.ae");
    var changes = new LinkedBlockingQueue<Long>();
    try (var session = new LanguageServerSession()) {
      var writes = session.savedDocumentWrites();
      try (var watcher =
          new ArtifactWatcher(site, writes::writtenAt, writes::endDates, ignored -> {})) {
        watcher.onDesignChange(changes::add);
        save(writes, file, "# saved\n");
        assertTrue(writes.writtenAt(file).isPresent());
        long lost = System.nanoTime();

        watcher.lost();

        assertTrue(writes.writtenAt(file).isEmpty());
        assertTrue(settle(changes) - lost >= 0, "lost events count as a change now");
      }
    }
  }

  /// Writes `file` as a save of Studio's does: a temporary file moved over it, and dated.
  private static void save(SavedDocumentWrites writes, Path file, String text) throws IOException {
    var temporary = file.resolveSibling("save.tmp");
    try (var recording = writes.beginWrite(file)) {
      Files.writeString(temporary, text);
      Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE);
      recording.saved(text);
    }
  }

  /// The watch is registered on its own thread, so `file` is saved until a save of it is heard.
  private static void awaitWatch(
      SavedDocumentWrites writes, Path file, LinkedBlockingQueue<Long> changes) throws Exception {
    for (int attempt = 0; attempt < 20; attempt++) {
      save(writes, file, "# saved " + attempt + "\n");
      if (changes.poll(5, TimeUnit.SECONDS) != null) {
        while (changes.poll(6, TimeUnit.SECONDS) != null) {}
        return;
      }
    }
    fail("no save was heard of");
  }

  /// The latest design change told of, up to a quiet time several polls long.
  private static long settle(LinkedBlockingQueue<Long> changes) throws InterruptedException {
    Long latest = changes.poll(30, TimeUnit.SECONDS);
    assertNotNull(latest, "no design change was told of");
    for (var next = changes.poll(6, TimeUnit.SECONDS);
        next != null;
        next = changes.poll(6, TimeUnit.SECONDS)) if (next - latest > 0) latest = next;
    return latest;
  }

  @Test
  void newArtifactsRefreshWithoutAConnectedEngine() throws Exception {
    Files.createDirectories(site.resolve(".ae/plans"));
    Files.createDirectories(site.resolve("receipts"));
    var changes = new LinkedBlockingQueue<Boolean>();
    var failures = new LinkedBlockingQueue<Exception>();
    try (var session = new LanguageServerSession();
        var watcher =
            new ArtifactWatcher(site, path -> OptionalLong.empty(), () -> {}, failures::add)) {
      assertFalse(session.connected());
      watcher.onChange(paths -> changes.add(SwingUtilities.isEventDispatchThread()));
      assertEquals(Boolean.TRUE, changes.poll(5, TimeUnit.SECONDS));
      var plan = Files.createDirectories(site.resolve(".ae/plans/p-0000000000000000"));
      Files.writeString(plan.resolve("manifest.json"), "{}");
      new ApplyReceiptFixture("r-000000000001", "p-0000000000000000", "sandbox").save(site);
      assertEquals(Boolean.TRUE, changes.poll(5, TimeUnit.SECONDS));
      var snapshot = SiteArtifacts.read(site);
      assertEquals(1, snapshot.plans().size());
      assertTrue(snapshot.plans().getFirst().applied());
      assertEquals(1, snapshot.receipts().size());
      assertTrue(failures.isEmpty(), failures.toString());
    }
  }

  @Test
  void completionRequestsAreDebouncedAndSubscriptionsCanBeReleased() throws Exception {
    var calls = new AtomicInteger();
    var ready = new CountDownLatch(1);
    var watcher = new ArtifactWatcher(site, path -> OptionalLong.empty(), () -> {}, ignored -> {});
    try {
      var unsubscribe =
          watcher.onChange(paths -> {
            calls.incrementAndGet();
            ready.countDown();
          });
      assertTrue(ready.await(5, TimeUnit.SECONDS));
      unsubscribe.run();
      var completion = new CountDownLatch(1);
      var completionCalls = new AtomicInteger();
      var unsubscribeCompletion =
          watcher.onChange(paths -> {
            completionCalls.incrementAndGet();
            completion.countDown();
          });
      SwingUtilities.invokeAndWait(() -> {
        for (int i = 0; i < 20; i++) watcher.refresh();
      });
      assertTrue(completion.await(5, TimeUnit.SECONDS));
      assertEquals(1, completionCalls.get());
      assertEquals(1, calls.get());
      unsubscribeCompletion.run();
      var afterClose = new CountDownLatch(1);
      watcher.onChange(paths -> afterClose.countDown());
      watcher.refresh();
      watcher.close();
      assertFalse(afterClose.await(400, TimeUnit.MILLISECONDS));
    } finally {
      watcher.close();
    }
  }

  @Test
  void generatedWritesNeverRefreshTheUi() throws Exception {
    for (var directory : java.util.List.of(".ae/scene/tiles", ".ae/jobs", ".ae/studio"))
      Files.createDirectories(site.resolve(directory));
    var changes = new LinkedBlockingQueue<Boolean>();
    try (var watcher =
        new ArtifactWatcher(site, path -> OptionalLong.empty(), () -> {}, ignored -> {})) {
      watcher.onChange(paths -> changes.add(true));
      assertEquals(Boolean.TRUE, changes.poll(5, TimeUnit.SECONDS));
      Files.writeString(site.resolve(".ae/scene/tiles/new.json"), "{}");
      Files.writeString(site.resolve(".ae/jobs/new.json"), "{}");
      Files.writeString(site.resolve(".ae/studio/annotations.json"), "{}");
      assertTrue(changes.poll(400, TimeUnit.MILLISECONDS) == null);
    }
  }

  @Test
  void aBatchNamesTheFilesThatChangedAndARefreshNamesNone() throws Exception {
    var batches = new LinkedBlockingQueue<java.util.Optional<java.util.List<Path>>>();
    try (var watcher =
        new ArtifactWatcher(site, path -> OptionalLong.empty(), () -> {}, ignored -> {})) {
      watcher.onChange(paths -> batches.add(java.util.Optional.ofNullable(paths)));
      // Subscribing asks for a refresh, which knows of no path.
      assertEquals(java.util.Optional.empty(), batches.poll(5, TimeUnit.SECONDS));
      // Until the watch is registered a write goes unseen, so it is written until it is seen.
      var file = site.resolve("site.ae");
      java.util.List<Path> named = null;
      for (int attempt = 0; named == null && attempt < 20; attempt++) {
        Files.writeString(file, "site s {} // " + attempt + "\n");
        var batch = batches.poll(5, TimeUnit.SECONDS);
        if (batch != null && batch.isPresent() && !batch.get().isEmpty()) named = batch.get();
      }
      assertTrue(named != null && named.contains(file), String.valueOf(named));
      batches.clear();
      watcher.refresh();
      java.util.Optional<java.util.List<Path>> next;
      do {
        next = batches.poll(5, TimeUnit.SECONDS);
        assertTrue(next != null, "a refresh is announced");
      } while (next.isPresent());
    }
  }

  /// The wait for a quiet moment starts again with each event, so it is cut short once the first
  /// change has waited a second: a file written without pause is still told of. The clock and the
  /// wait are the test's own, so each event's wait is read exactly and nothing sleeps.
  @Test
  void aChangeIsToldOfWithinASecondHoweverManyFollowIt() {
    assertEquals(150, ArtifactWatcher.delay(0));
    assertEquals(150, ArtifactWatcher.delay(850));
    assertEquals(100, ArtifactWatcher.delay(900));
    assertEquals(0, ArtifactWatcher.delay(1000));
    assertEquals(0, ArtifactWatcher.delay(60_000));

    // The clock starts well away from zero, which the batches keep for "nothing is waiting".
    long start = 5_000_000_000L;
    var now = new java.util.concurrent.atomic.AtomicLong(start);
    var waits = new java.util.ArrayList<Integer>();
    var ended = new Runnable[1];
    var told = new java.util.ArrayList<java.util.Optional<java.util.List<Path>>>();
    var batches =
        new ArtifactWatcher.Batches(
            now::get,
            end -> {
              ended[0] = end;
              return new ArtifactWatcher.Debounce() {
                public void restart(int millis) {
                  waits.add(millis);
                }

                public void stop() {
                  waits.add(-1);
                }
              };
            },
            batch -> told.add(java.util.Optional.ofNullable(batch)));
    var file = site.resolve("site.ae");

    // An event every 40 ms never leaves 150 ms of quiet. Each starts the wait again, shorter
    // toward the end of the second.
    for (int millis = 0; millis < 1000; millis += 40) {
      now.set(start + millis * 1_000_000L);
      batches.changed(java.util.List.of(file));
    }
    var expected = new java.util.ArrayList<Integer>();
    for (int millis = 0; millis < 1000; millis += 40) expected.add(Math.min(150, 1000 - millis));
    assertEquals(expected, waits);
    assertEquals(40, waits.getLast());
    assertEquals(java.util.List.of(), told, "nothing is told of while the wait is started again");

    // The event a full second after the first is told of at once, and the wait is stopped and
    // not started with no length: a timer started again takes back the firing it had posted.
    waits.clear();
    now.set(start + 1_000_000_000L);
    batches.changed(java.util.List.of(file));
    assertEquals(java.util.List.of(-1), waits);
    assertEquals(1, told.size());
    assertEquals(26, told.getFirst().orElseThrow().size(), "every event's path is in the batch");

    // The next change is the first of a new batch and waits for quiet in full.
    waits.clear();
    now.set(start + 1_040_000_000L);
    batches.changed(java.util.List.of());
    assertEquals(java.util.List.of(150), waits);
    assertEquals(1, told.size());
    // Quiet came: the wait ends and tells of a change it cannot name.
    ended[0].run();
    assertEquals(2, told.size());
    assertEquals(java.util.Optional.empty(), told.getLast());
    // Long after, a change waits from its own arrival and not from the batch before it.
    waits.clear();
    now.set(start + 60_000_000_000L);
    batches.changed(java.util.List.of(file));
    assertEquals(java.util.List.of(150), waits);
  }

  /// The site watcher sends no path when folders changed and for its first registration. That is a
  /// change it cannot name, so the batch says the paths are not known and never that there are
  /// none.
  @Test
  void aChangeTheWatcherCannotNameIsToldAsUnknown() throws Exception {
    var batches = new LinkedBlockingQueue<java.util.Optional<java.util.List<Path>>>();
    try (var watcher =
        new ArtifactWatcher(site, path -> OptionalLong.empty(), () -> {}, ignored -> {})) {
      watcher.onChange(paths -> batches.add(java.util.Optional.ofNullable(paths)));
      assertEquals(java.util.Optional.empty(), batches.poll(5, TimeUnit.SECONDS));
      // A wrong spelling of the reserved data folder is such a change: the watcher names no path
      // for it. It is made until it is seen, since the watch may not be registered yet.
      // Each state is left long enough for a watch service that polls to see it.
      for (int n = 0; n < 6; n++) {
        if (n % 2 == 0) Files.createDirectory(site.resolve("Data"));
        else Files.delete(site.resolve("Data"));
        var batch = batches.poll(5, TimeUnit.SECONDS);
        if (batch == null) continue;
        assertTrue(
            batch.isEmpty() || !batch.get().isEmpty(),
            "a batch with no path would be read as nothing having changed");
        if (batch.isEmpty()) return;
      }
      org.junit.jupiter.api.Assertions.fail("no change of folders was told as unknown");
    }
  }

  /// Only a file the engine reads as a design file is a design change: none under a folder whose
  /// name starts with a dot, such as the agent runtime's `.claude`.
  @Test
  void aDotAeFileUnderADotFolderIsNoDesignChange() {
    assertTrue(SavedDocumentWrites.designFile(Path.of("site.ae")));
    assertTrue(SavedDocumentWrites.designFile(Path.of("plots/east.ae")));
    assertFalse(SavedDocumentWrites.designFile(Path.of(".claude/.cc-writes/platform.ae")));
    assertFalse(SavedDocumentWrites.designFile(Path.of("plots/.hidden/east.ae")));
    assertFalse(SavedDocumentWrites.designFile(Path.of(".ae/plans/p/x.ae")));
    assertFalse(SavedDocumentWrites.designFile(Path.of("data/notes.json")));
    assertTrue(SavedDocumentWrites.designFile(Path.of("data/kits/wall.aekit")));
    assertFalse(SavedDocumentWrites.designFile(Path.of(".ae/libraries/a/data/kits/wall.aekit")));
  }
}
