package org.assemblyengine.studio.documents;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.studio.contracts.DiskOrder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class StudioDocumentTest {
  @TempDir Path directory;

  @Test
  void missingFileReportsRecoveryGuidanceAndCanBeOpenedAfterRestore() throws IOException {
    Path file = directory.resolve("missing.ae");
    String guidance =
        "The file no longer exists. Restore it or refresh the site files, then try again.";

    var openError = assertThrows(IOException.class, () -> StudioDocument.open(file));
    assertEquals(guidance, openError.getMessage());
    assertInstanceOf(java.nio.file.NoSuchFileException.class, openError.getCause());
    Files.writeString(file, "restored");
    assertEquals("restored", StudioDocument.open(file).text());

    Files.delete(file);
    var siteError =
        assertThrows(
            IOException.class, () -> StudioDocument.openInSite(directory, Path.of("missing.ae")));
    assertEquals(guidance, siteError.getMessage());
    assertInstanceOf(java.nio.file.NoSuchFileException.class, siteError.getCause());
    Files.writeString(file, "restored in site");
    assertEquals(
        "restored in site", StudioDocument.openInSite(directory, Path.of("missing.ae")).text());
  }

  @Test
  void aFolderThatIsGoneIsMadeAgainOnlyWhenOverwritingIsAgreed() throws IOException {
    var site = directory.toRealPath();
    var kit = site.resolve("data/kits/halls/wall.aekit");
    Files.createDirectories(kit.getParent());
    Files.writeString(kit, "as read");
    var document = StudioDocument.openInSite(site, site.relativize(kit));
    document.setText("painted");
    Files.delete(kit);
    Files.delete(kit.getParent());
    Files.delete(kit.getParent().getParent());

    var conflict = document.trySaveRemakingFolder().orElseThrow();

    assertFalse(Files.exists(site.resolve("data/kits")), "asking makes no folder");
    assertEquals(Optional.empty(), document.tryOverwriteRemakingFolder(conflict));
    assertEquals("painted", Files.readString(kit));
  }

  /// A folder is never made through a link, wherever on the way to the file it is.
  @ParameterizedTest
  @ValueSource(strings = {"data", "data/kits"})
  void noFolderIsMadeThroughALinkThatLeavesTheSite(String linked) throws IOException {
    var site = Files.createDirectory(directory.resolve("site")).toRealPath();
    var outside = Files.createDirectory(directory.resolve("outside"));
    var kit = site.resolve("data/kits/halls/wall.aekit");
    Files.createDirectories(kit.getParent());
    Files.writeString(kit, "as read");
    var document = StudioDocument.openInSite(site, site.relativize(kit));
    document.setText("painted");
    Files.delete(kit);
    for (var folder = kit.getParent(); ; folder = folder.getParent()) {
      Files.delete(folder);
      if (folder.equals(site.resolve(linked))) break;
    }
    Files.createSymbolicLink(site.resolve(linked), outside);

    assertThrows(IOException.class, document::trySaveRemakingFolder);

    try (var left = Files.list(outside)) {
      assertEquals(List.of(), left.toList());
    }
  }

  @Test
  void invalidUtf8ReportsGuidanceOnOpenAndReloadWithoutChangingBytesOrBuffer() throws IOException {
    Path file = directory.resolve("bad.ae");
    byte[] invalid = {(byte) 0xc3, 0x28};
    Files.write(file, invalid);
    var openError = assertThrows(IOException.class, () -> StudioDocument.open(file));
    assertEquals(
        "The file is not valid UTF-8. Use valid UTF-8 and try again.", openError.getMessage());
    assertInstanceOf(CharacterCodingException.class, openError.getCause());
    var siteError =
        assertThrows(
            IOException.class, () -> StudioDocument.openInSite(directory, Path.of("bad.ae")));
    assertEquals(openError.getMessage(), siteError.getMessage());
    assertArrayEquals(invalid, Files.readAllBytes(file));

    Files.writeString(file, "original");
    var document = StudioDocument.open(file);
    document.setText("my edit");
    Files.write(file, invalid);
    var reloadError = assertThrows(IOException.class, document::discardAndReload);
    assertEquals(openError.getMessage(), reloadError.getMessage());
    assertInstanceOf(CharacterCodingException.class, reloadError.getCause());
    assertEquals("my edit", document.text());
    assertTrue(document.dirty());
    assertArrayEquals(invalid, Files.readAllBytes(file));
    assertEquals(StudioDocument.SaveResult.CONFLICT, document.save());
  }

  @Test
  void savesUtf8AndTracksBufferAgainstSavedText() throws IOException {
    Path file = directory.resolve("design.yaml");
    Files.writeString(file, "original");
    var document = StudioDocument.open(file);
    document.setText("café\n");
    assertTrue(document.dirty());
    assertEquals(StudioDocument.SaveResult.SAVED, document.save());
    assertEquals("café\n", Files.readString(file));
    assertFalse(document.dirty());
    document.setText("other");
    document.setText("café\n");
    assertFalse(document.dirty());
  }

  @Test
  void savePreservesPosixPermissions() throws IOException {
    Path file = directory.resolve("design.yaml");
    Files.writeString(file, "original");
    var permissions = Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
    Files.setPosixFilePermissions(file, permissions);
    var document = StudioDocument.open(file);
    document.setText("edit");
    assertEquals(StudioDocument.SaveResult.SAVED, document.save());
    assertEquals(permissions, Files.getPosixFilePermissions(file));
  }

  @Test
  void externalChangeOrDeletionRequiresExplicitOverwrite() throws IOException {
    Path file = directory.resolve("design.yaml");
    Files.writeString(file, "original");
    var document = StudioDocument.open(file);
    document.setText("my edit");
    Files.writeString(file, "external");
    assertEquals(StudioDocument.SaveResult.CONFLICT, document.save());
    assertEquals("external", Files.readString(file));
    assertEquals("my edit", document.text());
    assertTrue(document.dirty());
    assertNoSaveTemporaryFiles();
    Files.delete(file);
    assertEquals(StudioDocument.SaveResult.CONFLICT, document.save());
    assertNoSaveTemporaryFiles();
    var conflict = document.trySave().orElseThrow();
    assertTrue(document.tryOverwrite(conflict).isEmpty());
    assertEquals("my edit", Files.readString(file));
    assertFalse(document.dirty());
  }

  @Test
  void approvedOverwriteKeepsTheModeOfTheVersionItReplaces() throws IOException {
    Path relative = Path.of("site.ae");
    Path file = Files.writeString(directory.resolve(relative), "original");
    var document = StudioDocument.openInSite(directory, relative);
    document.setText("my edit");
    Files.write(file, new byte[] {(byte) 0xff});
    var permissions = Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
    Files.setPosixFilePermissions(file, permissions);
    var conflict = document.trySave().orElseThrow();

    assertTrue(document.tryOverwrite(conflict).isEmpty());

    assertEquals("my edit", Files.readString(file));
    assertEquals(permissions, Files.getPosixFilePermissions(file));
    assertFalse(document.dirty());
    assertNoSaveTemporaryFiles();
  }

  @Test
  void absenceAndAnEmptyFileRequireDifferentOverwriteDecisions() throws IOException {
    Path relative = Path.of("site.ae");
    Path file = Files.writeString(directory.resolve(relative), "original");
    var document = StudioDocument.openInSite(directory, relative);
    document.setText("my edit");
    Files.delete(file);
    var absent = document.trySave().orElseThrow();

    Files.createFile(file);
    var empty = document.tryOverwrite(absent).orElseThrow();
    assertEquals(0, Files.size(file));
    assertTrue(document.dirty());
    assertNoSaveTemporaryFiles();

    Files.delete(file);
    var deleted = document.tryOverwrite(empty).orElseThrow();
    assertTrue(Files.notExists(file));
    assertTrue(document.dirty());

    assertTrue(document.tryOverwrite(deleted).isEmpty());
    assertEquals("my edit", Files.readString(file));
    assertFalse(document.dirty());
  }

  @ParameterizedTest(name = "Dangling symlink is preserved (site document = {0})")
  @ValueSource(booleans = {true, false})
  void approvedDeletionCannotBeUsedToReplaceADanglingSymlink(boolean inSite) throws IOException {
    Path relative = Path.of("site.ae");
    Path file = Files.writeString(directory.resolve(relative), "original");
    var document =
        inSite ? StudioDocument.openInSite(directory, relative) : StudioDocument.open(file);
    document.setText("my edit");
    Files.delete(file);
    var conflict = document.trySave().orElseThrow();

    Path missing = directory.resolve("missing.ae");
    Files.createSymbolicLink(file, missing);

    assertThrows(IOException.class, () -> document.tryOverwrite(conflict));
    assertEquals(missing, Files.readSymbolicLink(file));
    assertTrue(Files.notExists(missing));
    assertTrue(document.dirty());
    assertNoSaveTemporaryFiles();
  }

  @Test
  void overwriteDecisionBelongsToTheDocumentThatReportedIt() throws IOException {
    Path file = Files.writeString(directory.resolve("site.ae"), "original");
    var document = StudioDocument.open(file);
    Files.writeString(file, "external version");
    var conflict = document.trySave().orElseThrow();
    var another = StudioDocument.open(file);
    another.setText("my edit");

    assertThrows(IllegalArgumentException.class, () -> another.tryOverwrite(conflict));
    assertEquals("external version", Files.readString(file));
    assertTrue(another.dirty());
  }

  private void assertNoSaveTemporaryFiles() throws IOException {
    try (var children = Files.list(directory)) {
      assertFalse(children.anyMatch(path -> path.getFileName().toString().startsWith(".studio-")));
    }
  }

  @Test
  void reloadRequiresDiscardAndFailedReloadKeepsBuffer() throws IOException {
    Path file = directory.resolve("design.yaml");
    Files.writeString(file, "original");
    var document = StudioDocument.open(file);
    document.setText("my edit");
    Files.writeString(file, "external");
    assertEquals(StudioDocument.ReloadResult.DIRTY, document.reload());
    assertEquals("my edit", document.text());
    Files.write(file, new byte[] {(byte) 0xff});
    assertThrows(IOException.class, document::discardAndReload);
    assertEquals("my edit", document.text());
    assertTrue(document.dirty());
    Files.writeString(file, "external");
    document.discardAndReload();
    assertEquals("external", document.text());
    assertFalse(document.dirty());
  }

  @Test
  void stagedReloadChangesNothingUntilPublished() throws IOException {
    Path file = directory.resolve("design.yaml");
    Files.writeString(file, "original");
    var document = StudioDocument.open(file);
    document.setText("edit");
    Files.writeString(file, "external");
    var staged = document.readReload();
    assertEquals("edit", document.text());
    assertTrue(document.dirty());
    assertEquals(StudioDocument.SaveResult.CONFLICT, document.save());
    document.publishReload(staged);
    assertEquals("external", document.text());
    assertFalse(document.dirty());
    document.setText("after reload");
    assertEquals(StudioDocument.SaveResult.SAVED, document.save());
  }

  @Test
  void conditionalAdoptionPreservesChangedAndDirtyDocuments() throws IOException {
    Path file = directory.resolve("adopt.yaml");
    Files.writeString(file, "original");
    var document = StudioDocument.open(file);
    var clean = document.adoptionBaseline();
    Files.writeString(file, "formatted");
    var staged = document.readReload();
    document.setText("new edit");
    assertFalse(document.adoptReload(clean, staged));
    assertEquals("new edit", document.text());
    assertEquals(StudioDocument.SaveResult.CONFLICT, document.save());
    var dirty = document.adoptionBaseline();
    assertFalse(document.adoptReload(dirty, staged));
    document.setText("original");
    assertTrue(document.adoptReload(clean, staged));
    assertEquals("formatted", document.text());
    assertFalse(document.dirty());
  }

  @Test
  void conditionalAdoptionRejectsChangedBaselineAndForeignSnapshots() throws IOException {
    Path first = directory.resolve("first-adopt.yaml");
    Path second = directory.resolve("second-adopt.yaml");
    Files.writeString(first, "original");
    Files.writeString(second, "other");
    var document = StudioDocument.open(first);
    var other = StudioDocument.open(second);
    var expected = document.adoptionBaseline();
    Files.writeString(first, "formatted");
    var staged = document.readReload();
    assertThrows(IllegalArgumentException.class, () -> other.adoptReload(expected, staged));
    document.setText("saved update");
    var conflict = document.trySave().orElseThrow();
    assertTrue(document.tryOverwrite(conflict).isEmpty());
    assertFalse(document.adoptReload(expected, staged));
    assertEquals("saved update", document.text());
    assertFalse(document.dirty());
    assertEquals("saved update", Files.readString(first));
  }

  @Test
  void failedStagedReloadKeepsBufferAndBaseline() throws IOException {
    Path file = directory.resolve("design.yaml");
    Files.writeString(file, "original");
    var document = StudioDocument.open(file);
    document.setText("edit");
    Files.write(file, new byte[] {(byte) 0xff});
    assertThrows(IOException.class, document::readReload);
    assertEquals("edit", document.text());
    assertTrue(document.dirty());
    assertEquals(StudioDocument.SaveResult.CONFLICT, document.save());
    Files.delete(file);
    assertThrows(IOException.class, document::readReload);
    assertEquals("edit", document.text());
    assertEquals(StudioDocument.SaveResult.CONFLICT, document.save());
  }

  @Test
  void stagedReloadCannotBePublishedToAnotherDocument() throws IOException {
    Path first = directory.resolve("first.yaml");
    Path second = directory.resolve("second.yaml");
    Files.writeString(first, "first");
    Files.writeString(second, "second");
    var source = StudioDocument.open(first);
    var target = StudioDocument.open(second);
    Files.writeString(first, "replacement");
    var staged = source.readReload();
    target.setText("edit");
    assertThrows(IllegalArgumentException.class, () -> target.publishReload(staged));
    assertEquals("edit", target.text());
    assertEquals(StudioDocument.SaveResult.SAVED, target.save());
    assertEquals("edit", Files.readString(second));
  }

  @Test
  void replacedParentSymlinkCannotRedirectSaveOrReload() throws IOException {
    Path site = Files.createDirectory(directory.resolve("site"));
    Path parent = Files.createDirectory(site.resolve("designs"));
    Path file = parent.resolve("site.ae");
    Files.writeString(file, "original");
    Path outside = Files.createDirectory(directory.resolve("outside"));
    Path outsideFile = outside.resolve("site.ae");
    Files.writeString(outsideFile, "original");
    var document = StudioDocument.openInSite(site, Path.of("designs/site.ae"));
    document.setText("my edit");
    Files.writeString(parent.resolve("site.ae"), "another edit");
    var conflict = document.trySave().orElseThrow();
    Files.move(parent, site.resolve("old-designs"));
    Files.createSymbolicLink(parent, outside);
    assertThrows(IOException.class, document::save);
    assertThrows(IOException.class, () -> document.tryOverwrite(conflict));
    assertThrows(IOException.class, document::discardAndReload);
    assertEquals("original", Files.readString(outsideFile));
    assertEquals("my edit", document.text());
    assertTrue(document.dirty());
  }

  @Test
  void aDesignFileThatIsNoLongerAPlainFileFailsTheSaveInsteadOfConflicting() throws IOException {
    Path site = Files.createDirectory(directory.resolve("site"));
    Path file = site.resolve("site.ae");
    Files.writeString(file, "original");
    Path elsewhere = directory.resolve("elsewhere.ae");
    Files.writeString(elsewhere, "elsewhere");
    var document = StudioDocument.openInSite(site, Path.of("site.ae"));
    document.setText("my edit");

    Files.delete(file);
    Files.createDirectory(file);
    assertThrows(StudioDocument.SiteFileFailure.class, document::save);
    Files.delete(file);
    Files.createSymbolicLink(file, elsewhere);
    assertThrows(IOException.class, document::save);
    assertEquals("elsewhere", Files.readString(elsewhere));
    assertTrue(Files.isSymbolicLink(file));
    assertTrue(document.dirty());

    Files.delete(file);
    assertEquals(StudioDocument.SaveResult.CONFLICT, document.save(), "a deleted file conflicts");
    Files.writeString(file, "someone else");
    assertEquals(StudioDocument.SaveResult.CONFLICT, document.save(), "other bytes conflict");
    assertEquals("someone else", Files.readString(file));
  }

  @Test
  void failedSaveKeepsBufferAndDirtyState() throws IOException {
    Path file = directory.resolve("design.yaml");
    Files.writeString(file, "original");
    var document = StudioDocument.open(file);
    document.setText("my edit");
    Files.delete(file);
    var conflict = document.trySave().orElseThrow();
    Files.delete(directory);
    assertThrows(IOException.class, () -> document.tryOverwrite(conflict));
    assertEquals("my edit", document.text());
    assertTrue(document.dirty());

    Files.createDirectory(directory);
    Files.writeString(file, "external");
    assertEquals(StudioDocument.SaveResult.CONFLICT, document.save());
    assertEquals("my edit", document.text());
    assertTrue(document.dirty());

    Files.writeString(file, "original");
    assertEquals(StudioDocument.SaveResult.SAVED, document.save());
    assertEquals("my edit", Files.readString(file));
    assertFalse(document.dirty());
  }

  @Test
  void aSaveForcesItsBytesBeforeTheRenameAndTheFolderAfter() throws Exception {
    Path file = directory.resolve("plot.ae");
    Files.writeString(file, "before\n");
    var document = StudioDocument.open(file);
    document.setText("after\n");

    var order = DiskOrder.record(document::save);

    assertEquals(List.of("forced after\n", "moved", "synced"), order.of(file));
    assertEquals("after\n", Files.readString(file));
  }

  /// The contents are on disk and the file is in place, so a folder that cannot be forced after the
  /// rename does not make the save a failure or the next save a conflict.
  @Test
  void aSaveWhoseFolderCannotBeForcedIsStillASave() throws Exception {
    Path file = directory.resolve("plot.ae");
    Files.writeString(file, "before\n");
    var document = StudioDocument.open(file);
    document.setText("after\n");
    var result = new java.util.concurrent.atomic.AtomicReference<StudioDocument.SaveResult>();

    DiskOrder.failingFolders(
        new IOException("Invalid argument"), () -> result.set(document.save()));

    assertEquals(StudioDocument.SaveResult.SAVED, result.get());
    assertEquals("after\n", Files.readString(file));
    assertFalse(document.dirty());
    document.setText("again\n");
    assertEquals(StudioDocument.SaveResult.SAVED, document.save());
  }

  /// Contents that cannot be forced fail the save before the file is replaced.
  @Test
  void aSaveWhoseContentsCannotBeForcedLeavesTheFileAsItWas() throws Exception {
    Path file = directory.resolve("plot.ae");
    Files.writeString(file, "before\n");
    var document = StudioDocument.open(file);
    document.setText("after\n");

    DiskOrder.failingFiles(
        new IOException("Input/output error"),
        () -> assertThrows(IOException.class, document::save));

    assertEquals("before\n", Files.readString(file));
    assertTrue(document.dirty());
  }
}
