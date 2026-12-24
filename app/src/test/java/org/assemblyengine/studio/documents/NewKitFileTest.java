package org.assemblyengine.studio.documents;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Where a new kit may be made, and that making one never replaces a file.
class NewKitFileTest {
  @TempDir Path root;

  @Test
  void aKitGoesUnderDataWhetherOrNotTheFolderNamesIt() {
    for (var folder : List.of("kits", "data/kits", "kits/", " kits "))
      assertEquals(
          new NewKitFile.Accepted(Path.of("data/kits/wall.aekit")),
          NewKitFile.spelled(folder, "wall"),
          folder);
    assertEquals(
        new NewKitFile.Accepted(Path.of("data/wall.aekit")), NewKitFile.spelled("", "wall"));
    assertEquals(
        new NewKitFile.Accepted(Path.of("data/kits/solved/wall.aekit")),
        NewKitFile.spelled("kits/solved", "wall"),
        "only the folders directly under data are the solvers'");
  }

  @Test
  void aFolderOutsideDataOrOfTheSolversIsRefused() {
    for (var folder :
        List.of("solved", "Solved", "data/stores", "stores/a", "..", "kits/../..", "/tmp", "~/a"))
      assertInstanceOf(NewKitFile.Refused.class, NewKitFile.spelled(folder, "wall"), folder);
    for (var name : List.of("", "Wall", "1st", "a b", "a/b", "wall.aekit"))
      assertInstanceOf(NewKitFile.Refused.class, NewKitFile.spelled("kits", name), name);
  }

  @Test
  void aNameThatDiffersOnlyInCaseFromAFilesIsTaken() throws IOException {
    Files.createDirectories(root.resolve("data/kits"));
    Files.writeString(root.resolve("data/kits/Wall.AEKIT"), "theirs");

    assertEquals(
        new NewKitFile.Refused("data/kits/Wall.AEKIT already exists. Choose another name."),
        NewKitFile.check(root, "kits", "wall"));
  }

  @Test
  void aFileThatTookTheNameSinceTheCheckIsLeftAsItIs() throws IOException {
    assertEquals(
        new NewKitFile.Accepted(Path.of("data/kits/wall.aekit")),
        NewKitFile.check(root, "kits", "wall"));
    Files.createDirectories(root.resolve("data/kits"));
    var theirs = Files.writeString(root.resolve("data/kits/wall.aekit"), "theirs");

    assertThrows(
        IOException.class, () -> NewKitFile.create(root, Path.of("data/kits/wall.aekit"), "mine"));
    assertEquals("theirs", Files.readString(theirs));
  }

  @Test
  void aNewKitMakesTheFoldersItNames() throws IOException {
    var created = NewKitFile.create(root, Path.of("data/kits/walls/wall.aekit"), "kit wall\n");

    assertEquals("kit wall\n", Files.readString(root.resolve(created.file())));
    assertFalse(Files.exists(root.resolve("data/solved")));
    assertTrue(Files.isDirectory(root.resolve("data/kits/walls")));
  }
}
