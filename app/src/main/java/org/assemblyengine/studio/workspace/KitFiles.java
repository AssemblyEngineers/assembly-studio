package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.studio.json.Json;

/// The `.aekit` files a builder can open: the site's own, and those of the libraries its lock
/// names. A library's files are fixed by its fingerprint, so those open read-only.
final class KitFiles {
  private static final String ENDING = ".aekit";
  private static final Path STORE = Path.of(".ae", "libraries");
  private static final Pattern FINGERPRINT = Pattern.compile("sha256:([0-9a-f]{64})");
  private static final int MAX_DEPTH = 8;

  private KitFiles() {}

  /// @param file the file, relative to the site
  /// @param shownPath how Studio names it: a library's file as the library's id, a colon and its
  ///   path under the library's data
  /// @param readOnly why it takes no painting, or null when it does
  record Entry(Path file, String shownPath, String readOnly) {}

  static boolean isKit(Path file) {
    var name = file.getFileName();
    return name != null && name.toString().endsWith(ENDING);
  }

  /// The site's own kits, then those of its locked libraries, each in path order.
  static List<Entry> list(Path root) throws IOException {
    var entries = new ArrayList<Entry>();
    for (var file : walk(root, root))
      if (!file.toString().startsWith(".")) entries.add(describe(root, file));
    for (var digest : libraries(root).values()) {
      var data = root.resolve(STORE).resolve(digest).resolve("data");
      if (Files.isDirectory(data))
        for (var file : walk(root, data)) entries.add(describe(root, file));
    }
    return entries;
  }

  /// How the file at `relative`, a path inside the site with no link left in it, opens.
  static Entry describe(Path root, Path relative) {
    var shown = shown(relative);
    if (!relative.startsWith(STORE)) return new Entry(relative, shown, null);
    if (relative.getNameCount() > 4 && relative.getName(3).toString().equals("data")) {
      var digest = relative.getName(2).toString();
      for (var library : libraries(root).entrySet()) {
        if (!library.getValue().equals(digest)) continue;
        return new Entry(
            relative,
            library.getKey() + ":" + shown(relative.subpath(4, relative.getNameCount())),
            "This kit is in the locked library "
                + library.getKey()
                + ", so Studio opens it read-only.");
      }
    }
    return new Entry(
        relative,
        shown,
        "This kit is in the site’s folder of locked libraries, so Studio opens it read-only.");
  }

  private static String shown(Path relative) {
    return relative.toString().replace('\\', '/');
  }

  /// Each locked library's id and the folder of the store its files are in. A missing or unreadable
  /// lock names none.
  private static Map<String, String> libraries(Path root) {
    var found = new TreeMap<String, String>();
    try {
      var lock = Json.object(Json.parse(Files.readString(root.resolve("ae.lock"))));
      for (var entry : Json.object(lock.get("libraries")).entrySet()) {
        var fingerprint = FINGERPRINT.matcher(String.valueOf(entry.getValue()));
        if (fingerprint.matches()) found.put(entry.getKey(), fingerprint.group(1));
      }
    } catch (IOException | RuntimeException unreadable) {
      return Map.of();
    }
    return found;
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
