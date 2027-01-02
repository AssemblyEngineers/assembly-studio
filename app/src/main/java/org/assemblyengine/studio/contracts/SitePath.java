package org.assemblyengine.studio.contracts;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.StringJoiner;
import org.jspecify.annotations.Nullable;

/// Observes a site's files without following links and checks their identities around reads.
public final class SitePath {
  private SitePath() {}

  public static final class ReadFailure extends IOException {
    private final Path path;
    private final boolean folder;

    public ReadFailure(Path path, boolean folder, @Nullable Throwable cause) {
      super(
          "Studio can’t read " + (path.toString().isEmpty() ? "the site folder" : path) + ".",
          cause);
      this.path = path;
      this.folder = folder;
    }

    public boolean siteRoot() {
      return path.toString().isEmpty();
    }

    public String permissions() {
      return "Check the " + (folder ? "folder" : "file") + "'s permissions";
    }
  }

  /// A folder can become a nested world after the original inspection.
  public static void checkAssemblyDirectory(Path dir, Path display) throws IOException {
    if (!WorldFiles.notExists(dir.resolve(".ae-world"), LinkOption.NOFOLLOW_LINKS))
      throw new IOException("Competing world or assembly: " + display.resolve(".ae-world"));
  }

  /// A regular file can still be another name for a header or a private store entry.
  public static void requireSingleLink(Path file, Path display) throws IOException {
    try {
      if (!Integer.valueOf(1).equals(WorldFiles.linkCount(file)))
        throw new IOException("Linked world path: " + display);
    } catch (UnsupportedOperationException | IllegalArgumentException unsupported) {
      throw new IOException("Cannot check links for world document: " + display, unsupported);
    }
  }

  /// A site-relative path with `/` between its names, whatever the platform's separator. A name may
  /// hold a backslash on macOS, so it is never rewritten.
  public static String slashed(Path relative) {
    var names = new StringJoiner("/");
    for (Path name : relative) names.add(name.toString());
    return names.toString();
  }

  /// Engine job files, Studio's preview and scene caches and its annotations, given as a path
  /// relative to the site with `/` between names. Preview requests write them, so a compile watch
  /// that saw them would invalidate the compile that produced them, and no world command reads
  /// them.
  public static boolean scratch(String name) {
    return scratch(name, ".ae") || scratch(name, ".ae-world");
  }

  private static boolean scratch(String name, String store) {
    return name.equals(store + "/jobs")
        || name.startsWith(store + "/jobs/")
        || name.equals(store + "/scene")
        || name.startsWith(store + "/scene/")
        || name.equals(store + "/studio")
        || name.startsWith(store + "/studio/");
  }

  /// A wrong spelling of a reserved directory, regardless of its type or the platform.
  public static boolean caseVariant(Path relative) {
    var top = relative.getName(0).toString();
    if (variant(top, "data")) return true;
    if (!top.equals("data") || relative.getNameCount() < 2) return false;
    var child = relative.getName(1).toString();
    return variant(child, "solved") || variant(child, "stores");
  }

  private static boolean variant(String name, String required) {
    if (name.length() != required.length() || name.equals(required)) return false;
    for (int i = 0; i < name.length(); i++) {
      char actual = name.charAt(i);
      if (actual >= 'A' && actual <= 'Z') actual += 'a' - 'A';
      if (actual != required.charAt(i)) return false;
    }
    return true;
  }

  /// Refuses a set of store paths that names both a file `X` and something under `X/`, since one
  /// path cannot be a file and a directory. The message names both, as the engine's does.
  ///
  /// @param paths slash-separated paths of one store or one move, relative to the same directory
  public static void requireNoFileDirectoryCollision(Collection<String> paths) throws IOException {
    var all = new HashSet<>(paths);
    for (var path : all) {
      for (int slash = path.indexOf('/'); slash > 0; slash = path.indexOf('/', slash + 1)) {
        var parent = path.substring(0, slash);
        if (all.contains(parent))
          throw new IOException(
              parent
                  + " would be both a file and a directory ("
                  + parent
                  + "/). Choose other names.");
      }
    }
  }

  /// Prevents writes through a wrong-case alias even on a case-insensitive volume.
  public static void requireWritable(Path root, Path relative) throws IOException {
    if (caseVariant(relative)) throw unsafe(relative);
    if (!relative.startsWith("data")) return;
    var site = Path.of("");
    // The site is not an entry that may be missing, so it has an observation.
    var owner = Objects.requireNonNull(observeDirectory(root, site));
    checkSpelling(root, root, "data");
    verifyDirectory(owner, site);
    var dataPath = Path.of("data");
    var data = observeDirectory(root, dataPath);
    if (data == null || relative.getNameCount() < 2) return;
    var child = relative.getName(1).toString();
    if (reservedDataFolder(child)) {
      checkSpelling(root, root.resolve("data"), child);
      verifyDirectory(data, dataPath);
    }
  }

  private static @Nullable Observation observeDirectory(Path root, Path relative)
      throws IOException {
    try {
      return observe(root, relative);
    } catch (WorldFolder.Swapped swapped) {
      throw swapped;
    } catch (IOException | DirectoryIteratorException failure) {
      throw new ReadFailure(relative, true, failure);
    }
  }

  private static void verifyDirectory(Observation observation, Path relative) throws IOException {
    try {
      observation.verify();
    } catch (WorldFolder.Swapped swapped) {
      throw swapped;
    } catch (IOException | DirectoryIteratorException failure) {
      throw new ReadFailure(relative, true, failure);
    }
  }

  private static void checkSpelling(Path root, Path parent, String expected) throws IOException {
    Path wrong = null;
    try (var entries = WorldFiles.newDirectoryStream(parent)) {
      for (var entry : entries) {
        if (variant(entry.getFileName().toString(), expected)) {
          wrong = entry.getFileName();
          break;
        }
      }
    } catch (WorldFolder.Swapped swapped) {
      throw swapped;
    } catch (IOException | DirectoryIteratorException failure) {
      throw new ReadFailure(root.relativize(parent), true, failure);
    }
    if (wrong != null) throw new IOException(wrong + " must be spelled " + expected + ".");
  }

  /// Null means absent, including a reserved directory found only under a different name.
  public static @Nullable Observation observe(Path root, Path relative) throws IOException {
    return observe(root, relative, false);
  }

  /// Checks that an offer's existing directories can be read, even without any companion files.
  public static @Nullable BasicFileAttributes checkReadable(Path root, Path relative)
      throws IOException {
    var observation = observe(root, relative, true);
    return observation == null ? null : observation.attributes();
  }

  private static @Nullable Observation observe(Path root, Path relative, boolean checkDirectories)
      throws IOException {
    requireRelative(relative);
    if (caseVariant(relative)) return null;
    var entries = new ArrayList<BasicFileAttributes>(relative.getNameCount() + 1);
    var owner = attributes(root, root, true, checkDirectories);
    if (owner == null || !owner.isDirectory()) throw unsafe(relative);
    if (checkDirectories) readableDirectory(root, root);
    entries.add(owner);
    if (relative.toString().isEmpty()) return new Observation(root, relative, entries);
    Path parent = root;
    for (int index = 0; index < relative.getNameCount(); index++) {
      var name = relative.getName(index).toString();
      boolean reserved = reservedDirectory(relative, index, name);
      // A lookup can resolve a wrong-case alias on some volumes. Require the exact listed name.
      if (reserved && !containsExact(root, parent, name, checkDirectories)) return null;
      // The path supplies names, while the site root supplies the filesystem.
      var entry = parent.resolve(name);
      boolean directory = reserved || index < relative.getNameCount() - 1;
      var seen = observeEntry(root, relative, entry, reserved, directory, checkDirectories);
      if (seen == null) return null;
      entries.add(seen);
      parent = entry;
    }
    return new Observation(root, relative, entries);
  }

  private static void requireRelative(Path relative) throws IOException {
    if (relative.isAbsolute()
        || !relative.normalize().equals(relative)
        || relative.startsWith(".."))
      throw new IOException("Path is outside the site: " + relative);
  }

  private static @Nullable BasicFileAttributes observeEntry(
      Path root,
      Path relative,
      Path entry,
      boolean listed,
      boolean directory,
      boolean checkDirectories)
      throws IOException {
    var seen = attributes(root, entry, directory, checkDirectories);
    if (seen == null) {
      // A reserved folder that was listed and then disappeared changed during the walk.
      if (listed) throw unsafe(relative);
      return null;
    }
    // A held action names the folder that was swapped, so that the person can put it back.
    if (directory && seen.isSymbolicLink() && WorldFolder.holding(root))
      throw WorldFolder.swapped(root.relativize(entry));
    if (seen.isSymbolicLink() || (directory && !seen.isDirectory())) throw unsafe(relative);
    if (checkDirectories && seen.isDirectory()) readableDirectory(root, entry);
    return seen;
  }

  private static boolean reservedDirectory(Path relative, int index, String name) {
    return (index == 0 && name.equals("data"))
        || (index == 1
            && relative.getName(0).toString().equals("data")
            && reservedDataFolder(name));
  }

  private static boolean reservedDataFolder(String name) {
    return name.equals("solved") || name.equals("stores");
  }

  private static void readableDirectory(Path root, Path directory) throws IOException {
    if (!WorldFiles.isReadable(directory) || !WorldFiles.isExecutable(directory))
      throw new ReadFailure(root.relativize(directory), true, null);
  }

  private static boolean containsExact(Path root, Path parent, String name, boolean checked)
      throws IOException {
    try (var entries = WorldFiles.newDirectoryStream(parent)) {
      for (var entry : entries) if (entry.getFileName().toString().equals(name)) return true;
      return false;
    } catch (WorldFolder.Swapped swapped) {
      throw swapped;
    } catch (IOException | DirectoryIteratorException failure) {
      if (checked) throw new ReadFailure(root.relativize(parent), true, failure);
      throw failure;
    }
  }

  private static @Nullable BasicFileAttributes attributes(
      Path root, Path path, boolean folder, boolean checked) throws IOException {
    try {
      return WorldFiles.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    } catch (NoSuchFileException missing) {
      return null;
    } catch (WorldFolder.Swapped swapped) {
      throw swapped;
    } catch (IOException failure) {
      if (checked) throw new ReadFailure(root.relativize(path), folder, failure);
      throw failure;
    }
  }

  public static boolean sameIdentity(BasicFileAttributes before, BasicFileAttributes after) {
    if (before.isDirectory() != after.isDirectory()
        || before.isRegularFile() != after.isRegularFile()
        || before.isSymbolicLink() != after.isSymbolicLink()) return false;
    if (before.fileKey() != null && after.fileKey() != null)
      return before.fileKey().equals(after.fileKey());
    return before.size() == after.size()
        && before.lastModifiedTime().equals(after.lastModifiedTime());
  }

  private static IOException unsafe(Path relative) {
    return new IOException(
        "Cannot safely access " + relative + ". It may be a link or have changed.");
  }

  public static byte @Nullable [] readBytes(Path root, Path relative, long maximum)
      throws IOException {
    var file = observe(root, relative);
    return file == null ? null : file.readBytes(maximum);
  }

  @FunctionalInterface
  public interface Reader<T extends @Nullable Object> {
    T read(InputStream input) throws IOException;
  }

  public static final class Observation {
    private final Path root;
    private final Path relative;
    private final List<BasicFileAttributes> entries;

    private Observation(Path root, Path relative, List<BasicFileAttributes> entries) {
      this.root = root;
      this.relative = relative;
      this.entries = entries;
    }

    public BasicFileAttributes attributes() {
      return entries.getLast();
    }

    public void verify() throws IOException {
      var after = observe(root, relative);
      if (after == null) throw unsafe(relative);
      for (int i = 0; i < entries.size(); i++)
        if (!sameIdentity(entries.get(i), after.entries.get(i))) throw unsafe(relative);
    }

    public <T extends @Nullable Object> T read(Reader<T> reader) throws IOException {
      if (!attributes().isRegularFile()) throw unsafe(relative);
      verify();
      try (var input =
          WorldFiles.newInputStream(root.resolve(relative), LinkOption.NOFOLLOW_LINKS)) {
        var result = reader.read(input);
        verify();
        return result;
      }
    }

    public byte[] readBytes(long maximum) throws IOException {
      if (maximum < 0) throw new IllegalArgumentException("Negative read limit");
      var size = attributes().size();
      if (size > Math.min(Integer.MAX_VALUE - 8L, maximum))
        throw new IOException(relative + " is too large to read.");
      return read(input -> {
        var bytes = new byte[(int) size];
        if (input.readNBytes(bytes, 0, bytes.length) != size || input.read() != -1)
          throw unsafe(relative);
        return bytes;
      });
    }
  }
}
