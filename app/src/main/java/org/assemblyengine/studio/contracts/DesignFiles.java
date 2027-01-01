package org.assemblyengine.studio.contracts;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import org.jspecify.annotations.Nullable;

/// Files of a site that Studio writes whole, through a temporary file moved over the target.
///
/// The move keeps the temporary file's mode. `Files.createTempFile` makes a file readable by its
/// owner only, so a design file written through one would end up unlike the rest of the site.
public final class DesignFiles {
  private static final Path LIBRARIES = Path.of(".ae", "libraries");

  private DesignFiles() {}

  /// A design name has a stem before its extension. The site's .ae directory has none.
  public static boolean hasDesignName(Path path) {
    return path.toString().endsWith(".ae") && !path.endsWith(".ae");
  }

  /// The site block and locked libraries cannot hold a new site element.
  public static boolean acceptsElements(Path path) {
    var normalized = path.normalize();
    return !normalized.isAbsolute()
        && !normalized.startsWith("..")
        && hasDesignName(normalized)
        && !normalized.equals(Path.of("site.ae"))
        && !normalized.startsWith(Path.of(".ae", "libraries"));
  }

  /// A world drawing uses a physical path in the selected assembly. A nested design may share a
  /// header's basename, so test the full path in that scope.
  public static boolean acceptsElements(Path path, @Nullable Path assembly) {
    if (assembly == null) return acceptsElements(path);
    if (!path.normalize().equals(path) || !path.startsWith(assembly) || path.equals(assembly))
      return false;
    var local = assembly.relativize(path);
    if (local.getName(0).toString().equalsIgnoreCase("assembly.ae")
        || local.getName(0).toString().equalsIgnoreCase("data")) return false;
    for (var part : local) if (part.toString().startsWith(".")) return false;
    return acceptsElements(local);
  }

  /// Whether the engine reads the file at `file`, a path relative to `site`, as a kit (R-LSP-178):
  /// an `.aekit` among the data files of the site or of a locked library, outside the solver's
  /// stores and the solved files. Such a file is opened with the language server as a design file
  /// is. The server refuses any other, and a document it refused never gets the version a design
  /// check waits for.
  public static boolean isKit(Path site, Path file) {
    return isKit(site, file, null);
  }

  /// World kit names are physical paths below the inspected assembly or a locked world library.
  public static boolean isKit(Path site, Path file, @Nullable Path assembly) {
    var path = file.normalize();
    if (assembly != null && !path.equals(file)) return false;
    if (!path.toString().endsWith(".aekit")) return false;
    var below = assembly == null ? below(site, path) : worldDocument(site, path, assembly);
    if (below == null || below.getNameCount() < 2 || !below.startsWith("data")) return false;
    // Another spelling of a reserved folder is refused as the folder itself is.
    var folder = below.getName(1).toString();
    boolean reserved =
        below.getNameCount() > 2
            && (folder.equalsIgnoreCase("solved")
                || (assembly != null || below.equals(path)) && folder.equalsIgnoreCase("stores"));
    return !reserved;
  }

  /// A locked library's source is an explicit read-only navigation target, never an assembly file.
  public static boolean isWorldLibraryDesign(Path root, Path file) {
    if (!file.startsWith(Path.of(".ae-world", "libraries"))
        || file.getNameCount() < 4
        || !file.normalize().equals(file)
        || !file.toString().endsWith(".ae")) return false;
    var below = worldDocument(root, file, null);
    return below != null && !below.getName(0).toString().equalsIgnoreCase("data");
  }

  private static @Nullable Path worldDocument(Path root, Path path, @Nullable Path assembly) {
    if (path.isAbsolute()) return null;
    Path owner;
    if (assembly != null && path.startsWith(assembly)) owner = assembly;
    else if (path.startsWith(Path.of(".ae-world", "libraries")) && path.getNameCount() >= 4) {
      owner = path.subpath(0, 3);
      if (!LibraryStore.folders(root, true).containsValue(root.resolve(owner))) return null;
    } else return null;
    var local = owner.relativize(path);
    for (var part : local) if (part.toString().startsWith(".")) return null;
    try {
      var file = SitePath.observe(root, path);
      if (file == null || !file.attributes().isRegularFile()) return null;
      var physical = root.resolve(path);
      SitePath.requireSingleLink(physical, physical);
      if (!physical.toRealPath(LinkOption.NOFOLLOW_LINKS).toString().equals(physical.toString()))
        return null;
    } catch (IOException unavailable) {
      return null;
    }
    return local;
  }

  /// Whether the engine takes the text of the file at `file`, a path relative to `site`, as a
  /// design file: `site.ae`, or an `.ae` with no folder above it that starts with a dot and, at the
  /// top, no `data`. In a locked library the same holds below the library's folder. A file that is
  /// there has to be named as the disk names it.
  public static boolean isDesign(Path site, Path file) {
    var path = file.normalize();
    if (!hasDesignName(path) || otherCase(site, path)) return false;
    var below = below(site, path);
    if (below == null) return false;
    if (below.getNameCount() == 1) return true;
    if (below.getName(0).toString().equalsIgnoreCase("data")) return false;
    for (int i = 0; i < below.getNameCount() - 1; i++)
      if (below.getName(i).toString().startsWith(".")) return false;
    return true;
  }

  /// Whether `path` reaches a file under another spelling than its own, as a disk that ignores case
  /// lets it. The engine lists designs by their names on disk.
  private static boolean otherCase(Path site, Path path) {
    try {
      return !site.resolve(path).toRealPath(LinkOption.NOFOLLOW_LINKS).endsWith(path);
    } catch (IOException absent) {
      // A file not yet written has only the name it is given.
      return false;
    }
  }

  /// Whether `file`, relative to a site, is in its store of libraries, where what the engine takes
  /// follows `ae.lock`.
  public static boolean inLibraryStore(Path file) {
    return file.normalize().startsWith(LIBRARIES)
        || file.normalize().startsWith(Path.of(".ae-world", "libraries"));
  }

  /// `path` below the site, or below the folder of the locked library that holds it. Null when the
  /// engine takes no such path: outside the site, through a link, or in the store of libraries and
  /// in none that the lock names.
  private static @Nullable Path below(Path site, Path path) {
    if (path.isAbsolute() || path.startsWith("..") || path.toString().isEmpty()) return null;
    Path library = null;
    if (path.startsWith(LIBRARIES)) {
      if (path.getNameCount() < 4 || LibraryStore.libraryFolderOf(site, path) == null) return null;
      library = path.subpath(0, 3);
    }
    var walked = site;
    for (int i = 0; i < path.getNameCount(); i++) {
      walked = walked.resolve(path.getName(i));
      // A library's own folder may be a link, as the engine allows.
      boolean libraryFolder = library != null && i == 2;
      if (!libraryFolder && Files.isSymbolicLink(walked)) return null;
    }
    return library == null ? path : library.relativize(path);
  }

  /// Creates an empty temporary file beside `target` with the mode any new file gets.
  ///
  /// @param prefix the start of the temporary file's name, so a crash that leaves one is
  ///   recognizable
  /// @throws IOException if the file cannot be created
  public static Path temporaryBeside(Path target, String prefix) throws IOException {
    var folder = Objects.requireNonNull(target.getParent());
    while (true) {
      var temporary =
          folder.resolve(
              prefix + Long.toUnsignedString(ThreadLocalRandom.current().nextLong(), 36) + ".tmp");
      try {
        // No attributes, so the system applies the umask as it does to a plain new file.
        return Files.createFile(temporary);
      } catch (FileAlreadyExistsException taken) {
        // Another file has the name; draw another.
      }
    }
  }

  /// Gives `temporary` the mode `target` has, once its bytes are written, so replacing a file keeps
  /// its mode. A missing target leaves the new file's mode as it is.
  ///
  /// @throws IOException if the mode cannot be read or set
  public static void keepMode(Path temporary, Path target) throws IOException {
    try {
      Files.setPosixFilePermissions(temporary, Files.getPosixFilePermissions(target));
    } catch (NoSuchFileException | UnsupportedOperationException ignored) {
      // A missing target, or a filesystem without POSIX permissions, has no mode to keep.
    }
  }
}
