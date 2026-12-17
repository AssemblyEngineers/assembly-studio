package org.assemblyengine.studio.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DurableFilesTest {
  @TempDir Path folder;

  @Test
  void aReplacementForcesItsContentsThenRenamesThenForcesTheFolder() throws Exception {
    var target = folder.resolve("notes.txt");
    Files.writeString(target, "old\n");
    var temporary = folder.resolve("notes.tmp");
    Files.writeString(temporary, "new\n");

    var order =
        DiskOrder.record(() -> {
          DurableFiles.force(temporary);
          DurableFiles.replace(temporary, target);
        });

    assertEquals(List.of("forced new\n", "moved", "synced"), order.of(target));
    assertEquals("new\n", Files.readString(target));
  }

  @Test
  void aCreationRefusesAFileThatAppearedAndForcesNothingAfter() throws Exception {
    var target = folder.resolve("made.txt");
    var temporary = folder.resolve("made.tmp");
    Files.writeString(temporary, "mine\n");
    Files.writeString(target, "someone else's\n");

    var order =
        DiskOrder.record(() ->
            assertThrows(
                FileAlreadyExistsException.class, () -> DurableFiles.create(temporary, target)));

    assertEquals(List.of(), order.steps());
    assertEquals("someone else's\n", Files.readString(target));
  }

  @Test
  void anOrdinaryReplacementWhoseFolderCannotBeForcedStillReplaces() throws Exception {
    var target = folder.resolve("notes.txt");
    var temporary = folder.resolve("notes.tmp");
    Files.writeString(temporary, "new\n");

    DiskOrder.failingFolders(
        new IOException("Invalid argument"),
        () -> {
          DurableFiles.force(temporary);
          DurableFiles.replace(temporary, target);
        });

    assertEquals("new\n", Files.readString(target));
  }
}
