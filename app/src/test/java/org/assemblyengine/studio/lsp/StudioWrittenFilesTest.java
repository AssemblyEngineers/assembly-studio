package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.lsp.DocumentLifecycle.Buffer;
import org.assemblyengine.studio.lsp.LanguageServer.FileEvent;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Studio's report of the files it wrote always reaches the engine, and records the design sources
/// it wrote so the watcher drops its later report of the same bytes. Disk text equal to the open
/// buffer is no source edit.
class StudioWrittenFilesTest {
  @TempDir Path directory;

  private record Report(List<Map<String, Object>> changes, boolean sourceChanged) {}

  private final List<Report> reports = new ArrayList<>();
  private final Map<Path, Buffer> open = new HashMap<>();
  private boolean connectionCurrent = true;

  private SiteWatch watch(Path site, SavedDocumentWrites writes) {
    return new SiteWatch(
        site,
        null,
        writes,
        open::get,
        new SiteWatch.Changes() {
          @Override
          public boolean accepting(long epoch) {
            return epoch == 1;
          }

          @Override
          public boolean adopt(long epoch, Process process, Runnable install) {
            return false;
          }

          @Override
          public void fault(long epoch, Process process, @Nullable Exception failure) {}

          @Override
          public boolean report(
              List<Map<String, Object>> changes, boolean sourceChanged, long epoch) {
            if (!connectionCurrent) return false;
            reports.add(new Report(changes, sourceChanged));
            return true;
          }

          @Override
          public void rescan(long epoch) {}
        });
  }

  @Test
  void aWriteIsReportedAndTheWatchersLaterReportOfItIsKnown() throws Exception {
    var site = directory.toRealPath();
    var notes = Files.writeString(site.resolve("notes.ae"), "# after\n");
    var writes = new SavedDocumentWrites();

    watch(site, writes).written(List.of(Path.of("notes.ae")), 1);

    assertEquals(1, reports.size());
    assertTrue(reports.getFirst().sourceChanged(), "a closed design file is a source edit");
    assertEquals(
        Map.of("uri", notes.toUri().toString(), "type", FileEvent.CHANGED.wire),
        reports.getFirst().changes().getFirst());
    assertTrue(SiteWatchTestSupport.isOwnWrite(writes, site, notes), "the watcher drops it");
  }

  @Test
  void losingTheStoreDirectoryIsNotADesignEdit() throws Exception {
    var site = directory.toRealPath();
    var writes = new SavedDocumentWrites();
    watch(site, writes).written(List.of(Path.of(".ae")), 1);

    assertFalse(reports.getFirst().sourceChanged());
  }

  @Test
  void aKitStudioWroteIsRecordedAsADesignSource() throws Exception {
    var site = directory.toRealPath();
    var kits = Files.createDirectories(site.resolve("data").resolve("kits"));
    var kit = Files.writeString(kits.resolve("wall.aekit"), "# after\n");
    var writes = new SavedDocumentWrites();

    watch(site, writes).written(List.of(Path.of("data", "kits", "wall.aekit")), 1);

    assertTrue(reports.getFirst().sourceChanged(), "a kit is a source edit");
    assertTrue(SiteWatchTestSupport.isOwnWrite(writes, site, kit), "the watcher drops it");
  }

  @Test
  void aWriteTheWatcherSawFirstIsStillReported() throws Exception {
    var site = directory.toRealPath();
    var notes = Files.writeString(site.resolve("notes.ae"), "# after\n");
    var writes = new SavedDocumentWrites();
    assertFalse(SiteWatchTestSupport.isOwnWrite(writes, site, notes), "the watcher forwards it");

    watch(site, writes).written(List.of(Path.of("notes.ae")), 1);

    assertEquals(1, reports.size(), "Studio's report follows the tabs, whoever saw the bytes");
  }

  @Test
  void aWriteOfBytesAlreadyRecordedIsStillReported() throws Exception {
    var site = directory.toRealPath();
    var notes = Files.writeString(site.resolve("notes.ae"), "# after\n");
    var writes = new SavedDocumentWrites();
    writes.remember(notes, "# after\n");

    watch(site, writes).written(List.of(Path.of("notes.ae")), 1);

    assertEquals(1, reports.size());
  }

  @Test
  void aReportTheConnectionRefusedLeavesNoRecord() throws Exception {
    var site = directory.toRealPath();
    var notes = Files.writeString(site.resolve("notes.ae"), "# after\n");
    var writes = new SavedDocumentWrites();
    connectionCurrent = false;

    watch(site, writes).written(List.of(Path.of("notes.ae")), 1);

    assertFalse(
        SiteWatchTestSupport.isOwnWrite(writes, site, notes),
        "the watcher reports what the engine never heard");
  }

  @Test
  void aPathOtherThanADesignSourceIsReportedButNotRecorded() throws Exception {
    var site = directory.toRealPath();
    Files.createDirectory(site.resolve("solved"));
    var store = Files.writeString(site.resolve("solved").resolve("grade.json"), "{}\n");
    var lock = Files.writeString(site.resolve("ae.lock"), "lock\n");
    var writes = new SavedDocumentWrites();

    watch(site, writes).written(List.of(Path.of("solved", "grade.json"), Path.of("ae.lock")), 1);

    assertEquals(1, reports.size());
    assertEquals(2, reports.getFirst().changes().size());
    assertFalse(SiteWatchTestSupport.isOwnWrite(writes, site, store), "a store is not hashed");
    assertTrue(SiteWatchTestSupport.isOwnWrite(writes, site, lock), "ae.lock is a design source");
  }

  @Test
  void diskTextEqualToTheOpenBufferIsReportedButIsNoSourceEdit() throws Exception {
    var site = directory.toRealPath();
    Files.writeString(site.resolve("grade.ae"), "# same\n");
    open.put(Path.of("grade.ae"), new Buffer("# same\n", 1));

    watch(site, new SavedDocumentWrites()).written(List.of(Path.of("grade.ae")), 1);

    assertEquals(1, reports.size());
    assertFalse(reports.getFirst().sourceChanged());
  }

  @Test
  void aRemovedFileIsADeletionAndAFolderIsNotReported() throws Exception {
    var site = directory.toRealPath();
    Files.createDirectory(site.resolve("parts"));
    var writes = new SavedDocumentWrites();
    var watch = watch(site, writes);

    watch.written(List.of(Path.of("parts"), Path.of("gone.ae")), 1);

    assertEquals(1, reports.size());
    assertEquals(
        Map.of("uri", site.resolve("gone.ae").toUri().toString(), "type", FileEvent.DELETED.wire),
        reports.getFirst().changes().getFirst());
    assertEquals(1, reports.getFirst().changes().size());
    assertTrue(
        SiteWatchTestSupport.isOwnDeletion(writes, site, site.resolve("gone.ae")),
        "the watcher's deletion is known");
  }

  @Test
  void nothingIsRecordedForAConnectionThatTakesNoChanges() throws Exception {
    var site = directory.toRealPath();
    var notes = Files.writeString(site.resolve("notes.ae"), "# after\n");
    var writes = new SavedDocumentWrites();

    watch(site, writes).written(List.of(Path.of("notes.ae")), 2);

    assertTrue(reports.isEmpty());
    assertFalse(SiteWatchTestSupport.isOwnWrite(writes, site, notes), "the watcher reports it");
  }
}
