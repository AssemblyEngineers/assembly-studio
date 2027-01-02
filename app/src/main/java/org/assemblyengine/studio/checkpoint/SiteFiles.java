package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileVisitResult;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.contracts.WorldFiles;
import org.jspecify.annotations.Nullable;

/// Which files of a site a checkpoint covers, and how they are found.
///
/// Design files have names ending in `.ae`, `site.ae` included, except anything under a folder
/// whose name starts with a dot and anything under `data/` at the root. A link is never followed
/// and never copied. A component may separately declare a store directory under `.ae/` to be copied
/// as data. All files under `data/solved/` and `data/stores/` are covered independently of
/// declarations or design text, and so is every kit file under `data/`: `ae fmt` rewrites those
/// whether or not a design names them. A kit that cannot be held is named instead (see
/// [LeftAlone]).
///
/// A Mac finds a file whatever case or Unicode form it is asked for in, so a covered file is there
/// only when the file system spells it the way it is asked for (see [#spelled]).
///
/// Which data files a design file names depends on the members its kinds declare as data files, and
/// the kinds come from extensions that Studio does not load. So the data files are found by what
/// the language guarantees: top-level block members name data files with path strings. Each path
/// segment is a `Name` with an optional dot and extension. Any string value of a top-level member
/// with that shape that names a regular file under `data/` counts. A string that only looks like
/// such a path and names a real file is kept as well, which costs a copy and nothing else.
public final class SiteFiles {
  private static final String DATA = "data";
  private static final String STORES = ".ae/";
  private static final String KIT = ".aekit";

  // The depth the kit picker walks.
  private static final int MAX_KIT_NAMES = 8;
  static final int MAX_KITS = 10_000;

  private static final Pattern STORE_DIRECTORY = Pattern.compile("[a-zA-Z0-9_.-]*[a-zA-Z0-9_-]");

  private static final Pattern DATA_PATH =
      Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z0-9_]+)?(/[a-z][a-z0-9_]*(\\.[a-z0-9_]+)?)*");

  /// A design file over this size is not scanned for data file names, so a huge file cannot fill
  /// the heap; the Engine refuses far smaller ones.
  private static final long MAX_SCAN_BYTES = 64L * 1024 * 1024;

  private SiteFiles() {}

  /// Refuses prospective edits outside the exact files a checkpoint can restore. Existing data must
  /// already be named before the edit; newly created data must be named by the resulting design, so
  /// reject can identify and delete it. Null values denote removed documents. Paths have already
  /// been confined by the caller. This method performs blocking disk reads.
  public static void requireCheckpointCoverage(
      Path site, Map<String, @Nullable String> replacements) throws IOException {
    requireCheckpointCoverage(site, replacements, false);
  }

  /// A world proposal is checked in assembly-relative names. Neither header can supply a data
  /// reference, and a relocated legacy design is already present under its physical name.
  public static void requireAssemblyCoverage(
      Path assembly, Map<String, @Nullable String> replacements) throws IOException {
    requireCheckpointCoverage(assembly, replacements, true);
  }

  public static boolean rawDataPath(String path) {
    return path.startsWith("data/")
        && !path.equals("data/solved")
        && !path.equals("data/stores")
        && !solveData(path)
        && DATA_PATH.matcher(path.substring("data/".length())).matches();
  }

  private static void requireCheckpointCoverage(
      Path site, Map<String, @Nullable String> replacements, boolean assembly) throws IOException {
    if (!validateReplacementPaths(site, replacements)) return;
    var designs = designFiles(site);
    if (assembly) designs = designs.stream().filter(path -> !path.equals("assembly.ae")).toList();
    var namedBefore = new TreeSet<>(namedData(site, designs, dataFiles(site)));
    var namedAfter = prospectiveData(site, designs, replacements);
    for (var entry : replacements.entrySet()) {
      var path = entry.getKey();
      if (designPath(path)) continue;
      var relative = Path.of(path);
      SitePath.requireWritable(site, relative);
      boolean existing = SitePath.observe(site, relative) != null;
      if (!path.startsWith(DATA + "/")
          || (existing
              ? !namedBefore.contains(path)
              : entry.getValue() != null && !namedAfter.contains(path)))
        throw outsideCoverage(path);
    }
  }

  private static boolean validateReplacementPaths(
      Path site, Map<String, @Nullable String> replacements) throws IOException {
    boolean touchesData = false;
    for (var path : replacements.keySet()) {
      inside(site, path);
      if (designPath(path)) continue;
      if (solveData(path))
        throw new IOException(path + " belongs to a solve. Review the solver result instead.");
      if (!path.startsWith(DATA + "/")) throw outsideCoverage(path);
      touchesData = true;
    }
    return touchesData;
  }

  private static IOException outsideCoverage(String path) {
    return new IOException(
        path
            + " is outside checkpoint coverage. Proposed edits support "
            + ".ae design files and only the data files they name.");
  }

  private static TreeSet<String> prospectiveData(
      Path site, List<String> designs, Map<String, @Nullable String> replacements)
      throws IOException {
    var prospective = new LinkedHashMap<String, @Nullable String>();
    for (var path : designs) {
      if (replacements.containsKey(path)) prospective.put(path, replacements.get(path));
      else {
        var text = scanText(site, path);
        if (text != null) prospective.put(path, text);
      }
    }
    for (var entry : replacements.entrySet())
      if (designPath(entry.getKey())) prospective.put(entry.getKey(), entry.getValue());
    var namedAfter = new TreeSet<String>();
    for (var text : prospective.values()) {
      if (text != null && withinScanLimit(text)) dataReferences(text).forEach(namedAfter::add);
    }
    return namedAfter;
  }

  private static boolean withinScanLimit(String text) {
    // Count bytes without allocating a UTF-8 copy, conservatively allowing three bytes
    // for an unpaired surrogate.
    long bytes = 0;
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c < 0x80) bytes++;
      else if (c < 0x800) bytes += 2;
      else if (Character.isHighSurrogate(c)
          && i + 1 < text.length()
          && Character.isLowSurrogate(text.charAt(i + 1))) {
        bytes += 4;
        i++;
      } else bytes += 3;
      if (bytes > MAX_SCAN_BYTES) return false;
    }
    return true;
  }

  static boolean designPath(String path) {
    var file = Path.of(path);
    if (!path.endsWith(".ae") || file.getName(0).toString().equalsIgnoreCase(DATA)) return false;
    for (int i = 0; i < file.getNameCount() - 1; i++)
      if (file.getName(i).toString().startsWith(".")) return false;
    return true;
  }

  /// Returns a canonical, site-relative store directory. Declare `.ae/name` or `.ae/name/nested`
  /// using `/`, without a trailing slash, or the conventional `data/stores/<component id>`. Names
  /// use ASCII letters, digits, `_`, `-` and `.`, and cannot end in a dot. The Engine's
  /// `.ae/components` directory is never a store.
  ///
  /// @throws IllegalArgumentException if the directory is not a supported store path
  public static String checkpointStorePath(@Nullable String directory) {
    if (directory != null
        && directory.matches("data/stores/[a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)*"))
      return directory;
    if (directory == null || !directory.startsWith(STORES))
      throw new IllegalArgumentException(
          "A checkpoint store must be a .ae/ directory or a component under data/stores/: "
              + directory);
    var parts = directory.substring(STORES.length()).split("/", -1);
    if (parts[0].equalsIgnoreCase("components"))
      throw new IllegalArgumentException(
          "The component directory cannot be checkpointed: " + directory);
    // A restore writes what a checkpoint holds, and a locked library is never written.
    if (parts[0].equalsIgnoreCase("libraries"))
      throw new IllegalArgumentException("The library store cannot be checkpointed: " + directory);
    for (var part : parts)
      if (!STORE_DIRECTORY.matcher(part).matches())
        throw new IllegalArgumentException("Not a canonical checkpoint store path: " + directory);
    return directory;
  }

  private static final Pattern SOLVE_DIRECTORY =
      Pattern.compile(
          "data/(?:solved|stores(?:/[a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)*(?:/[a-z][a-z0-9_]*)?)?)");

  static boolean solveDirectory(String path) {
    return SOLVE_DIRECTORY.matcher(path).matches();
  }

  static boolean directoryExists(Path site, String path) throws IOException {
    var attributes = plainAttributes(site, inside(site, path));
    if (attributes == null) return false;
    if (!attributes.isDirectory()) throw new IOException("Not a folder: " + path);
    return true;
  }

  static List<String> solveDirectories(Path site) throws IOException {
    var result = new TreeSet<String>();
    if (directoryExists(site, "data/solved")) result.add("data/solved");
    if (directoryExists(site, "data/stores")) {
      WorldFiles.walkFileTree(
          site.resolve("data/stores"),
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
              var relative = relative(site, dir);
              if (!solveDirectory(relative)) return FileVisitResult.SKIP_SUBTREE;
              result.add(relative);
              return FileVisitResult.CONTINUE;
            }
          });
    }
    return List.copyOf(result);
  }

  static boolean solveData(String path) {
    return path.startsWith("data/solved/") || path.startsWith("data/stores/");
  }

  static boolean kitPath(String path) {
    return path.startsWith(DATA + "/") && path.endsWith(KIT);
  }

  /// The regular files under `data/`, the links there whose names say they are kits, and the links
  /// there to folders, each ending in `/`. All are sorted and none is followed.
  record Data(List<String> files, List<String> kitLinks, List<String> folderLinks) {
    boolean has(String path) {
      return Collections.binarySearch(files, path) >= 0
          || Collections.binarySearch(kitLinks, path) >= 0;
    }
  }

  /// Why each kit among `data` cannot be held, by path. Every other kit in it can be.
  ///
  /// @param named the data files a design names, which are held however deep they lie
  static SortedMap<String, String> unheldKits(Path site, Data data, Set<String> named) {
    var unheld = new TreeMap<String, String>();
    for (var path : data.files()) {
      if (!kitPath(path)) continue;
      var why = whyUnheld(site, path, named.contains(path));
      if (why != null) unheld.put(path, why);
    }
    for (var path : data.kitLinks()) unheld.put(path, LeftAlone.LINK);
    return unheld;
  }

  private static @Nullable String whyUnheld(Path site, String path, boolean named) {
    if (path.indexOf('\\') >= 0) return LeftAlone.BACKSLASH;
    if (!named && path.split("/").length > MAX_KIT_NAMES) return LeftAlone.TOO_DEEP;
    // A name this Java cannot turn into text is not found again under the text.
    return WorldFiles.isReadable(site.resolve(path)) ? null : LeftAlone.UNREADABLE;
  }

  /// Why the kit a checkpoint holds at `path` cannot be read or written there now, or null when it
  /// can, a missing file included.
  static @Nullable String blocked(Path site, String path) throws IOException {
    var names = path.split("/");
    var at = site;
    for (int i = 0; i < names.length; i++) {
      at = at.resolve(names[i]);
      boolean last = i == names.length - 1;
      BasicFileAttributes entry;
      try {
        entry = WorldFiles.readAttributes(at, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      } catch (NoSuchFileException gone) {
        return null;
      } catch (AccessDeniedException denied) {
        return LeftAlone.UNREADABLE;
      }
      if (entry.isSymbolicLink()) return last ? LeftAlone.LINK : LeftAlone.BEHIND_LINK;
      if (last && !entry.isRegularFile()) return LeftAlone.FOLDER_IN_PLACE;
      if (!last && !entry.isDirectory()) return LeftAlone.FILE_IN_PLACE;
    }
    return WorldFiles.isReadable(at) ? null : LeftAlone.UNREADABLE;
  }

  /// Whether a folder stands at `path`, or a file where one of its folders belongs, so that there
  /// is no file of that name.
  static boolean displaced(Path site, String path) throws IOException {
    var why = blocked(site, path);
    return LeftAlone.FOLDER_IN_PLACE.equals(why) || LeftAlone.FILE_IN_PLACE.equals(why);
  }

  /// @throws IOException if there are more kits than a checkpoint takes in
  static void requireKitRoom(long kits) throws IOException {
    if (kits > MAX_KITS)
      throw new IOException(
          String.format(
              Locale.ROOT,
              "data holds more than %,d kit files, too many for a checkpoint to take in. Move some"
                  + " out of data, then try again.",
              MAX_KITS));
  }

  /// The path of the entry at `path` as the file system spells it, or empty when there is none.
  /// Links are followed, so ask only about a path that holds none.
  static Optional<String> spelling(Path root, String path) throws IOException {
    try {
      var base = WorldFiles.toRealPath(root);
      return Optional.of(relative(base, WorldFiles.toRealPath(inside(base, path))));
    } catch (NoSuchFileException gone) {
      return Optional.empty();
    }
  }

  /// Whether the site has an entry at `path` spelled that way. Below a component store, only the
  /// names under the store's own folder count.
  public static boolean spelled(Path root, String path) throws IOException {
    var found = spelling(root, path);
    return found.isPresent() && below(found.get()).equals(below(path));
  }

  /// The names of `path` below a component store's folder, or the whole of any other path.
  static String below(String path) {
    if (!path.startsWith(STORES)) return path;
    int folder = path.indexOf('/', STORES.length());
    return folder < 0 ? path : path.substring(folder);
  }

  /// Whether a checkpoint may list `path` with its data files. A kit may have any name, since no
  /// design has to name it. A name that differs only in case from one a design could name is listed
  /// too: a disk that ignores case holds it as that file, so it is copied before it is replaced.
  static boolean namedDataPath(String path) {
    if (solveData(path) || kitPath(path)) return true;
    var plain = path.toLowerCase(Locale.ROOT);
    return path.startsWith(DATA + "/")
        && (plain.endsWith(KIT) || DATA_PATH.matcher(plain.substring(DATA.length() + 1)).matches());
  }

  static boolean dataLike(String path) {
    return path.startsWith(DATA + "/") || path.startsWith(STORES);
  }

  public static boolean extensionStore(String path) {
    return path.startsWith(STORES) || path.startsWith(".ae-world/studio/");
  }

  /// A private store must be reviewed with its checkpoint. An assembly can itself be named data, so
  /// even a path beginning with data/data has no fixed meaning without the scope.
  public static boolean requiresWholeCheckpoint(String path, @Nullable String assembly) {
    if (assembly == null) return path.startsWith(STORES) || path.startsWith("data/stores/");
    return path.startsWith(".ae-world/") || path.startsWith(assembly + "/data/stores/");
  }

  static List<String> storePaths(List<String> directories) {
    var sorted = new TreeSet<String>();
    for (var directory : directories) sorted.add(checkpointStorePath(directory));
    return List.copyOf(sorted);
  }

  /// The closest declaration covering a file, never one of the declared directories itself.
  static @Nullable String coveringStore(List<String> directories, String path) {
    return directories.contains(path) ? null : enclosingStore(directories, path);
  }

  private static @Nullable String enclosingStore(List<String> directories, String path) {
    for (int i = directories.size() - 1; i >= 0; i--) {
      var directory = directories.get(i);
      if (path.startsWith(directory)
          && path.length() > directory.length()
          && path.charAt(directory.length()) == '/') return directory;
    }
    return null;
  }

  /// Every regular file under a declared store, sorted. Missing store directories are empty; links
  /// anywhere in a declared subtree are an error, not missing files.
  static List<String> storeFiles(Path site, List<String> directories) throws IOException {
    var found = new TreeSet<String>();
    for (var directory : directories) {
      var root = inside(site, directory);
      var attributes = plainAttributes(site, root);
      if (attributes == null) continue;
      if (!attributes.isDirectory())
        throw new IOException("Not a checkpoint store directory: " + directory);
      if (enclosingStore(directories, directory) != null) continue;
      WorldFiles.walkFileTree(
          root,
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
                throws IOException {
              var path = relative(site, file);
              if (attributes.isSymbolicLink())
                throw new IOException("Symbolic link in checkpoint store: " + path);
              if (attributes.isRegularFile()) {
                inside(site, path);
                found.add(path);
              }
              return FileVisitResult.CONTINUE;
            }
          });
    }
    return List.copyOf(found);
  }

  /// Rejects links in any component of a path, even if they point back into the site.
  private static @Nullable BasicFileAttributes plainAttributes(Path root, Path target)
      throws IOException {
    var entry = SitePath.observe(root, root.relativize(target));
    return entry == null ? null : entry.attributes();
  }

  /// True for a regular file and false for a missing one. Restores must not replace or delete
  /// directories, special files, or aliases.
  static boolean regularFile(Path root, Path target) throws IOException {
    var attributes = plainAttributes(root, target);
    if (attributes == null) return false;
    if (!attributes.isRegularFile())
      throw new IOException("Not a regular checkpoint file: " + root.relativize(target));
    return true;
  }

  /// The design files under `site`, sorted.
  static List<String> designFiles(Path site) throws IOException {
    var found = new TreeSet<String>();
    WorldFiles.walkFileTree(
        site,
        new SimpleFileVisitor<>() {
          @Override
          public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
            if (dir.equals(site)) return FileVisitResult.CONTINUE;
            var name = dir.getFileName().toString();
            if (name.startsWith(".")) return FileVisitResult.SKIP_SUBTREE;
            if (name.equalsIgnoreCase(DATA) && site.equals(dir.getParent()))
              return FileVisitResult.SKIP_SUBTREE;
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
            if (attributes.isRegularFile() && file.getFileName().toString().endsWith(".ae"))
              found.add(relative(site, file));
            return FileVisitResult.CONTINUE;
          }
        });
    return List.copyOf(found);
  }

  /// Every regular file under `site/data`, as `data/...`, sorted.
  static List<String> dataFiles(Path site) throws IOException {
    return data(site).files();
  }

  static Data data(Path site) throws IOException {
    var files = new TreeSet<String>();
    var links = new TreeSet<String>();
    var folders = new TreeSet<String>();
    collectData(site, Path.of(DATA), files, links, folders);
    return new Data(List.copyOf(files), List.copyOf(links), List.copyOf(folders));
  }

  private static void collectData(
      Path site,
      Path relative,
      TreeSet<String> found,
      TreeSet<String> kitLinks,
      TreeSet<String> folderLinks)
      throws IOException {
    var directory = SitePath.observe(site, relative);
    if (directory == null) return;
    try (var children = WorldFiles.newDirectoryStream(site.resolve(relative))) {
      for (var child : children) {
        var below = site.relativize(child);
        if (SitePath.caseVariant(below)) continue;
        var path = relative(site, child);
        var attrs =
            WorldFiles.readAttributes(child, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attrs.isSymbolicLink() && (solveData(path) || solveDirectory(path)))
          throw new IOException("Symbolic link in checkpoint path: " + path);
        if (attrs.isDirectory()) collectData(site, below, found, kitLinks, folderLinks);
        else if (attrs.isRegularFile()) found.add(path);
        else if (attrs.isSymbolicLink()) {
          if (kitPath(path)) kitLinks.add(path);
          if (WorldFiles.isDirectory(child)) folderLinks.add(path + "/");
        }
      }
    }
    directory.verify();
  }

  /// Files under the conventional solve directories and files of `present` named by a top-level
  /// member of one of `designFiles`, sorted. Only files that exist are listed, since a name with no
  /// file is a finding of the Engine and there is nothing to copy.
  static List<String> namedData(Path site, List<String> designFiles, List<String> present)
      throws IOException {
    var existing = new TreeSet<>(present);
    var named = new TreeSet<String>();
    for (var path : present) if (solveData(path)) named.add(path);
    for (var design : designFiles) {
      var text = scanText(site, design);
      if (text == null) continue;
      dataReferences(text).filter(existing::contains).forEach(named::add);
    }
    return List.copyOf(named);
  }

  private static Stream<String> dataReferences(String text) {
    return topLevelStrings(text).stream()
        .filter(value -> DATA_PATH.matcher(value).matches())
        .map(value -> DATA + "/" + value);
  }

  private static @Nullable String scanText(Path site, String path) throws IOException {
    var file = required(site, Path.of(path));
    // A path is ASCII. A checkpoint can still be taken when the Engine rejects the UTF-8.
    return file.attributes().size() > MAX_SCAN_BYTES
        ? null
        : new String(file.readBytes(MAX_SCAN_BYTES), StandardCharsets.ISO_8859_1);
  }

  /// The string values written directly in a block's record, which is where a data file path is
  /// declared. A string inside a list or a nested record cannot name a data file. A path holds no
  /// `"` or `\`, so a string with an escape is skipped without being decoded.
  static List<String> topLevelStrings(String text) {
    var found = new ArrayList<String>();
    int depth = 0;
    int i = 0;
    while (i < text.length()) {
      char c = text.charAt(i);
      if (c == '#') {
        int newline = text.indexOf('\n', i);
        i = newline < 0 ? text.length() : newline;
      } else if (c == '"') {
        int start = i + 1;
        var quoted = scanQuotedString(text, start);
        if (depth == 1 && !quoted.escaped() && quoted.end() < text.length())
          found.add(text.substring(start, quoted.end()));
        i = quoted.end() + 1;
      } else {
        if (c == '{' || c == '[') depth++;
        else if (c == '}' || c == ']') depth--;
        i++;
      }
    }
    return found;
  }

  private record QuotedString(int end, boolean escaped) {}

  private static QuotedString scanQuotedString(String text, int start) {
    int end = start;
    boolean escaped = false;
    while (end < text.length() && text.charAt(end) != '"') {
      if (text.charAt(end) == '\\') {
        escaped = true;
        end++;
      }
      end++;
    }
    return new QuotedString(end, escaped);
  }

  /// The SHA-256 of a file as lowercase hex.
  static String digest(Path root, Path relative) throws IOException {
    return required(root, relative).read(SiteFiles::digest);
  }

  static SitePath.Observation required(Path root, Path relative) throws IOException {
    var file = SitePath.observe(root, relative);
    if (file == null || !file.attributes().isRegularFile())
      throw new IOException("Not a regular checkpoint file: " + relative);
    return file;
  }

  static String digest(InputStream in) throws IOException {
    try {
      var sha = MessageDigest.getInstance("SHA-256");
      var buffer = new byte[64 * 1024];
      for (int read; (read = in.read(buffer)) >= 0; ) sha.update(buffer, 0, read);
      return HexFormat.of().formatHex(sha.digest());
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is part of every Java runtime", e);
    }
  }

  /// `file` relative to `site`, joined with `/`.
  static String relative(Path site, Path file) {
    var parts = new ArrayList<String>();
    for (var part : site.relativize(file)) parts.add(part.toString());
    return String.join("/", parts);
  }

  /// The file at `path` in `root`, which must be a plain relative path with no empty, `.` or `..`
  /// segment, so it cannot leave `root`.
  ///
  /// @throws IOException if the path is not one
  static Path inside(Path root, String path) throws IOException {
    if (path.isEmpty() || path.startsWith("/") || path.indexOf('\\') >= 0 || path.indexOf(0) >= 0)
      throw new IOException("Not a relative path: " + path);
    for (var part : path.split("/", -1))
      if (part.isEmpty() || part.equals(".") || part.equals(".."))
        throw new IOException("Not a plain relative path: " + path);
    return root.resolve(path);
  }
}
