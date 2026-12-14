package org.assemblyengine.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/// Every entry under a folder with its kind and bytes, or its link target, so a test can say a
/// refusal left the folder exactly as it was.
public final class TreeSnapshot {
  private TreeSnapshot() {}

  public static Map<String, String> of(Path root) throws IOException {
    var entries = new TreeMap<String, String>();
    try (Stream<Path> walk = Files.walk(root)) {
      for (var path : (Iterable<Path>) walk::iterator) {
        var name = root.relativize(path).toString();
        if (Files.isSymbolicLink(path))
          entries.put(name, "link -> " + Files.readSymbolicLink(path));
        else if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) entries.put(name, "directory");
        else entries.put(name, "file " + Arrays.hashCode(Files.readAllBytes(path)));
      }
    }
    return entries;
  }
}
