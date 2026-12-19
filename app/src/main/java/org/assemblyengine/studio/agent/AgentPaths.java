package org.assemblyengine.studio.agent;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Optional;
import java.util.regex.Pattern;

/// Where a path an agent names really is, for [AgentGate].
///
/// A path is compared after links are followed, so a link inside the site that leads out of it is
/// outside. A path that does not exist yet, such as a new file, is judged by the nearest ancestor
/// that does.
final class AgentPaths {
  private static final Pattern URL = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*://.*$");

  /// How many links one path may lead through before Studio gives up on it.
  private static final int LINKS = 32;

  private AgentPaths() {}

  /// Whether `text` names something on the web or another computer rather than a file path. `file:`
  /// is not one: it names a file, as [#real] reads it.
  static boolean url(String text) {
    return URL.matcher(text).matches() && !text.regionMatches(true, 0, "file:", 0, 5);
  }

  /// Whether `text` is a `file:` URL, which names a file on this computer.
  static boolean fileUrl(String text) {
    return text.regionMatches(true, 0, "file:", 0, 5);
  }

  /// Where `text` really is, taken from `site` when it is relative, or nothing when it names no
  /// path Studio can follow.
  static Optional<Path> real(String text, Path site) {
    try {
      Path path;
      if (fileUrl(text)) path = Path.of(URI.create(text));
      else path = Path.of(text);
      if (!path.isAbsolute()) path = site.resolve(path);
      return resolve(path, 0);
    } catch (IllegalArgumentException | UnsupportedOperationException odd) {
      return Optional.empty();
    }
  }

  private static Optional<Path> resolve(Path path, int links) {
    if (links > LINKS) return Optional.empty();
    var tail = new ArrayDeque<String>();
    for (var head = path; head != null; head = head.getParent()) {
      var linked = Files.isSymbolicLink(head);
      if (linked || Files.exists(head)) {
        try {
          return Optional.of(joined(head.toRealPath(), tail));
        } catch (IOException dangling) {
          if (!linked) return Optional.empty();
          return danglingTarget(head, tail, links);
        }
      }
      if (head.getFileName() == null) return Optional.empty();
      tail.addFirst(head.getFileName().toString());
    }
    return Optional.empty();
  }

  /// A link that leads nowhere yet is still where a write through it would create the file.
  private static Optional<Path> danglingTarget(Path link, ArrayDeque<String> tail, int links) {
    try {
      var target = link.resolveSibling(Files.readSymbolicLink(link));
      return resolve(joined(target, tail), links + 1);
    } catch (IOException | RuntimeException unreadable) {
      return Optional.empty();
    }
  }

  private static Path joined(Path base, ArrayDeque<String> tail) {
    var result = base;
    for (var part : tail) result = result.resolve(part);
    return result.normalize();
  }

  /// The host of a URL, in lower case, when it is a plain name or address Studio can show, or
  /// nothing.
  static Optional<String> host(String text) {
    try {
      var host = URI.create(text.strip()).getHost();
      return host != null && plainHost(host) ? Optional.of(host.toLowerCase()) : Optional.empty();
    } catch (IllegalArgumentException notAUrl) {
      return Optional.empty();
    }
  }

  /// A host as Claude Code's sandbox reports it, which may carry a port.
  static Optional<String> hostWithPort(String text) {
    var bare = text.strip();
    int colon = bare.lastIndexOf(':');
    if (colon > 0 && bare.substring(colon + 1).matches("\\d{1,5}")) bare = bare.substring(0, colon);
    return plainHost(bare) ? Optional.of(bare.toLowerCase()) : Optional.empty();
  }

  private static boolean plainHost(String host) {
    return !host.isEmpty() && host.length() <= 253 && host.matches("[A-Za-z0-9.-]+");
  }
}
