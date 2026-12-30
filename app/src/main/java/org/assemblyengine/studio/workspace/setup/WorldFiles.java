package org.assemblyengine.studio.workspace.setup;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.SequencedMap;
import org.assemblyengine.studio.contracts.DurableFiles;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.contracts.SiteFile;
import org.assemblyengine.studio.contracts.SitePath;
import org.jspecify.annotations.Nullable;

/// Claim each entry exclusively. Remember identities so a failed attempt never removes a
/// replacement. Check the entire tree before inspection and again before handing it to the caller.
final class WorldFiles {
  interface Stop {
    void check() throws IOException;
  }

  private record Entry(Object key, @Nullable String text, boolean complete) {}

  private final Path root;
  private final SequencedMap<Path, Entry> entries = new LinkedHashMap<>();

  WorldFiles(Path root) {
    this.root = root;
  }

  void write(List<NewWorld.File> files, Stop stop) throws IOException {
    checkDestination();
    stop.check();
    directory(root);
    for (var file : files) {
      stop.check();
      verify();
      Path folder = Objects.requireNonNull(file.path().getParent());
      if (!folder.equals(root)) directory(folder);
      write(file);
    }
    verify();
  }

  private void checkDestination() throws IOException {
    Path parent = Objects.requireNonNull(root.getParent());
    if (!Files.isDirectory(parent) || !parent.toRealPath().toString().equals(parent.toString()))
      throw new IOException("Choose an existing folder without links: " + parent);
    // An unsupported volume cannot prove the files are safe to remove after a failed write.
    key(parent, true);
    if (!Files.getFileStore(parent).supportsFileAttributeView("unix"))
      throw new IOException("Choose a drive where Studio can verify world files: " + parent);
    for (Path folder = parent; folder != null; folder = folder.getParent()) {
      if (NewerWorld.at(folder)
          || !Files.notExists(folder.resolve(SiteFile.NAME), LinkOption.NOFOLLOW_LINKS))
        throw new IOException("Choose a folder outside the existing world or site: " + folder);
    }
    NewerWorld.checkConversion(root);
    try (var children = Files.list(parent)) {
      if (children.anyMatch(
          path -> path.getFileName().toString().equalsIgnoreCase(root.getFileName().toString())))
        throw new IOException("Choose a new folder. This name is already in use: " + root);
    }
  }

  private void directory(Path path) throws IOException {
    Files.createDirectory(path);
    entries.put(path, new Entry(key(path, true), null, true));
  }

  private void write(NewWorld.File file) throws IOException {
    Path path = file.path();
    try (var output = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW)) {
      entries.put(path, new Entry(key(path, false), file.text(), false));
      output.write(file.text().getBytes(StandardCharsets.UTF_8));
    }
    entries.put(
        path, new Entry(Objects.requireNonNull(entries.get(path)).key(), file.text(), true));
    DurableFiles.force(path);
  }

  private static Object key(Path path, boolean directory) throws IOException {
    var attributes =
        Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    Object key = attributes.fileKey();
    if (key == null || !(directory ? attributes.isDirectory() : attributes.isRegularFile()))
      throw new IOException("Cannot verify the new world path: " + path);
    return key;
  }

  void verify() throws IOException {
    for (var item : entries.entrySet()) {
      Path path = item.getKey();
      Entry entry = item.getValue();
      checkIdentity(path, entry);
      if (entry.text() == null) {
        try (var children = Files.list(path)) {
          if (children.anyMatch(child -> !entries.containsKey(child)))
            throw new IOException("Unexpected files in the new world: " + path);
        }
      } else if (!SiteFile.hasText(path, entry.text())) {
        throw new IOException("The new world file changed: " + path);
      }
    }
  }

  private static void checkIdentity(Path path, Entry entry) throws IOException {
    if (!entry.key().equals(key(path, entry.text() == null)))
      throw new IOException("The new world path changed: " + path);
    if (entry.text() != null) SitePath.requireSingleLink(path, path);
  }

  /// Only remove entries that still belong to this attempt, starting with the root header.
  void undo(Exception failure) {
    // Once another writer edits the published world, keep its other headers together with it.
    if (entries.containsKey(root.resolve("world.ae"))) {
      try {
        if (entries.values().stream().allMatch(Entry::complete)) verify();
      } catch (IOException | RuntimeException changed) {
        failure.addSuppressed(
            new IOException(
                "Kept the new world files at "
                    + root
                    + ". "
                    + changed.getMessage()
                    + "\n"
                    + entries.keySet(),
                changed));
        return;
      }
    }
    for (var item : entries.reversed().entrySet()) {
      Path path = item.getKey();
      try {
        for (Path folder = path;
            folder != null && folder.startsWith(root);
            folder = folder.getParent())
          checkIdentity(folder, Objects.requireNonNull(entries.get(folder)));
        Entry entry = item.getValue();
        String text = entry.text();
        if (text != null
            && !(entry.complete() ? SiteFile.hasText(path, text) : unchangedPrefix(path, text)))
          throw new IOException("The new world file changed: " + path);
        Files.delete(path);
      } catch (IOException | RuntimeException cleanup) {
        failure.addSuppressed(
            new IOException("Couldn’t remove " + path + ". " + cleanup.getMessage(), cleanup));
      }
    }
  }

  /// A failed write may have left only the first bytes. Read at most one more than expected.
  private static boolean unchangedPrefix(Path path, String text) throws IOException {
    var bytes = text.getBytes(StandardCharsets.UTF_8);
    try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
      var current = input.readNBytes(bytes.length + 1);
      return current.length <= bytes.length
          && Arrays.equals(bytes, 0, current.length, current, 0, current.length);
    }
  }
}
