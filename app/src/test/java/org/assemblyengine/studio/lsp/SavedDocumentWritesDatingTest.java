package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A write of Studio's is dated only while the file is still as Studio left it, so that a late
/// notice of it, and of nothing else, can be told from a change.
class SavedDocumentWritesDatingTest {
  @TempDir Path site;

  private final SavedDocumentWrites writes = new SavedDocumentWrites();
  private Path file;

  @BeforeEach
  void save() throws Exception {
    file = site.resolve("extra.ae");
    try (var recording = writes.beginWrite(file)) {
      Files.writeString(file, "# saved\n");
      recording.saved("# saved\n");
    }
  }

  @Test
  void theStoreNameIsNotADesignButADotFileWithAStemIs() throws Exception {
    for (var name : List.of(".ae", ".ae-world", "bay/.ae", ".ae/draft.ae", ".ae-world/draft.ae"))
      assertFalse(SavedDocumentWrites.designFile(Path.of(name)), name);

    var draft = Files.writeString(site.resolve(".draft.ae"), "# draft\n");
    var kit =
        Files.writeString(Files.createDirectory(site.resolve("data")).resolve(".aekit"), "# kit\n");
    writes.dateDesigns(site);

    assertTrue(writes.writtenAt(draft).isPresent());
    assertTrue(writes.writtenAt(kit).isPresent());
  }

  @Test
  void aSavedFileIsDatedBeforeAnythingThatFollows() {
    long after = System.nanoTime();

    assertTrue(writes.writtenAt(file).orElseThrow() - after <= 0);
  }

  @Test
  void aWriteTheEngineReportsIsDated() throws Exception {
    var changed = site.resolve("east.ae");
    Files.writeString(changed, "# the engine's edit\n");

    writes.recordWritten(site, changed);
    long after = System.nanoTime();

    assertTrue(writes.writtenAt(changed).orElseThrow() - after <= 0);
  }

  @Test
  void aRunDatesEveryDesignFileAndKitOutsideDotFolders() throws Exception {
    var saved = writes.writtenAt(file);
    var kit = Files.createDirectories(site.resolve("data/kits")).resolve("wall.aekit");
    var hidden = Files.createDirectories(site.resolve(".claude")).resolve("draft.ae");
    var notes = site.resolve("notes.json");
    for (var other : new Path[] {kit, hidden, notes}) Files.writeString(other, "# outside\n");

    writes.dateDesigns(site);
    long after = System.nanoTime();

    assertTrue(writes.writtenAt(kit).orElseThrow() - after <= 0);
    assertEquals(OptionalLong.empty(), writes.writtenAt(hidden));
    assertEquals(OptionalLong.empty(), writes.writtenAt(notes));
    assertEquals(saved, writes.writtenAt(file));
  }

  @Test
  void aFolderThatCannotBeReadGetsNoDateAndTheRestStillDo() throws Exception {
    var closed = Files.createDirectories(site.resolve("closed"));
    Files.writeString(closed.resolve("in.ae"), "# outside\n");
    var others = Files.createDirectories(site.resolve("plots")).resolve("east.ae");
    Files.writeString(others, "# outside\n");
    var permissions = Files.getPosixFilePermissions(closed);
    Files.setPosixFilePermissions(closed, Set.of());
    try {
      writes.dateDesigns(site);
    } finally {
      Files.setPosixFilePermissions(closed, permissions);
    }

    assertTrue(writes.writtenAt(others).isPresent());
    assertEquals(OptionalLong.empty(), writes.writtenAt(closed.resolve("in.ae")));
  }

  @Test
  void aSecondReportOfOneWriteKeepsTheEarlierTime() {
    var first = writes.writtenAt(file);

    writes.recordWritten(site, file);

    assertEquals(first, writes.writtenAt(file));
  }

  @Test
  void aChangeAndAChangeBackEndTheDate() throws Exception {
    var time = Files.getLastModifiedTime(file);
    // Where the clock of the file system ticks coarsely, a write in the same tick looks the same.
    Thread.sleep(20);

    Files.writeString(file, "# other\n");
    Files.writeString(file, "# saved\n");
    Files.setLastModifiedTime(file, time);

    assertEquals(OptionalLong.empty(), writes.writtenAt(file));
  }

  @Test
  void aRemovedFileHasNoDate() throws Exception {
    Files.delete(file);

    assertEquals(OptionalLong.empty(), writes.writtenAt(file));
  }

  // A run dates a removal too, and the watcher's late notice of it then counts as old.
  @Test
  void aRemovalIsDatedWhileItsFolderStandsAsItDid() throws Exception {
    writes.reading(writes.dateDesigns(site));
    Files.delete(file);

    assertEquals(List.of(file), writes.untold(writes.dateDesigns(site)));
    assertTrue(writes.writtenAt(file).isPresent());

    // Where the clock of the file system ticks coarsely, a change in the same tick looks the same.
    Thread.sleep(20);
    Files.writeString(file, "# saved\n");
    Files.delete(file);

    assertEquals(OptionalLong.empty(), writes.writtenAt(file));
  }

  @Test
  void aFileStudioDidNotWriteHasNoDate() throws Exception {
    var other = Files.writeString(site.resolve("other.ae"), "# other\n");

    assertEquals(OptionalLong.empty(), writes.writtenAt(other));
  }

  // The link stays as it was while the file behind it changes.
  @Test
  void aLinkHasNoDate() throws Exception {
    var link = Files.createSymbolicLink(site.resolve("link.ae"), file);

    writes.recordWritten(site, link);

    assertEquals(OptionalLong.empty(), writes.writtenAt(link));
  }

  // A watcher that hears of a write at once can ask before it is dated.
  @Test
  void aNoticeDuringASaveWaitsForTheDate() throws Exception {
    var asked = new CompletableFuture<OptionalLong>();
    try (var recording = writes.beginWrite(file)) {
      Files.writeString(file, "# again\n");
      var asking = Thread.ofPlatform().start(() -> asked.complete(writes.writtenAt(file)));
      asking.join(Duration.ofMillis(200));
      recording.saved("# again\n");
    }
    assertTrue(asked.get(5, TimeUnit.SECONDS).isPresent());
  }
}
