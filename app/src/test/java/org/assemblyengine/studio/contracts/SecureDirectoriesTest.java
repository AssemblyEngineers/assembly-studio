package org.assemblyengine.studio.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class SecureDirectoriesTest {
  @TempDir Path root;

  @Test
  @EnabledOnOs({OS.MAC, OS.LINUX})
  void opensADirectoryAndRefusesEverythingElse() throws Exception {
    Files.createDirectory(root.resolve("folder"));
    Files.writeString(root.resolve("folder/inside"), "x");
    Files.writeString(root.resolve("file"), "x");
    Files.createSymbolicLink(root.resolve("link"), Path.of("folder"));
    Files.createSymbolicLink(root.resolve("file-link"), Path.of("file"));
    try (var stream = Files.newDirectoryStream(root)) {
      var parent = (SecureDirectoryStream<Path>) stream;
      try (var folder = SecureDirectories.openChild(parent, Path.of("folder"))) {
        assertEquals("inside", folder.iterator().next().getFileName().toString());
      }
      assertThrows(
          NotDirectoryException.class, () -> SecureDirectories.openChild(parent, Path.of("file")));
      assertThrows(
          NoSuchFileException.class, () -> SecureDirectories.openChild(parent, Path.of("absent")));
      // A link is refused as a link, whatever it names.
      for (var link : new String[] {"link", "file-link"}) {
        var refused =
            assertThrows(
                FileSystemException.class,
                () -> SecureDirectories.openChild(parent, Path.of(link)));
        assertEquals(FileSystemException.class, refused.getClass(), link);
      }
    }
  }
}
