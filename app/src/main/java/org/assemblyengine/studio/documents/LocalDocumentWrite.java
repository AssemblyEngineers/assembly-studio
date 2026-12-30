package org.assemblyengine.studio.documents;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.studio.artifacts.SiteWriteLock;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.contracts.DurableFiles;
import org.assemblyengine.studio.contracts.LibraryStore;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.documents.EditTransaction.DiskWrites;
import org.jspecify.annotations.Nullable;

/// One guarded local file change. A rollback checks the proposed bytes again and removes only empty
/// directories made by this write. Another writer may have populated them in the meantime.
final class LocalDocumentWrite {
  private final Path root;
  private final Path file;
  private final List<Path> made = new ArrayList<>();

  private final @Nullable WorldDesigns designs;

  LocalDocumentWrite(Path root, Path file) {
    this(root, file, null);
  }

  LocalDocumentWrite(Path root, Path file, @Nullable WorldDesigns designs) {
    this.designs = designs;
    this.root = root;
    this.file = file;
  }

  static @Nullable String diskText(Path file) throws IOException {
    if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return null;
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
      throw new IOException("the path is not a regular document");
    return Files.readString(file, StandardCharsets.UTF_8);
  }

  static void confined(Path root, Path file) throws IOException {
    var at = root;
    for (var part : file) {
      at = at.resolve(part);
      if (Files.isSymbolicLink(at))
        throw new IOException("symbolic links are not editable documents");
      if (Files.exists(at, LinkOption.NOFOLLOW_LINKS) && !at.toRealPath().startsWith(root))
        throw new IOException("the document is outside the site");
    }
  }

  @Nullable SiteWriteLock dataLock() {
    return designs != null && designs.rawData(file) ? designs.lock() : null;
  }

  void write(@Nullable String expected, @Nullable String text, DiskWrites diskWrites)
      throws IOException {
    if (designs == null) {
      NewerWorld.requireOlderForm(root);
      writeChecked(expected, text, diskWrites);
    } else {
      designs
          .lock()
          .restoring(() -> {
            writeChecked(expected, text, diskWrites);
            return null;
          });
    }
  }

  void check() throws IOException {
    if (designs == null) confined(root, file);
    else designs.checkLocal(file);
  }

  void checkChange(@Nullable String expected, @Nullable String text) throws IOException {
    check();
    if (designs != null && designs.mapped(file) && (expected == null || text == null))
      throw new IOException("The relocated design can only be edited in place.");
  }

  private void writeChecked(@Nullable String expected, @Nullable String text, DiskWrites diskWrites)
      throws IOException {
    checkChange(expected, text);
    var target = root.resolve(file);
    var locked = designs == null ? LibraryStore.readOnlyReason(root, target) : null;
    if (locked != null) throw new IOException(locked);
    if (!Objects.equals(diskText(target), expected))
      throw new IOException("the saved document changed");
    if (text == null) {
      check();
      Files.delete(target);
      diskWrites.changed(file);
      return;
    }
    if (expected != null) {
      if (expected.equals(text)) return;
      if (designs != null && designs.rawData(file)) {
        replaceData(target, expected, text, diskWrites);
        return;
      }
      var document = designs == null ? StudioDocument.openInSite(root, file) : designs.open(file);
      if (!document.text().equals(expected)) throw new IOException("the saved document changed");
      document.setText(text);
      if (document.save() == StudioDocument.SaveResult.CONFLICT)
        throw new IOException("the saved document changed");
      diskWrites.changed(root.relativize(document.path()));
      return;
    }
    create(target, text, diskWrites);
  }

  /// Raw inputs are read-only in the editor. Only this guarded local transaction may replace one.
  private void replaceData(Path target, String expected, String text, DiskWrites diskWrites)
      throws IOException {
    var temporary = DesignFiles.temporaryBeside(target, ".studio-edit-");
    try {
      Files.writeString(temporary, text, StandardCharsets.UTF_8);
      DesignFiles.keepMode(temporary, target);
      DurableFiles.force(temporary);
      check();
      if (!expected.equals(diskText(target))) throw new IOException("the saved document changed");
      DurableFiles.replace(temporary, target);
      diskWrites.changed(file);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  private void create(Path target, String text, DiskWrites diskWrites) throws IOException {
    var missing = new ArrayDeque<Path>();
    // The walk up ends at a folder that exists, at the latest the top of the file system.
    for (var dir = Objects.requireNonNull(target.getParent());
        !Files.exists(dir);
        dir = Objects.requireNonNull(dir.getParent())) missing.push(dir);
    try {
      for (var dir : missing) {
        Files.createDirectory(dir);
        made.add(dir);
        // A review may include the parent directory while excluding the new file.
        diskWrites.changed(root.relativize(dir));
      }
      var temporary = DesignFiles.temporaryBeside(target, ".studio-edit-");
      try {
        Files.writeString(temporary, text, StandardCharsets.UTF_8);
        DurableFiles.force(temporary);
        check();
        DurableFiles.create(temporary, target);
        diskWrites.changed(file);
      } finally {
        Files.deleteIfExists(temporary);
      }
    } catch (IOException failed) {
      removeMade(diskWrites);
      throw failed;
    }
  }

  void removeMade(DiskWrites diskWrites) {
    if (made.isEmpty()) return;
    if (designs != null) {
      try {
        designs
            .lock()
            .restoring(() -> {
              check();
              removeDirectories(diskWrites);
              return null;
            });
      } catch (IOException changed) {
        made.clear();
      }
      return;
    }
    if (NewerWorld.at(root)) made.clear();
    removeDirectories(diskWrites);
  }

  private void removeDirectories(DiskWrites diskWrites) {
    for (int i = made.size() - 1; i >= 0; i--) {
      try {
        var dir = made.get(i);
        if (Files.deleteIfExists(dir)) diskWrites.changed(root.relativize(dir));
      } catch (IOException ignored) {
        // A directory populated by another writer is not ours to remove.
      }
    }
    made.clear();
  }
}
