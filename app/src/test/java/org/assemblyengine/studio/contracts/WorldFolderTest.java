package org.assemblyengine.studio.contracts;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class WorldFolderTest {
  @TempDir Path temporary;

  // Folders looked into are kept open. An undo removes folders and makes them again, so a kept one
  // must not stand in for what its name leads to by now.
  @Test
  @EnabledOnOs({OS.MAC, OS.LINUX})
  void aFolderLookedIntoBeforeIsNotUsedOnceItsNameLeadsElsewhere() throws Exception {
    var root = Files.createDirectory(temporary.resolve("site"));
    var folder = Files.createDirectory(root.resolve("bay"));
    var file = folder.resolve("design.ae");
    Files.writeString(file, "first");
    try (var held = Objects.requireNonNull(WorldFolder.open(root))) {
      held.<Void, IOException>during(() -> {
        assertEquals("first", read(file));
        Files.move(folder, temporary.resolve("first"));
        Files.createDirectory(folder);
        Files.writeString(file, "second");
        assertEquals("second", read(file));
        Files.move(folder, temporary.resolve("second"));
        Files.createSymbolicLink(folder, temporary.resolve("second"));
        assertThrows(WorldFolder.Swapped.class, () -> read(file));
        return null;
      });
    }
  }

  private static String read(Path file) throws IOException {
    return new String(WorldFiles.readAllBytes(file), UTF_8);
  }
}
