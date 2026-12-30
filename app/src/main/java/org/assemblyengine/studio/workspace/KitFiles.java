package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.assemblyengine.studio.contracts.LibraryStore;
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
    var entries = new ArrayList<Entry>();
    for (var file : walk(root, root))
      if (!file.toString().startsWith(".")) entries.add(listed(root, file));
    for (var folder : LibraryStore.folders(root).values()) {
      var data = folder.resolve("data");
      if (Files.isDirectory(data))
        for (var file : walk(root, data)) entries.add(describe(root, file));
    }
    return entries;
  }

  /// The listed kit that a design names `kit`: `library:path` under a locked library's `data`, and
  /// otherwise a path under the site's own.
  static Optional<Entry> named(Path root, String kit) throws IOException {
    return list(root).stream().filter(entry -> kit.equals(written(entry))).findFirst();
  }

  /// The text a design writes for a listed kit, or null when no design can name it.
  private static @Nullable String written(Entry entry) {
    var file = entry.file();
    // The site's own list leaves out every dot folder, so only a library's file starts with one.
    if (file.startsWith(".ae")) return entry.shownPath();
    return file.startsWith("data") && file.getNameCount() > 1
        ? shown(file.subpath(1, file.getNameCount()))
        : null;
  }

  /// Where the file a design names `kit` would be, relative to the site, or empty when it names a
  /// library the site doesn't lock. It says nothing of whether the file is there, or listed.
  static Optional<Path> at(Path root, String kit) {
    int colon = kit.indexOf(':');
    if (colon < 0) return Optional.of(Path.of("data").resolve(kit));
    return Optional.ofNullable(LibraryStore.folders(root).get(kit.substring(0, colon)))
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
