package org.assemblyengine.studio.documents;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.contracts.SiteFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Design files Studio writes through a temporary file get the mode of a plain new file, or keep
/// the mode of the file they replace, never the owner-only mode of `Files.createTempFile`.
class DesignFilesTest {
  @TempDir Path directory;
  private Path site;
  private Set<PosixFilePermission> usual;

  @BeforeEach
  void probe() throws IOException {
    site = directory.toRealPath();
    assumeTrue(site.getFileSystem().supportedFileAttributeViews().contains("posix"));
    var probe = Files.createFile(site.resolve("probe"));
    usual = Files.getPosixFilePermissions(probe);
    Files.delete(probe);
  }

  @Test
  void aNewFileGetsThePlainModeAndAReplacedFileKeepsItsOwn() throws IOException {
    var created = site.resolve("pad.ae");
    var temporary = DesignFiles.temporaryBeside(created, ".studio-");
    Files.writeString(temporary, "earthwork pad {}\n");
    DesignFiles.keepMode(temporary, created);
    assertEquals(usual, Files.getPosixFilePermissions(temporary));

    var kept = PosixFilePermissions.fromString("rw-rw-r--");
    var replaced = Files.writeString(site.resolve("grade.ae"), "before\n");
    Files.setPosixFilePermissions(replaced, kept);
    var another = DesignFiles.temporaryBeside(replaced, ".studio-");
    Files.writeString(another, "after\n");
    DesignFiles.keepMode(another, replaced);
    assertEquals(kept, Files.getPosixFilePermissions(another));
  }

  @Test
  void savingADocumentWhoseFileWasDeletedWritesItWithThePlainMode() throws IOException {
    var file = Files.writeString(site.resolve("pad.ae"), "before\n");
    var document = StudioDocument.openInSite(site, Path.of("pad.ae"));
    Files.delete(file);
    document.setText("after\n");
    var conflict = document.trySave().orElseThrow();
    assertEquals(java.util.Optional.empty(), document.tryOverwrite(conflict));
    assertEquals("after\n", Files.readString(file));
    assertEquals(usual, Files.getPosixFilePermissions(file));
  }

  @Test
  void theSiteFileIsCreatedWithThePlainModeAndKeepsItsModeWhenReplaced() throws IOException {
    var file = site.resolve("site.ae");
    SiteFile.replace(file, "site gate {\n  language = 1\n}\n");
    assertEquals(usual, Files.getPosixFilePermissions(file));
    var kept = PosixFilePermissions.fromString("rw-rw-r--");
    Files.setPosixFilePermissions(file, kept);
    SiteFile.replace(file, "site gate {\n  language = 2\n}\n");
    assertEquals(kept, Files.getPosixFilePermissions(file));
  }
}
