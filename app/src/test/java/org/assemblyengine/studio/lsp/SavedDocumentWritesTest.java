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
