package org.assemblyengine.studio.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SiteFolderIdentityTest {
  @TempDir Path temp;

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void createsOrAdoptsAnIdentifiableDirectoryThatSurvivesContentChanges(boolean adopted)
      throws Exception {
    var folder = temp.resolve("harbor");
    if (adopted) Files.createDirectory(folder);
    var made = SiteFile.make(folder, SiteFile.starter("harbor"), () -> {});
    try (var identity = made.identity()) {
      if (OS.WINDOWS.isCurrentOs()) assertInstanceOf(WindowsDirectoryWatch.class, identity.key());
      assertEquals(!adopted, made.made());
      assertTrue(identity.matches(folder));
      Files.writeString(folder.resolve(SiteFile.NAME), "changed after creation");
      assertTrue(identity.matches(folder));

      var original = Files.move(folder, temp.resolve("original"));
      Files.createDirectory(folder);
      Files.copy(original.resolve(SiteFile.NAME), folder.resolve(SiteFile.NAME));
      assertFalse(identity.matches(folder));
      assertFalse(identity.matches(original), "the identity is also bound to the reviewed path");
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aVolumeWithoutDirectoryIdentityLeavesTheFolderWithoutASiteFile(boolean adopted)
      throws Exception {
    try (var archive =
        FileSystems.newFileSystem(temp.resolve("sites.zip"), Map.of("create", "true"))) {
      var folder = archive.getPath("/harbor");
      if (adopted) Files.createDirectory(folder);
      var adjacent = Files.writeString(archive.getPath("/notes.txt"), "keep this");
      assertThrows(
          SiteFile.UnverifiableFolderException.class,
          () -> SiteFile.make(folder, SiteFile.starter("harbor"), () -> {}));
      try (var entries = Files.list(folder)) {
        assertTrue(entries.findAny().isEmpty());
      }
      assertEquals("keep this", Files.readString(adjacent));
    }
  }

  @Test
  void publishingACompleteFileKeepsANameTakenAfterStaging() throws Exception {
    var folder = temp.resolve("harbor");
    var site = folder.resolve(SiteFile.NAME);
    var text = SiteFile.starter("harbor");
    var made = SiteFile.make(folder, text, () -> {});
    try (var identity = made.identity()) {
      Files.delete(site);
      var prepared = Files.writeString(DesignFiles.temporaryBeside(site, ".site-"), text);
      Files.writeString(site, "another file took the name");

      assertThrows(
          FileAlreadyExistsException.class, () -> SiteFile.publishNewSiteFile(prepared, identity));
      assertEquals("another file took the name", Files.readString(site));

      Files.delete(site);
      SiteFile.publishNewSiteFile(prepared, identity);
      assertTrue(Files.isSameFile(prepared, site), "the complete file was published in one step");
      Files.delete(prepared);
      assertEquals(text, Files.readString(site));
    }
  }
}
