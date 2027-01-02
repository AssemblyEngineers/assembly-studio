package org.assemblyengine.studio.checkpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.assemblyengine.studio.contracts.WorldFolder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class SavedKitsFolderTest {
  @TempDir Path temporary;

  // Plant: a copy made by path follows a link put where the folder of copies was.
  @Test
  @EnabledOnOs({OS.MAC, OS.LINUX})
  void aKitIsNotCopiedThroughALinkPutWhereTheFolderOfCopiesWas() throws Exception {
    var site = Files.createDirectory(temporary.resolve("site"));
    var outside = Files.createDirectory(temporary.resolve("outside"));
    var kit = site.resolve("data/kits/wall.aekit");
    Files.createDirectories(kit.getParent());
    Files.writeString(site.resolve("site.ae"), "");
    Files.writeString(kit, "wall\n");
    var store = CheckpointStore.open(temporary.resolve("cache"), site);
    store.create(Optional.empty());
    // Only the checkpoint holds the kit now, so closing copies it.
    Files.delete(kit);
    var copies = site.resolve(SavedKits.FOLDER);
    var moved = temporary.resolve("moved");
    var swapped = new AtomicBoolean();
    Consumer<String> swap =
        operation -> {
          if (!operation.startsWith("write " + SavedKits.FOLDER + "/")) return;
          if (swapped.compareAndSet(false, true)) replaceWithLink(copies, moved, outside);
        };

    assertThrows(
        IOException.class,
        () ->
            ScopedValue.where(WorldFolder.STEPS, swap)
                .call(() -> store.closeWithCopies(Set.of(), Optional.empty(), next -> {})));

    assertTrue(swapped.get(), "The swap did not take place.");
    try (var found = Files.walk(outside)) {
      assertEquals(List.of(), found.filter(Files::isRegularFile).toList());
    }
  }

  /// Moves `folder` away and puts a link to `outside`, which gets the same folders, in its place.
  private static void replaceWithLink(Path folder, Path moved, Path outside) {
    try {
      Files.move(folder, moved);
      try (var inner = Files.walk(moved)) {
        for (var path : inner.filter(Files::isDirectory).toList())
          Files.createDirectories(outside.resolve(moved.relativize(path)));
      }
      Files.createSymbolicLink(folder, outside);
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }
}
