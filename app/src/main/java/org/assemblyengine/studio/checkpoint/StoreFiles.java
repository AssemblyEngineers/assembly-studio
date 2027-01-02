package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.assemblyengine.studio.contracts.DurableFiles;
import org.assemblyengine.studio.contracts.WorldFiles;

/// The store folder's own file handling: the hand-written JSON of its manifests and state,
/// whole-file replacement, and removal of a folder Studio owns. The JSON is written by hand so its
/// bytes stay exactly those earlier Studio versions wrote and read.
final class StoreFiles {
  private StoreFiles() {}

  /// A JSON array of `items`, each quoted with [#quote].
  static String list(List<String> items) {
    var out = new StringBuilder("[");
    for (var item : items) {
      if (out.length() > 1) out.append(',');
      out.append(quote(item));
    }
    return out.append(']').toString();
  }

  /// A JSON string literal: quotes, backslashes and control characters are escaped, nothing else.
  static String quote(String text) {
    var out = new StringBuilder("\"");
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        default -> {
          if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
          else out.append(c);
        }
      }
    }
    return out.append('"').toString();
  }

  /// Replaces `file` whole, so a crash leaves the old text or the new and never part of either.
  static void replace(Path file, String text) throws IOException {
    var parent = file.getParent();
    Files.createDirectories(parent);
    var temporary = Files.createTempFile(parent, file.getFileName().toString(), ".tmp");
    try {
      Files.writeString(temporary, text, StandardCharsets.UTF_8);
      DurableFiles.force(temporary);
      DurableFiles.replace(temporary, file);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  /// Removes `directory` and everything in it, if it exists.
  static void deleteTree(Path directory) throws IOException {
    if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return;
    try (Stream<Path> all = Files.walk(directory)) {
      // A store inside the world is written through the held folder, which has to hear of what
      // is removed or it would take a dropped checkpoint for a moved folder.
      for (var path : all.sorted(Comparator.reverseOrder()).toList()) {
        WorldFiles.deleteIfExists(path);
      }
    }
  }
}
