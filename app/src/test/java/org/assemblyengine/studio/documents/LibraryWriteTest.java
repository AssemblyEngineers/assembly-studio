package org.assemblyengine.studio.documents;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.studio.checkpoint.SiteFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The routes that write without a document being open: none reaches the library store.
class LibraryWriteTest {
  private static final Path STORE = Path.of(".ae/libraries/abc/data");

  @TempDir Path temporary;

  @Test
  void aLocalWriteNeitherCreatesNorDeletesInTheLibraryStore() throws Exception {
    var root = temporary.toRealPath();
    Files.createDirectories(root.resolve(STORE));
    var held = STORE.resolve("held.ae");
    Files.writeString(root.resolve(held), "# held\n");
    var changed = new EditTransaction.DiskWrites();
    var added = STORE.resolve("added.ae");

    var create =
        assertThrows(
            IOException.class,
            () -> new LocalDocumentWrite(root, added).write(null, "# new\n", changed));
    var delete =
        assertThrows(
            IOException.class,
            () -> new LocalDocumentWrite(root, held).write("# held\n", null, changed));

    var reason =
        "This file is in the site’s folder of locked libraries, so Studio opens it read-only.";
    assertEquals(reason, create.getMessage());
    assertEquals(reason, delete.getMessage());
    assertFalse(Files.exists(root.resolve(added)));
    assertEquals("# held\n", Files.readString(root.resolve(held)));
  }

  @Test
  void aCheckpointStoreCannotBeTheLibraryStore() {
    assertThrows(
        IllegalArgumentException.class, () -> SiteFiles.checkpointStorePath(".ae/libraries"));
    assertThrows(
        IllegalArgumentException.class, () -> SiteFiles.checkpointStorePath(".ae/Libraries/abc"));
  }
}
