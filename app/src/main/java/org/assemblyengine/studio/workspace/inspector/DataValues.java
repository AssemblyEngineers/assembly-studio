package org.assemblyengine.studio.workspace.inspector;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.contracts.LibraryStore;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// How a data file is written in a design and where that leads, as the engine reads it: a path is
/// under `data/` of the site, or of the library that holds the design file, and `library:path` is
/// under `data/` of a locked library. No link is followed, and nothing under `data/solved` or
/// `data/stores` can be named.
final class DataValues {
  private static final Pattern PATH =
      Pattern.compile(
          "[a-z][a-z0-9_]*+(?:\\.[a-z0-9_]++)?+(?:/[a-z][a-z0-9_]*+(?:\\.[a-z0-9_]++)?+)*+");
  private static final Pattern LIBRARY =
      Pattern.compile("[a-z][a-z0-9_]*+(?:\\.[a-z][a-z0-9_]*+)*+");

  /// Where a value leads: the file, relative to the site, when there is one, and what is wrong.
  record Target(Optional<Path> file, Optional<String> problem) {}

  /// A value, or why a chosen file has none.
  record Named(Optional<String> value, Optional<String> refusal) {}

  private final Path root;
  private final SiteScope scope;
  private final Map<String, Path> libraries;
  private final Path holder;

  /// @param root the site's folder
  /// @param design the design file whose settings are read, relative to the site
  DataValues(Path root, Path design) {
    this(SiteScope.legacy(root), design, LibraryStore.folders(root));
  }

  /// @param libraries each locked library's id and folder, as [LibraryStore#folders] read them
  DataValues(SiteScope scope, Path design, Map<String, Path> libraries) {
    this.scope = scope;
    this.root = scope.root();
    this.libraries = libraries;
    holder = holder(design, root.resolve(scope.dataOwner()));
  }

  /// The folder a value that names no library is read from.
  Path folder() {
    return holder;
  }

  /// The folder whose `data` a path with no library stands under: a library's own, when its design
  /// file is read, and the site otherwise.
  private Path holder(Path design, Path owner) {
    for (var folder : libraries.values())
      if (root.resolve(design).startsWith(folder)) return folder;
    return owner;
  }

  /// The values the setting can take from the files that are there: its own, then each library's.
  List<String> list(boolean kits) throws IOException {
    if (scope.world() != null) scope.checkCurrent();
    var values = new ArrayList<>(under(holder, "", kits));
    for (var library : libraries.entrySet())
      if (!library.getValue().equals(holder))
        values.addAll(under(library.getValue(), library.getKey() + ":", kits));
    return values;
  }

  private List<String> under(Path folder, String prefix, boolean kits) throws IOException {
    var data = folder.resolve("data");
    var found = new ArrayList<String>();
    if (scope.world() != null && SitePath.observe(root, root.relativize(data)) == null)
      return found;
    if (!Files.isDirectory(data, LinkOption.NOFOLLOW_LINKS)) return found;
    Files.walkFileTree(
        data,
        new SimpleFileVisitor<>() {
          @Override
          public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
            return data.equals(dir.getParent()) && reserved(dir.getFileName().toString())
                ? FileVisitResult.SKIP_SUBTREE
                : FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
            var path = data.relativize(file).toString().replace('\\', '/');
            if (attributes.isRegularFile()
                && PATH.matcher(path).matches()
                && (!kits || path.endsWith(".aekit"))
                && eligible(file)) found.add(prefix + path);
            return FileVisitResult.CONTINUE;
          }

          // A file or folder that can't be read, or has gone, leaves out only itself.
          @Override
          public FileVisitResult visitFileFailed(Path file, IOException unreadable) {
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult postVisitDirectory(Path dir, IOException unreadable) {
            return FileVisitResult.CONTINUE;
          }
        });
    found.sort(null);
    return found;
  }

  /// A kit is still a kit in a general data-file setting. Apply the same link and visibility checks
  /// as the editor, even if the file changed after inspection.
  private boolean eligible(Path file) {
    return scope.world() == null
        || !file.toString().endsWith(".aekit")
        || DesignFiles.isKit(root, root.relativize(file), scope.dataOwner());
  }

  private static boolean reserved(String folder) {
    return folder.equals("solved") || folder.equals("stores");
  }

  /// Where `value` leads and what the engine would refuse in it.
  Target resolve(String value, boolean kit) {
    int colon = value.indexOf(':');
    var library = colon < 0 ? null : value.substring(0, colon);
    var path = value.substring(colon + 1);
    if (library != null && !LIBRARY.matcher(library).matches() || !PATH.matcher(path).matches())
      return problem("Not a data path. Write one such as kits/plain.aekit.");
    var folder = library == null ? holder : libraries.get(library);
    if (folder == null) return problem("The site locks no library named " + library + ".");
    int slash = path.indexOf('/');
    if (slash > 0 && reserved(path.substring(0, slash)))
      return problem("A setting can’t name a file under data/solved or data/stores.");
    var file = folder.resolve("data").resolve(path);
    if (scope.world() != null) {
      try {
        scope.checkCurrent();
        if (SitePath.observe(root, root.relativize(file)) == null)
          return problem("No file at this path.");
      } catch (IOException unreadable) {
        return problem("No file at this path.");
      }
    }
    if (!plainFile(folder, file)) return problem("No file at this path.");
    var relative = Optional.of(root.relativize(file));
    if (kit && !path.endsWith(".aekit"))
      return new Target(relative, Optional.of("A kit setting takes only a .aekit file."));
    return new Target(relative, Optional.empty());
  }

  private static Target problem(String reason) {
    return new Target(Optional.empty(), Optional.of(reason));
  }

  /// Whether `file` is a file below `folder` under this very spelling, reached through no link.
  private boolean plainFile(Path folder, Path file) {
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return false;
    var below = folder.relativize(file);
    var walked = folder;
    for (var part : below) {
      walked = walked.resolve(part);
      if (Files.isSymbolicLink(walked)) return false;
    }
    try {
      return file.toRealPath(LinkOption.NOFOLLOW_LINKS).endsWith(below) && eligible(file);
    } catch (IOException gone) {
      return false;
    }
  }

  /// The value a design writes for `chosen`, a file picked with the system's chooser.
  Named name(Path chosen, boolean kit) {
    Path real;
    Path site;
    try {
      real = chosen.toRealPath();
      site = root.toRealPath();
    } catch (IOException gone) {
      return refused("No file at " + chosen + ".");
    }
    var value = value(holder, "", real);
    for (var library : libraries.entrySet()) {
      if (value != null) break;
      value = value(library.getValue(), library.getKey() + ":", real);
    }
    if (value == null)
      return refused(
          real.startsWith(site)
              ? "A setting can name only a file under this site’s data folder."
              : "That file is outside this site. Studio copies no file into a site, so put it"
                  + " under data/ first.");
    var target = resolve(value, kit);
    return target.problem().isPresent()
        ? new Named(Optional.empty(), target.problem())
        : new Named(Optional.of(value), Optional.empty());
  }

  private static @Nullable String value(Path folder, String prefix, Path real) {
    try {
      var data = folder.toRealPath().resolve("data");
      return real.startsWith(data) && !real.equals(data)
          ? prefix + data.relativize(real).toString().replace('\\', '/')
          : null;
    } catch (IOException absent) {
      return null;
    }
  }

  private static Named refused(String reason) {
    return new Named(Optional.empty(), Optional.of(reason));
  }
}
