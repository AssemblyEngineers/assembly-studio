package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.OptionalLong;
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
  void aSavedFileIsDatedBeforeAnythingThatFollows() {
    long after = System.nanoTime();

    assertTrue(writes.writtenAt(file).orElseThrow() - after <= 0);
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
