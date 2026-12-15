package org.assemblyengine.studio.documents;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.List;
import org.assemblyengine.studio.demo.DemoSite;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NewDesignFileTest {
  @TempDir Path root;

  @BeforeEach
  void site() throws IOException {
    Files.writeString(root.resolve("site.ae"), "site demo {}\n");
  }

  private Path accepted(String typed) {
    return assertInstanceOf(NewDesignFile.Accepted.class, NewDesignFile.check(root, typed), typed)
        .file();
  }

  private String refused(String typed) {
    return assertInstanceOf(NewDesignFile.Refused.class, NewDesignFile.check(root, typed), typed)
        .reason();
  }

  @Test
  void aNameGetsItsEndingAndMayNameFolders() {
    assertEquals(Path.of("platform.ae"), accepted("platform"));
    assertEquals(Path.of("platform.ae"), accepted("platform.ae"));
    assertEquals(Path.of("platform.ae"), accepted("  platform.ae  "));
    assertEquals(Path.of("plots", "east.ae"), accepted("plots/east"));
    assertEquals(Path.of("plots", "north", "yard.ae"), accepted("plots/north/yard.ae"));
    // Only the root site.ae is the site file, and only the root data folder holds data.
    assertEquals(Path.of("plots", "site.ae"), accepted("plots/site"));
    assertEquals(Path.of("plots", "data", "east.ae"), accepted("plots/data/east"));
    assertEquals(Path.of("data.ae"), accepted("data"));
    assertEquals(Path.of("notes.txt.ae"), accepted("notes.txt"));
  }

  @Test
  void aDecomposedNameIsComposedAsTheEngineRequires() {
    var decomposed = Normalizer.normalize("café", Normalizer.Form.NFD);
    assertFalse(Normalizer.isNormalized(decomposed, Normalizer.Form.NFC));
    assertEquals(Path.of("café.ae"), accepted(decomposed));
  }

  @Test
  void everySpellingTheSiteCannotHoldIsRefusedWithItsReason() {
    assertEquals("Enter a name for the design file.", refused(""));
    assertEquals("Enter a name for the design file.", refused("   "));
    assertEquals("Remove the characters that can’t be in a file name.", refused("a\tb"));
    assertEquals("Use / between a folder and the file name.", refused("plots\\east"));
    assertEquals(
        "Name the file from the site folder, such as plots/east.ae.", refused("/tmp/east.ae"));
    assertEquals("Name the file from the site folder, such as plots/east.ae.", refused("~/east"));
    assertEquals("Remove the colon from the name.", refused("D:east"));
    assertEquals("Remove the colon from the name.", refused("plots:east"));
    assertEquals("Remove the colon from the name.", refused("C:/plots/east.ae"));
    assertEquals("Remove the colon from the name.", refused("plots/a:b/east"));
    assertEquals("Add a file name after the folder.", refused("plots/"));
    assertEquals("Remove the empty folder name between the slashes.", refused("plots//east"));
    assertEquals("Remove the spaces around /.", refused("plots / east"));
    var outside = "The name can’t use . or .. as a folder. A design file stays in the site folder.";
    assertEquals(outside, refused("../east"));
    assertEquals(outside, refused("plots/../../east"));
    assertEquals(outside, refused("./east"));
    assertEquals("End the name with .ae in lower case.", refused("east.AE"));
    assertEquals(
        "The engine doesn’t read design files in a folder whose name starts with a dot."
            + " Choose another folder.",
        refused(".ae/east"));
    assertEquals(
        "The engine doesn’t read design files in a folder whose name starts with a dot."
            + " Choose another folder.",
        refused("plots/.hidden/east"));
    assertEquals(
        "Studio doesn’t list files whose names start with a dot. Choose another name.",
        refused(".east"));
    assertEquals(
        "Studio doesn’t list files whose names start with a dot. Choose another name.",
        refused(".ae"));
    assertEquals("site.ae holds the site block. Choose another name.", refused("site"));
    assertEquals("site.ae holds the site block. Choose another name.", refused("site.ae"));
    assertEquals(
        "The engine reads the files in data as data, not as design files. Choose another folder.",
        refused("data/east"));
    assertEquals(
        "The engine reads the files in data as data, not as design files. Choose another folder.",
        refused("Data/roads/east.ae"));
    assertEquals(
        "Studio doesn’t make design files in receipts, which holds saved engine results."
            + " Choose another folder.",
        refused("receipts/east"));
    assertEquals(
        "Studio doesn’t make design files in index, which holds the engine's ownership index."
            + " Choose another folder.",
        refused("index/east"));
  }

  @Test
  void anExistingNameIsRefusedWhateverItsCase() throws IOException {
    Files.writeString(root.resolve("platform.ae"), "");
    Files.createDirectories(root.resolve("plots"));
    Files.writeString(root.resolve("plots/east.ae"), "");
    assertEquals("platform.ae already exists. Choose another name.", refused("platform"));
    assertEquals("platform.ae already exists. Choose another name.", refused("Platform.ae"));
    assertEquals("site.ae already exists. Choose another name.", refused("Site"));
    assertEquals("plots/east.ae already exists. Choose another name.", refused("plots/east"));
    assertEquals("plots/east.ae already exists. Choose another name.", refused("plots/East"));
    assertEquals(
        "A folder named plots already exists, and the engine stops a site with two names that"
            + " differ only by case. Use plots instead.",
        refused("Plots/west"));
    // A folder may not take the name of a design file either.
    assertEquals(
        "platform.ae is a file, not a folder. Choose another folder.", refused("platform.ae/a"));
    assertEquals(Path.of("plots", "west.ae"), accepted("plots/west"));
  }

  @Test
  void aLinkedFolderIsRefusedBecauseTheEngineStopsASiteThatHoldsOne(@TempDir Path elsewhere)
      throws IOException {
    try {
      Files.createSymbolicLink(root.resolve("shared"), elsewhere);
    } catch (IOException | UnsupportedOperationException unsupported) {
      assumeTrue(false, "this volume has no symbolic links");
    }
    assertEquals(
        "shared is a link, and the engine stops a site that holds one. Choose another folder.",
        refused("shared/east"));
    try (var files = Files.list(elsewhere)) {
      assertEquals(List.of(), files.toList());
    }
  }

  @Test
  void aFolderStoredDecomposedIsNamedAsTheProblemRatherThanCalledAFile() throws IOException {
    var decomposed = Normalizer.normalize("café", Normalizer.Form.NFD);
    Files.createDirectory(root.resolve(decomposed));
    String stored;
    try (var files = Files.newDirectoryStream(root, Files::isDirectory)) {
      stored = files.iterator().next().getFileName().toString();
    }
    assumeTrue(stored.equals(decomposed), "this volume composes the names it stores");
    assertEquals(
        "The folder café stores its accented letters as separate characters, and the engine"
            + " stops a site with such a name. Rename the folder, then try again.",
        refused("café/east"));
    assertEquals(
        "The folder café stores its accented letters as separate characters, and the engine"
            + " stops a site with such a name. Rename the folder, then try again.",
        refused(decomposed + "/east"));
  }

  @Test
  void aNameTooLongForAVolumeIsRefusedBeforeAnythingIsMade() throws IOException {
    assertEquals(Path.of("a".repeat(252) + ".ae"), accepted("a".repeat(252)));
    assertEquals(
        "The file name is too long. Shorten it to 255 bytes or fewer, counting .ae.",
        refused("a".repeat(253)));
    // Counted in bytes, as a volume counts: 127 two-byte letters and .ae are 257.
    assertEquals(
        "The file name is too long. Shorten it to 255 bytes or fewer, counting .ae.",
        refused("é".repeat(127)));
    assertEquals(Path.of("é".repeat(126) + ".ae"), accepted("é".repeat(126)));
    assertEquals(
        "A folder name is too long. Shorten it to 255 bytes or fewer.",
        refused("a".repeat(256) + "/east"));
    try (var files = Files.list(root)) {
      assertEquals(1, files.count());
    }
  }

  @Test
  void aFolderThatCannotBeReadIsRefusedRatherThanGuessedAt() throws IOException {
    var locked = Files.createDirectories(root.resolve("locked"));
    assumeTrue(locked.toFile().setReadable(false) && !Files.isReadable(locked));
    try {
      assertEquals("Studio couldn’t read locked to check the name.", refused("locked/east"));
    } finally {
      locked.toFile().setReadable(true);
    }
  }

  @Test
  void theFileIsCreatedEmptyWithItsFoldersAndTheSiteListsIt() throws IOException {
    var file = accepted("plots/north/yard");
    NewDesignFile.create(root, file);
    var created = root.resolve("plots/north/yard.ae");
    assertTrue(Files.isRegularFile(created));
    assertEquals(0, Files.size(created), "an empty file is a valid design file");
    assertEquals(
        List.of(Path.of("site.ae"), Path.of("plots/north/yard.ae")), DemoSite.scanFiles(root));
  }

  @Test
  void initialTextIsPresentAtCreationAndIsNeverWrittenIntoAnExistingFile() throws IOException {
    var path = accepted("plots/east");
    var target = root.resolve(path);
    var text = "cells example_floor {}\n";
    NewDesignFile.create(root, path, text);
    assertEquals(text, Files.readString(target));

    for (var other : List.of("", "cells mine {}\n")) {
      Files.delete(target);
      var next = accepted("plots/east");
      Files.writeString(target, other);
      assertThrows(FileAlreadyExistsException.class, () -> NewDesignFile.create(root, next, text));
      assertEquals(other, Files.readString(target));
    }
  }

  @Test
  void creationRefusesAnUncheckedPathOutsideTheSite(@TempDir Path elsewhere) {
    var outside = elsewhere.resolve("example.ae");
    assertThrows(IOException.class, () -> NewDesignFile.create(root, outside, "cells example {}"));
    assertFalse(Files.exists(outside));
  }

  @Test
  void aNameTakenAfterTheCheckIsNotOverwrittenAndLeavesNoNewFolder() throws IOException {
    var taken = accepted("platform");
    Files.writeString(root.resolve("platform.ae"), "cells platform {}\n");
    assertThrows(FileAlreadyExistsException.class, () -> NewDesignFile.create(root, taken));
    assertEquals("cells platform {}\n", Files.readString(root.resolve("platform.ae")));

    var nested = accepted("plots/north/yard");
    Files.createDirectories(root.resolve("plots"));
    // A file where the second folder should go stops the creation after the check passed.
    Files.writeString(root.resolve("plots/north"), "");
    assertThrows(IOException.class, () -> NewDesignFile.create(root, nested));
    assertTrue(Files.isDirectory(root.resolve("plots")), "a folder that was there stays");
  }

  @Test
  void aFolderMadeForAFileThatCannotBeMadeIsRemovedAgain() throws IOException {
    Files.createDirectories(root.resolve("plots"));
    // No volume Studio runs on holds a path this long, so the first folders are made and a later
    // one is not.
    var file = accepted("plots/north/" + ("a".repeat(250) + "/").repeat(40) + "yard");
    assertThrows(IOException.class, () -> NewDesignFile.create(root, file));
    assertFalse(Files.exists(root.resolve("plots/north")), "the folder Studio made is removed");
    assertTrue(Files.isDirectory(root.resolve("plots")), "a folder that was there stays");
  }
}
