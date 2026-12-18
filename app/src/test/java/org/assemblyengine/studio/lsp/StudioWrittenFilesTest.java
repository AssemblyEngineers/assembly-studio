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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Studio's report of the files it wrote passes the rules a watched change does: a version the
/// engine already knows is not sent again, whoever saw it first, and disk text equal to the open
/// buffer is no source edit.
class StudioWrittenFilesTest {
  @TempDir Path directory;

  private record Report(List<Map<String, Object>> changes, boolean sourceChanged) {}

  private final List<Report> reports = new ArrayList<>();
  private final Map<Path, Buffer> open = new HashMap<>();

  private SiteWatch watch(Path site, SavedDocumentWrites writes) {
    return new SiteWatch(
        site,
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
          public void fault(long epoch, Process process, boolean overflow) {}

          @Override
          public boolean report(
              List<Map<String, Object>> changes, boolean sourceChanged, long epoch) {
            reports.add(new Report(changes, sourceChanged));
            return true;
          }

          @Override
          public void rescan(long epoch) {}
        });
  }

  @Test
  void aWriteIsReportedOnceAndItsLaterWatchedReportIsKnown() throws Exception {
    var site = directory.toRealPath();
    var notes = Files.writeString(site.resolve("notes.ae"), "# after\n");
    var writes = new SavedDocumentWrites();
    var watch = watch(site, writes);

    watch.written(List.of(Path.of("notes.ae")), 1);
    watch.written(List.of(Path.of("notes.ae")), 1);

    assertEquals(1, reports.size(), "the same bytes are reported once");
    assertTrue(reports.getFirst().sourceChanged(), "a closed design file is a source edit");
    assertEquals(
        Map.of("uri", notes.toUri().toString(), "type", FileEvent.CHANGED.wire),
        reports.getFirst().changes().getFirst());
    assertTrue(writes.known(site, notes, false), "the watcher drops its later report");
  }

  @Test
  void aWriteTheWatcherReportedFirstIsNotReportedAgain() throws Exception {
    var site = directory.toRealPath();
    var notes = Files.writeString(site.resolve("notes.ae"), "# after\n");
    var writes = new SavedDocumentWrites();
    assertFalse(writes.known(site, notes, false), "the watcher reports the bytes it sees first");

    watch(site, writes).written(List.of(Path.of("notes.ae")), 1);

    assertTrue(reports.isEmpty());
  }

  @Test
  void anOpenDocumentsSaveIsNotReportedAgain() throws Exception {
    var site = directory.toRealPath();
    var grade = site.resolve("grade.ae");
    var writes = new SavedDocumentWrites();
    try (var recording = writes.beginWrite(grade)) {
      Files.writeString(grade, "# saved\n");
      recording.saved("# saved\n");
    }

    watch(site, writes).written(List.of(Path.of("grade.ae")), 1);

    assertTrue(reports.isEmpty());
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
        writes.known(site, site.resolve("gone.ae"), true), "the watcher's deletion is known");
  }

  @Test
  void nothingIsRecordedForAConnectionThatTakesNoChanges() throws Exception {
    var site = directory.toRealPath();
    var notes = Files.writeString(site.resolve("notes.ae"), "# after\n");
    var writes = new SavedDocumentWrites();

    watch(site, writes).written(List.of(Path.of("notes.ae")), 2);

    assertTrue(reports.isEmpty());
    assertFalse(writes.known(site, notes, false), "the watcher still reports it");
  }
}
