package org.assemblyengine.studio.agent;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/// Where a path an agent names really is, for [AgentGate].
///
/// A path is compared after links are followed, so a link inside the site that leads out of it is
/// outside. A path that does not exist yet, such as a new file, is judged by the nearest ancestor
/// that does.
///
/// Studio cannot see whether the agent's tool follows a link before it reads `..` or after, and
/// Node and Bun collapse `..` first. So a path is read both ways, [#real] and [#lexical], and what
/// matters is kept only when both agree.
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

  /// Where `text` is when `..` is folded away before any link is followed, which is how some tools
  /// read it, or nothing when it names no path Studio can read.
  static Optional<Path> lexical(String text, Path site) {
    try {
      var path = fileUrl(text) ? Path.of(URI.create(text)) : Path.of(text);
      return Optional.of((path.isAbsolute() ? path : site.resolve(path)).normalize());
    } catch (IllegalArgumentException | UnsupportedOperationException odd) {
      return Optional.empty();
    }
  }

  /// Whether a shell would read `text` as more than a name in the site: a home folder (`~`) or a
  /// variable (`$`). Such a path is never taken for one inside the site.
  static boolean shellWord(String text) {
    return text.startsWith("~") || text.indexOf('$') >= 0;
  }

  /// Every place a path can lead, for the check against servers files: where it really is, where it
  /// is when `..` is folded first, and, for a word that names the home folder, those places in each
  /// home folder the agent may have. A variable other than `HOME` leads nowhere Studio can name, so
  /// it adds nothing here and the path is asked about instead.
  static List<Path> reach(String text, AgentPolicy policy) {
    var found = new LinkedHashSet<Path>();
    var words = new ArrayList<@Nullable String>();
    if (shellWord(text)) for (var home : policy.homes()) words.add(expand(text, home));
    else words.add(text);
    for (var word : words) {
      if (word == null) continue;
      real(word, policy.site()).ifPresent(found::add);
      lexical(word, policy.site()).ifPresent(found::add);
    }
    return List.copyOf(found);
  }

  /// `text` with `~` and `$HOME` read as `home`, or null when it holds a variable or a user's home
  /// that is not `home`.
  private static @Nullable String expand(String text, Path home) {
    var path = home.toString();
    var expanded = text;
    if (expanded.equals("~")) expanded = path;
    else if (expanded.startsWith("~/")) expanded = path + expanded.substring(1);
    expanded =
        expanded
            .replace("${HOME}", path)
            .replaceAll("\\$HOME(?![A-Za-z0-9_])", Matcher.quoteReplacement(path));
    return shellWord(expanded) ? null : expanded;
  }

  /// Where the site really is.
  static Path realSite(AgentPolicy policy) {
    return real(policy.site().toString(), policy.site()).orElse(policy.site());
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

  /// The host of a web address, in lower case, when it is a plain name or address Studio can show,
  /// or nothing. Only `http` and `https` addresses name a host: a grant for one host must not reach
  /// what another scheme does with it, such as `ftp` or `gopher`.
  static Optional<String> host(String text) {
    try {
      var url = URI.create(text.strip());
      var scheme = url.getScheme();
      if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https")))
        return Optional.empty();
      var host = url.getHost();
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
