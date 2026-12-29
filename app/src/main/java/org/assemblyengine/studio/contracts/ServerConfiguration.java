package org.assemblyengine.studio.contracts;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/**
 * The servers of a pinned Engine servers configuration. A server holds its key, but the key prints
 * and displays as hidden wherever a server is shown ({@link ServerKey}).
 */
public record ServerConfiguration(List<Server> servers) {
  private static final int LIMIT = 1024 * 1024;
  private static final Set<String> MEMBERS = Set.of("key", "port", "sandbox", "sites");

  public ServerConfiguration {
    servers = List.copyOf(servers);
  }

  /** One entry of the file: the schema's four members and the entry's name. */
  public record Server(
      String name, int port, boolean sandbox, List<String> sites, @Nullable ServerKey key) {
    public Server {
      sites = List.copyOf(sites);
    }

    /// An entry can gain and lose unrelated site paths while representing the same server.
    public Identity identity() {
      return new Identity(name, port, sandbox, Objects.requireNonNull(key).comparisonToken());
    }
  }

  /// The alias and connection settings, with an opaque key comparison for in-memory reviews.
  public record Identity(
      String name, int port, boolean sandbox, ServerKey.ComparisonToken keyComparison) {}

  /** Whether a text is a server name the schema allows. */
  public static boolean validName(String name) {
    return name != null && name.matches("[a-z][a-z0-9_-]{0,63}");
  }

  /** Whether a text is a site path the schema allows, an absolute path with well-formed text. */
  public static boolean validSite(String path) {
    return path != null && path.matches("(?s)(/|[A-Za-z]:[\\\\/]).*") && validUnicode(path);
  }

  public enum Reason {
    IO,
    NOT_REGULAR,
    TOO_LARGE,
    INVALID_UTF8,
    INVALID_JSON,
    INVALID_SCHEMA
  }

  /** A sanitized failure; input values and underlying parser errors are never included. */
  public static final class ReadException extends Exception {
    private final Reason reason;

    private ReadException(Reason reason) {
      super("Server configuration: " + reason.name());
      this.reason = reason;
    }

    public Reason reason() {
      return reason;
    }
  }

  public static ServerConfiguration read(Path path) throws ReadException {
    return parse(readBytes(path));
  }

  /** Reads the bytes of a regular file, up to one more than the limit so a larger file shows. */
  static byte[] readBytes(Path path) throws ReadException {
    byte[] bytes;
    try {
      if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
        throw new ReadException(Reason.NOT_REGULAR);
      try (var in =
          Files.newInputStream(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
        bytes = in.readNBytes(LIMIT + 1);
      }
    } catch (IOException | SecurityException e) {
      throw new ReadException(Reason.IO);
    }
    return bytes;
  }

  /** Validates the supplied bytes and returns servers whose keys are hidden in diagnostic text. */
  public static ServerConfiguration parse(byte[] bytes) throws ReadException {
    Object parsed = parseJson(decode(bytes));
    if (!(parsed instanceof Map<?, ?> root)) throw new ReadException(Reason.INVALID_SCHEMA);
    var servers = new ArrayList<Server>();
    for (var entry : root.entrySet()) servers.add(parseServer(entry));
    servers.sort(Comparator.comparing(Server::name));
    return new ServerConfiguration(servers);
  }

  private static String decode(byte[] bytes) throws ReadException {
    if (bytes == null || bytes.length > LIMIT) throw new ReadException(Reason.TOO_LARGE);
    try {
      return StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(bytes))
          .toString();
    } catch (CharacterCodingException e) {
      throw new ReadException(Reason.INVALID_UTF8);
    }
  }

  private static @Nullable Object parseJson(String text) throws ReadException {
    try {
      return Json.parse(text);
    } catch (IllegalArgumentException e) {
      throw new ReadException(Reason.INVALID_JSON);
    }
  }

  private static Server parseServer(Map.Entry<?, ?> entry) throws ReadException {
    if (!(entry.getKey() instanceof String name)
        || !validName(name)
        || !(entry.getValue() instanceof Map<?, ?> value)
        || !value.keySet().equals(MEMBERS)
        || !(value.get("key") instanceof String key)
        || !ServerKey.valid(key)
        || !(value.get("port") instanceof Long port)
        || port < 1
        || port > 65535
        || !(value.get("sandbox") instanceof Boolean sandbox)) {
      throw new ReadException(Reason.INVALID_SCHEMA);
    }
    return new Server(
        name, port.intValue(), sandbox, parseSites(value.get("sites")), new ServerKey(key));
  }

  private static List<String> parseSites(@Nullable Object value) throws ReadException {
    if (!(value instanceof List<?> sites) || sites.isEmpty()) {
      throw new ReadException(Reason.INVALID_SCHEMA);
    }
    var paths = new ArrayList<String>();
    var seen = new HashSet<String>();
    for (var site : sites) {
      if (!(site instanceof String pathText) || !validSite(pathText) || !seen.add(pathText))
        throw new ReadException(Reason.INVALID_SCHEMA);
      paths.add(pathText);
    }
    return paths;
  }

  // Engine JSON values reject unpaired surrogates even when the path prefix is valid.
  private static boolean validUnicode(String text) {
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (Character.isHighSurrogate(c)) {
        if (++i == text.length() || !Character.isLowSurrogate(text.charAt(i))) return false;
      } else if (Character.isLowSurrogate(c)) return false;
    }
    return true;
  }
}
