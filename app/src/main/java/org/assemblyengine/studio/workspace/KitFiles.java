package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.contracts.LibraryStore;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// The `.aekit` files a builder can open: the site's own, and those of the libraries its lock
/// names. A library's files are fixed by its fingerprint, so those open read-only.
final class KitFiles {
  private static final String ENDING = ".aekit";
  private static final int MAX_DEPTH = 8;

  private KitFiles() {}

  /// @param file the file, relative to the site
  /// @param shownPath how Studio names it: a library's file as the library's id, a colon and its
  ///   path under the library's data
  /// @param readOnly why it takes no painting, or null when it does
  record Entry(Path file, String shownPath, @Nullable String readOnly) {}

  static boolean isKit(Path file) {
    var name = file.getFileName();
    return name != null && name.toString().endsWith(ENDING);
  }

  /// The site's own kits, then those of its locked libraries, each in path order.
  static List<Entry> list(Path root) throws IOException {
    return list(SiteScope.legacy(root));
  }

  static List<Entry> list(SiteScope scope) throws IOException {
    var root = scope.root();
    var entries = new ArrayList<Entry>();
    if (scope.world() != null) scope.checkCurrent();
    var owner = root.resolve(scope.dataOwner());
    for (var file : walk(root, owner)) {
      if (visible(scope, file)) entries.add(listed(root, file));
    }
    for (var folder : LibraryStore.folders(root, scope.world() != null).values()) {
      var data = folder.resolve("data");
      if (scope.world() != null && !worldDirectory(root, data)) continue;
      if (Files.isDirectory(data))
        for (var file : walk(root, data))
          if (scope.world() == null || visible(scope, file)) entries.add(describe(root, file));
    }
    return entries;
  }

  private static boolean visible(SiteScope scope, Path file) {
    return scope.world() == null
        ? !file.toString().startsWith(".")
        : DesignFiles.isKit(scope.root(), file, scope.dataOwner());
  }

  private static boolean worldDirectory(Path root, Path folder) {
    try {
      var directory = SitePath.observe(root, root.relativize(folder));
      return directory != null && directory.attributes().isDirectory();
    } catch (IOException unavailable) {
      return false;
    }
  }

  /// The listed kit that a design names `kit`: `library:path` under a locked library's `data`, and
  /// otherwise a path under the site's own.
  static Optional<Entry> named(SiteScope scope, String kit) throws IOException {
    return list(scope).stream().filter(entry -> kit.equals(written(scope, entry))).findFirst();
  }

  /// The text a design writes for a listed kit, or null when no design can name it.
  private static @Nullable String written(SiteScope scope, Entry entry) {
    var file = entry.file();
    // The site's own list leaves out every dot folder, so only a library's file starts with one.
    if (file.startsWith(".ae") || file.startsWith(".ae-world")) return entry.shownPath();
    return localName(scope, file).orElse(null);
  }

  static Optional<String> localName(SiteScope scope, Path file) {
    var data = scope.dataOwner().resolve("data");
    return file.startsWith(data) && !file.equals(data)
        ? Optional.of(shown(data.relativize(file)))
        : Optional.empty();
  }

  /// Where the file a design names `kit` would be, relative to the site, or empty when it names a
  /// library the site doesn't lock. It says nothing of whether the file is there, or listed.
  static Optional<Path> at(SiteScope scope, String kit) {
    int colon = kit.indexOf(':');
    var root = scope.root();
    if (colon < 0) return Optional.of(scope.dataOwner().resolve("data").resolve(kit));
    return Optional.ofNullable(
            LibraryStore.folders(root, scope.world() != null).get(kit.substring(0, colon)))
        .map(folder -> root.relativize(folder).resolve("data").resolve(kit.substring(colon + 1)));
  }

  /// One of the site's own names for a kit. A link may lead into a library, so the file it leads to
  /// decides whether the kit takes painting.
  private static Entry listed(Path root, Path file) throws IOException {
    var real = root.resolve(file).toRealPath();
    return new Entry(file, shown(file), LibraryStore.readOnlyReason(root.toRealPath(), real));
  }

  /// How the file at `relative`, a path inside the site with no link left in it, opens.
  static Entry describe(Path root, Path relative) {
    var file = root.resolve(relative);
    var library = LibraryStore.libraryOf(root, file);
    var shown =
        library == null
            ? shown(relative)
            : library + ":" + shown(relative.subpath(4, relative.getNameCount()));
    return new Entry(relative, shown, LibraryStore.readOnlyReason(root, file));
  }

  private static String shown(Path relative) {
    return relative.toString().replace('\\', '/');
  }

  private static List<Path> walk(Path root, Path from) throws IOException {
    try (Stream<Path> walk = Files.walk(from, MAX_DEPTH)) {
      return walk.filter(Files::isRegularFile)
          .filter(KitFiles::isKit)
          .map(root::relativize)
          .sorted()
          .toList();
    }
  }
}
