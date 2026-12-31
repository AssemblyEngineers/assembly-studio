package org.assemblyengine.studio.contracts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// The store of a site's or world's locked libraries. A library's files are fixed by its
/// fingerprint, so Studio reads them and never writes them.
public final class LibraryStore {
  private static final Path FOLDER = Path.of(".ae", "libraries");
  private static final Path WORLD_FOLDER = Path.of(".ae-world", "libraries");

  public static Path lock(boolean world) {
    return Path.of(world ? "world.lock" : "ae.lock");
  }

  private static final Pattern FINGERPRINT = Pattern.compile("sha256:([0-9a-f]{64})");

  private LibraryStore() {}

  /// Whether `file` is in the store of the site at `root`. Give the file's real path, so that a
  /// link which leads into the store counts.
  public static boolean holds(Path root, Path file) {
    return holds(root, file, FOLDER) || holds(root, file, WORLD_FOLDER);
  }

  private static boolean holds(Path root, Path file, Path folder) {
    if (file.startsWith(root)) {
      var relative = root.relativize(file);
      if (relative.getNameCount() > 1
          && relative.getName(0).toString().equalsIgnoreCase(folder.getName(0).toString())
          && relative.getName(1).toString().equalsIgnoreCase("libraries")) return true;
    }
    // The store may itself be a link to another folder.
    try {
      return file.startsWith(root.resolve(folder).toRealPath());
    } catch (IOException missing) {
      return false;
    }
  }

  /// Why Studio opens `file` read-only, or null when it is not in the store.
  public static @Nullable String readOnlyReason(Path root, Path file) {
    if (!holds(root, file)) return null;
    var what = String.valueOf(file.getFileName()).endsWith(".aekit") ? "kit" : "file";
    var library = libraryOf(root, file);
    return "This "
        + what
        + (library == null
            ? " is in the site’s folder of locked libraries"
            : " is in the locked library " + library)
        + ", so Studio opens it read-only.";
  }

  /// Show the locked library ID with a data or design path. Keep the physical path for files that
  /// the lock no longer names.
  public static String shownPath(Path root, Path relative) {
    var library = libraryOf(root, root.resolve(relative));
    var path = relative;
    if (library != null) {
      int first = relative.getName(3).toString().equals("data") ? 4 : 3;
      path = relative.subpath(first, relative.getNameCount());
    }
    return (library == null ? "" : library + ":") + path.toString().replace('\\', '/');
  }

  /// The ID of the locked library holding a data file or world design source.
  public static @Nullable String libraryOf(Path root, Path file) {
    boolean world = file.startsWith(root.resolve(WORLD_FOLDER));
    var store = root.resolve(world ? WORLD_FOLDER : FOLDER);
    if (!file.startsWith(store)) return null;
    var relative = store.relativize(file);
    if (relative.getNameCount() < 2) return null;
    boolean data = relative.getName(1).toString().equals("data");
    if (data && relative.getNameCount() < 3) return null;
    if (!data && (!world || !relative.toString().endsWith(".ae"))) return null;
    var digest = relative.getName(0).toString();
    for (var library : libraries(root, world).entrySet())
      if (library.getValue().equals(digest)) return library.getKey();
    return null;
  }

  /// The folder that holds `file`, a path relative to the site in its store, when the lock names
  /// that library, or null.
  static @Nullable Path libraryFolderOf(Path root, Path file) {
    var relative = FOLDER.relativize(file);
    var digest = relative.getName(0).toString();
    return libraries(root, false).containsValue(digest) ? FOLDER.resolve(digest) : null;
  }

  /// Each locked library's id and the folder its files are in.
  public static Map<String, Path> folders(Path root) {
    return folders(root, false);
  }

  public static Map<String, Path> folders(Path root, boolean world) {
    var store = root.resolve(world ? WORLD_FOLDER : FOLDER);
    var folders = new TreeMap<String, Path>();
    libraries(root, world).forEach((id, digest) -> folders.put(id, store.resolve(digest)));
    return folders;
  }

  /// Each locked library's id and the digest that names its folder. A missing or unreadable lock
  /// names none.
  private static Map<String, String> libraries(Path root, boolean world) {
    var found = new TreeMap<String, String>();
    try {
      var path = lock(world);
      if (world && SitePath.observe(root, path) == null) return Map.of();
      var parsed = Json.parse(Files.readString(root.resolve(path)));
      // A lock of the wrong shape ends in the catch below, as an unreadable one does.
      var lock = Json.object(Objects.requireNonNull(parsed));
      for (var entry : Json.object(Objects.requireNonNull(lock.get("libraries"))).entrySet()) {
        var fingerprint = FINGERPRINT.matcher(String.valueOf(entry.getValue()));
        if (fingerprint.matches()) found.put(entry.getKey(), fingerprint.group(1));
      }
    } catch (IOException | RuntimeException unreadable) {
      return Map.of();
    }
    return found;
  }
}
