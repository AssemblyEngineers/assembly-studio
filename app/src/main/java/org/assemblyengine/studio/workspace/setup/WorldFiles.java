package org.assemblyengine.studio.workspace.setup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.SequencedMap;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.contracts.SiteFile;
import org.assemblyengine.studio.contracts.SiteFile.FolderIdentity;
import org.assemblyengine.studio.contracts.SitePath;
import org.jspecify.annotations.Nullable;

/// Studio claims the empty folder. Only a successful Engine reply and the exact reviewed tree let
/// Studio claim the generated files for cleanup. Recheck identities before removing anything.
final class WorldFiles {
  private record Entry(Object key, @Nullable String text) {}

  private final Path root;
  private boolean removeRoot;
  private final SequencedMap<Path, Entry> entries = new LinkedHashMap<>();

  WorldFiles(Path root) {
    this.root = root;
  }

  void claim(@Nullable FolderIdentity reserved) throws IOException {
    checkDestination(root, reserved != null);
    if (reserved == null) {
      Files.createDirectory(root);
      removeRoot = true;
    } else if (!reserved.matches(root)) {
      throw new IOException("The world folder changed: " + root);
    }
    try {
      entries.put(root, new Entry(key(root, true), null));
    } catch (IOException | RuntimeException failure) {
      failure.addSuppressed(new IOException("Couldn’t verify or remove the new folder: " + root));
      throw failure;
    }
  }

  void capture(List<NewWorld.File> files) throws IOException {
    checkIdentity(root, Objects.requireNonNull(entries.get(root)));
    var candidate = new LinkedHashMap<>(entries);
    for (var file : files) {
      Path path = file.path();
      Path folder = Objects.requireNonNull(path.getParent());
      if (!folder.equals(root)) candidate.put(folder, new Entry(key(folder, true), null));
      candidate.put(path, new Entry(key(path, false), file.text()));
    }
    verify(candidate);
    entries.putAll(candidate);
  }

  static void checkDestination(Path root, boolean allowExisting) throws IOException {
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
          path ->
              path.getFileName().toString().equalsIgnoreCase(root.getFileName().toString())
                  && !(allowExisting && path.equals(root))))
        throw new IOException("Choose a new folder. This name is already in use: " + root);
    }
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
    verify(entries);
  }

  private static void verify(SequencedMap<Path, Entry> entries) throws IOException {
    for (var item : entries.entrySet()) {
      Path path = item.getKey();
      Entry entry = item.getValue();
      checkIdentity(path, entry);
      if (entry.text() == null) {
        try (var children = Files.list(path)) {
          var extra = children.filter(child -> !entries.containsKey(child)).findFirst();
          if (extra.isPresent())
            throw new IOException("Unexpected files in the new world: " + extra.get());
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

  /// A failed command can leave files even without a success reply. Never infer ownership from a
  /// filename. If the tree changed, keep the headers together and report what remains.
  void undo(Exception failure, boolean stopped) {
    if (entries.isEmpty()) return;
    try {
      if (!stopped) throw new IOException("The creation command may still be running.");
      verify();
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
    for (var item : entries.reversed().entrySet()) {
      Path path = item.getKey();
      if (path.equals(root) && !removeRoot) return;
      try {
        for (Path folder = path;
            folder != null && folder.startsWith(root);
            folder = folder.getParent())
          checkIdentity(folder, Objects.requireNonNull(entries.get(folder)));
        String text = item.getValue().text();
        if (text != null && !SiteFile.hasText(path, text))
          throw new IOException("The new world file changed: " + path);
        Files.delete(path);
      } catch (IOException | RuntimeException cleanup) {
        failure.addSuppressed(
            new IOException("Couldn’t remove " + path + ". " + cleanup.getMessage(), cleanup));
        return;
      }
    }
  }
}
