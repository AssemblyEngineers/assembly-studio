package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.studio.documents.StudioDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SavedDocumentWritesTest {
  @TempDir Path directory;

  @Test
  void aSaveConflictDoesNotClaimBytesWrittenBySomeoneElse() throws Exception {
    var site = directory.toRealPath();
    var grade = Files.writeString(site.resolve("grade.ae"), "# Original\n");
    var document = StudioDocument.openInSite(site, Path.of("grade.ae"));
    var writes = new SavedDocumentWrites();
    var changed = "# Changed\n";
    document.setText(changed);
    Files.writeString(grade, changed);

    try (var recording = writes.beginWrite(grade)) {
      if (document.trySave().isEmpty()) recording.saved(changed);
    }
    assertFalse(writes.isEcho(site, grade, false));
  }

  /// A file can change and change back between two polls, and another compile can read the middle
  /// version meanwhile. A change back to bytes the watcher saw earlier must still be forwarded.
  @Test
  void theWatcherOnlyConsultsTheRecordSoAChangeBackIsForwarded() throws Exception {
    var site = directory.toRealPath();
    var grade = Files.writeString(site.resolve("grade.ae"), "# First\n");
    var writes = new SavedDocumentWrites();

    assertFalse(SiteWatchTestSupport.isOwnWrite(writes, site, grade));
    Files.writeString(grade, "# Second\n");
    Files.writeString(grade, "# First\n");
    assertFalse(SiteWatchTestSupport.isOwnWrite(writes, site, grade));
  }

  @Test
  void aDeletionRetiresTheWriteEvenIfTheSameBytesAreBackWhenItArrives() throws Exception {
    var site = directory.toRealPath();
    var grade = Files.writeString(site.resolve("grade.ae"), "# Original\n");
    var document = StudioDocument.openInSite(site, Path.of("grade.ae"));
    var writes = new SavedDocumentWrites();
    var saved = "# Saved\n";
    document.setText(saved);

    try (var recording = writes.beginWrite(grade)) {
      assertTrue(document.trySave().isEmpty());
      recording.saved(saved);
    }
    assertTrue(writes.isEcho(site, grade, false));
    Files.delete(grade);
    Files.writeString(grade, saved);
    assertFalse(writes.isEcho(site, grade, true));
    assertFalse(writes.isEcho(site, grade, false));
  }
}
