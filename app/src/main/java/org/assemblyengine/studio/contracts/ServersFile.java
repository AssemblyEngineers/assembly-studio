package org.assemblyengine.studio.contracts;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.studio.contracts.JsonSpans.Span;
import org.assemblyengine.studio.contracts.ServerConfiguration.Identity;
import org.assemblyengine.studio.contracts.ServerConfiguration.ReadException;
import org.assemblyengine.studio.contracts.ServerConfiguration.Server;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// A `servers.json` that Studio can change, and the changes it can plan.
///
/// The engine accepts any layout that validates against `servers.schema.json`, so edits must
/// preserve validity. A plan splices the changed values into the text the file had, which keeps
/// every byte it does not touch, then reads the result back through [ServerConfiguration] and
/// refuses to offer a change that does not read back as exactly what was asked for.
///
/// A plan changes nothing. [Plan#write] does, after the caller has shown the change and the person
/// has confirmed it, and only if the file is still the one the plan was made from.
public final class ServersFile {
  private static final int LIMIT = 1024 * 1024;
  private static final String NEW_KEY_MASK = "(new key hidden)";
  private static final String OLD_KEY_MASK = "(old key hidden)";
  private static final String KEY_MASK = "(key hidden)";

  private final Path path;
  private final byte[] bytes;
  private final String text;
  private final ServerConfiguration configuration;
  private final boolean absent;

  private ServersFile(
      Path path, byte[] bytes, String text, ServerConfiguration configuration, boolean absent) {
    this.path = path;
    this.bytes = bytes;
    this.text = text;
    this.configuration = configuration;
    this.absent = absent;
  }

  /// Reads the file and checks it against the schema, as the Engine would.
  ///
  /// @throws ReadException if the file is missing, is not a regular file or breaks the contract
  public static ServersFile open(Path path) throws ReadException {
    var bytes = ServerConfiguration.readBytes(path);
    var configuration = ServerConfiguration.parse(bytes);
    return new ServersFile(
        path.toAbsolutePath().normalize(),
        bytes,
        new String(bytes, StandardCharsets.UTF_8),
        configuration,
        false);
  }

  /// As [#open], except that a file that is not there is an empty one, which a change can create.
  ///
  /// A person who has never used a server has no `servers.json`. The empty file is `{}`, which the
  /// schema accepts, so the first server a plan adds is a valid file. Nothing is written until the
  /// plan is.
  ///
  /// @throws ReadException if something is there and it is not a file that meets the contract
  public static ServersFile openOrNew(Path path) throws ReadException {
    var absolute = path.toAbsolutePath().normalize();
    if (Files.exists(absolute, LinkOption.NOFOLLOW_LINKS)) return open(path);
    var bytes = "{}\n".getBytes(StandardCharsets.UTF_8);
    return new ServersFile(
        absolute,
        bytes,
        new String(bytes, StandardCharsets.UTF_8),
        ServerConfiguration.parse(bytes),
        true);
  }

  /// Whether the file is not on disk yet, so a change creates it.
  public boolean absent() {
    return absent;
  }

  /// The file's path.
  public Path path() {
    return path;
  }

  /// The servers the file held when it was read.
  public ServerConfiguration configuration() {
    return configuration;
  }

  /// Plans adding a server that the file does not have yet.
  public Plan add(Server server) {
    return plan(null, server);
  }

  /// Plans replacing the server called `name` with `server`, which may rename it.
  public Plan replace(String name, Server server) {
    return plan(name, server);
  }

  /// Plans listing one more site under the server called `name`.
  public Plan addSite(String name, String site) {
    var current = find(name);
    if (current == null)
      return Plan.refused(
          List.of(new Problem(Field.FILE, "There is no server named " + name + ".")));
    var sites = new ArrayList<>(current.sites());
    var listed = new HashSet<String>();
    for (var existing : sites) listed.add(normalized(existing));
    if (listed.contains(normalized(site))) {
      return Plan.refused(
          List.of(new Problem(Field.SITES, "The server " + name + " already lists " + site + ".")));
    }
    sites.add(site);
    return plan(
        name, new Server(current.name(), current.port(), current.sandbox(), sites, current.key()));
  }

  private @Nullable Server find(String name) {
    for (var server : configuration.servers()) if (server.name().equals(name)) return server;
    return null;
  }

  private Plan plan(@Nullable String replacing, Server server) {
    var current = replacing == null ? null : find(replacing);
    var problems = new ArrayList<Problem>();
    if (replacing != null && current == null) {
      problems.add(new Problem(Field.FILE, "There is no server named " + replacing + "."));
    }
    problems.addAll(problems(replacing, current, server));
    if (!problems.isEmpty()) return Plan.refused(problems);

    String changed = current == null ? append(server) : splice(current, server);
    var changedBytes = changed.getBytes(StandardCharsets.UTF_8);
    if (!readsBack(changedBytes, current, server)) {
      return Plan.refused(
          List.of(
              new Problem(
                  Field.FILE,
                  "Studio couldn’t prepare this change. The servers file hasn’t changed.")));
    }
    boolean keyChanged = current != null && !Objects.equals(current.key(), server.key());
    return new Plan(
        this,
        server.identity(),
        changedBytes,
        describeChange(current, server),
        mask(text, current == null ? null : current.name(), keyChanged ? OLD_KEY_MASK : KEY_MASK),
        mask(changed, server.name(), keyChanged ? NEW_KEY_MASK : KEY_MASK),
        warnings(current, server));
  }

  private boolean readsBack(byte[] changed, @Nullable Server current, Server replacement) {
    if (changed.length > LIMIT) return false;
    var expected = new ArrayList<>(configuration.servers());
    if (current != null) expected.remove(current);
    expected.add(replacement);
    expected.sort(Comparator.comparing(Server::name));
    try {
      return ServerConfiguration.parse(changed).servers().equals(expected);
    } catch (ReadException invalid) {
      return false;
    }
  }

  private static String describeChange(@Nullable Server current, Server replacement) {
    if (current == null) return "This adds the server " + replacement.name() + ".";
    if (current.name().equals(replacement.name())) {
      return "This updates the server " + replacement.name() + ".";
    }
    return "This updates " + current.name() + " and renames it to " + replacement.name() + ".";
  }

  private List<Problem> problems(
      @Nullable String replacing, @Nullable Server current, Server server) {
    var problems = new ArrayList<Problem>();
    if (!ServerConfiguration.validName(server.name())) {
      problems.add(
          new Problem(
              Field.NAME,
              "A server name starts with a lowercase letter and holds lowercase letters, digits,"
                  + " hyphens and underscores, up to 64 characters."));
    } else if (!server.name().equals(replacing) && find(server.name()) != null) {
      problems.add(new Problem(Field.NAME, "A server named " + server.name() + " already exists."));
    }
    if (server.key() == null) {
      problems.add(new Problem(Field.KEY, "Enter the server’s key."));
    } else if (!ServerKey.valid(server.key().reveal())) {
      problems.add(
          new Problem(
              Field.KEY,
              "The key may hold letters, digits and the characters . _ ~ + / -, with any = at the end."));
    }
    var port = portProblem(replacing, current, server.port());
    if (port != null) problems.add(port);
    validateSites(server.sites(), problems);
    return problems;
  }

  private @Nullable Problem portProblem(
      @Nullable String replacing, @Nullable Server current, int port) {
    if (port < 1 || port > 65535) {
      return new Problem(Field.PORT, "The port is a whole number from 1 to 65535.");
    }
    // A port already shared in the file can stay as it was when editing other fields.
    if (current == null || current.port() != port) {
      for (var other : configuration.servers()) {
        if (other.port() == port && !other.name().equals(replacing)) {
          return new Problem(
              Field.PORT, "The port " + port + " is already used by " + other.name() + ".");
        }
      }
    }
    return null;
  }

  private static void validateSites(List<String> sites, List<Problem> problems) {
    if (sites.isEmpty()) problems.add(new Problem(Field.SITES, "List at least one site."));
    var listed = new HashSet<String>();
    for (var site : sites) {
      if (!ServerConfiguration.validSite(site)) {
        problems.add(new Problem(Field.SITES, site + " is not an absolute path."));
      } else if (!listed.add(normalized(site))) {
        problems.add(new Problem(Field.SITES, site + " is already listed."));
      }
    }
  }

  /// A path with its `.` and `..` segments removed, which is how the Engine compares sites.
  private static String normalized(String site) {
    if (site.startsWith("/")) {
      try {
        return Path.of(site).normalize().toString();
      } catch (InvalidPathException e) {
        return site;
      }
    }
    return site;
  }

  private List<String> warnings(@Nullable Server current, Server server) {
    var warnings = new ArrayList<String>();
    for (var site : server.sites()) {
      if (current != null && current.sites().contains(site)) continue;
      try {
        var folder = Path.of(site);
        if (!folder.isAbsolute()) continue;
        if (!Files.isDirectory(folder)) {
          warnings.add(site + " is not a folder on this machine.");
        } else {
          var resolved = folder.toRealPath();
          if (!folder.normalize().equals(resolved)) {
            warnings.add(
                site
                    + " uses a symbolic link. The engine does not follow links. Use "
                    + resolved
                    + " instead.");
          }
        }
      } catch (InvalidPathException | IOException e) {
        // A path this machine cannot resolve is one the Engine will not match either, which the
        // not-a-folder warning above already says for the common case.
      }
    }
    if (absent) {
      warnings.add(
          "This creates " + path + " with owner-only permissions because it contains keys.");
      return warnings;
    }
    try {
      var mode = Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS);
      if (mode.contains(PosixFilePermission.GROUP_READ)
          || mode.contains(PosixFilePermission.OTHERS_READ)) {
        warnings.add("Other users on this machine can read this file, and it holds keys.");
      }
    } catch (UnsupportedOperationException | IOException e) {
      // No POSIX permissions here, or the file is gone; the write reports the second.
    }
    return warnings;
  }

  // The members of an entry that the change touches are replaced where they stand, last first so
  // the offsets of the earlier ones hold.
  private String splice(Server current, Server server) {
    var top = JsonSpans.object(text, 0);
    var entry = member(top, current.name());
    var inner = JsonSpans.object(text, entry.value().start());
    var edits = new ArrayList<Edit>();
    if (!current.name().equals(server.name())) {
      edits.add(new Edit(entry.key(), quote(server.name())));
    }
    if (!Objects.equals(current.key(), server.key())) {
      edits.add(
          new Edit(
              member(inner, "key").value(), quote(Objects.requireNonNull(server.key()).reveal())));
    }
    if (current.port() != server.port()) {
      edits.add(new Edit(member(inner, "port").value(), Integer.toString(server.port())));
    }
    if (current.sandbox() != server.sandbox()) {
      edits.add(new Edit(member(inner, "sandbox").value(), Boolean.toString(server.sandbox())));
    }
    if (!current.sites().equals(server.sites())) {
      var sites = member(inner, "sites").value();
      edits.add(new Edit(sites, sites(sites, server.sites())));
    }
    edits.sort(Comparator.comparingInt((Edit edit) -> edit.span().start()).reversed());
    var out = new StringBuilder(text);
    for (var edit : edits) out.replace(edit.span().start(), edit.span().end(), edit.text());
    return out.toString();
  }

  private record Edit(Span span, String text) {}

  private static JsonSpans.Member member(JsonSpans.Container object, String name) {
    for (var member : object.members()) if (member.name().equals(name)) return member;
    throw new IllegalStateException("a validated file lacks " + name);
  }

  /// The array of sites, with the elements that stay as they were written and the spacing the array
  /// already had before its first element, between elements and after its last.
  private String sites(Span old, List<String> wanted) {
    var array = JsonSpans.array(text, old.start());
    var elements = array.elements();
    var raw = new HashMap<String, String>();
    for (var element : elements) {
      var written = text.substring(element.start(), element.end());
      raw.putIfAbsent((String) Json.parse(written), written);
    }
    var items = new ArrayList<String>();
    for (var site : wanted) items.add(raw.getOrDefault(site, quote(site)));
    var first = elements.get(0);
    var last = elements.get(elements.size() - 1);
    var lead = text.substring(array.open() + 1, first.start());
    var trail = text.substring(last.end(), array.close());
    var separator =
        elements.size() > 1
            ? text.substring(first.end(), elements.get(1).start())
            : lead.contains("\n") ? "," + lead : ", ";
    return "[" + lead + String.join(separator, items) + trail + "]";
  }

  private String append(Server server) {
    var top = JsonSpans.object(text, 0);
    var nl = newline();
    if (top.members().isEmpty()) {
      return text.substring(0, top.open() + 1)
          + nl
          + entry(server, "  ", "  ", ": ", nl, false)
          + nl
          + text.substring(top.close());
    }
    var first = top.members().get(0);
    var last = top.members().get(top.members().size() - 1);
    var colon = text.substring(first.key().end(), first.value().start());
    if (colon.contains("\n")) colon = ": ";
    boolean multiline = text.substring(top.open(), first.key().start()).contains("\n");
    String added;
    if (multiline) {
      var indent = lineIndent(text, first.key().start());
      var firstEntry = JsonSpans.object(text, first.value().start());
      boolean inlineSites =
          !firstEntry.members().isEmpty()
              && firstEntry.members().stream()
                  .filter(member -> member.name().equals("sites"))
                  .allMatch(member ->
                      !text.substring(member.value().start(), member.value().end()).contains("\n"));
      added = "," + nl + entry(server, indent, unit(firstEntry.members()), colon, nl, inlineSites);
    } else {
      added = "," + entry(server, "", "", colon, "", true);
    }
    return text.substring(0, last.value().end()) + added + text.substring(last.value().end());
  }

  /// One entry as a member of the top-level object, in the layout the file already has.
  private static String entry(
      Server server, String indent, String step, String colon, String nl, boolean inlineSites) {
    var pretty = !nl.isEmpty();
    var inner = indent + step;
    var sites = new ArrayList<String>();
    for (var site : server.sites()) sites.add(quote(site));
    var siteArray =
        inlineSites || !pretty
            ? "[" + String.join(pretty ? ", " : ",", sites) + "]"
            : "["
                + nl
                + inner
                + step
                + String.join("," + nl + inner + step, sites)
                + nl
                + inner
                + "]";
    var members =
        List.of(
            quote("key") + colon + quote(Objects.requireNonNull(server.key()).reveal()),
            quote("port") + colon + server.port(),
            quote("sandbox") + colon + server.sandbox(),
            quote("sites") + colon + siteArray);
    return indent
        + quote(server.name())
        + colon
        + "{"
        + nl
        + (pretty ? inner : "")
        + String.join("," + nl + (pretty ? inner : ""), members)
        + nl
        + (pretty ? indent : "")
        + "}";
  }

  /// The indent one level of nesting adds, read from the first member that sits on its own line.
  private String unit(List<JsonSpans.Member> members) {
    if (members.isEmpty()) return "  ";
    var inner = lineIndent(text, members.get(0).key().start());
    var outer = lineIndent(text, JsonSpans.object(text, 0).members().get(0).key().start());
    return inner.length() > outer.length() && inner.startsWith(outer)
        ? inner.substring(outer.length())
        : "  ";
  }

  private String newline() {
    return text.contains("\r\n") ? "\r\n" : "\n";
  }

  /// The whitespace that begins the line `at` is on, or nothing when text comes before it.
  private static String lineIndent(String text, int at) {
    int start = at;
    while (start > 0 && text.charAt(start - 1) != '\n') start--;
    var lead = text.substring(start, at);
    return lead.isBlank() ? lead : "";
  }

  private static String quote(String value) {
    var out = new StringBuilder("\"");
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        case '\b' -> out.append("\\b");
        case '\f' -> out.append("\\f");
        default -> {
          if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
          else out.append(c);
        }
      }
    }
    return out.append('"').toString();
  }

  /// The text with every entry's key replaced, so a person can read the change without a key
  /// reaching the screen. `edited` names the entry whose mask is `editedMask`.
  private static String mask(String text, @Nullable String edited, String editedMask) {
    var top = JsonSpans.object(text, 0);
    var spans = new ArrayList<Edit>();
    for (var entry : top.members()) {
      var key = member(JsonSpans.object(text, entry.value().start()), "key");
      spans.add(new Edit(key.value(), quote(entry.name().equals(edited) ? editedMask : KEY_MASK)));
    }
    spans.sort(Comparator.comparingInt((Edit edit) -> edit.span().start()).reversed());
    var out = new StringBuilder(text);
    for (var edit : spans) out.replace(edit.span().start(), edit.span().end(), edit.text());
    return out.toString();
  }

  /// A refusal to write the file because it changed after the plan was made.
  public static final class ChangedException extends IOException {
    private ChangedException() {
      super("The servers file changed after Studio showed this edit.");
    }
  }

  /// A save problem with a builder-facing headline and a redacted cause for Details.
  public static final class WriteException extends IOException {
    private WriteException(String headline, String detail) {
      super(headline, new IOException(detail));
    }
  }

  /// The part of the configuration a rejected change needs to correct.
  public enum Field {
    NAME,
    PORT,
    KEY,
    SITES,
    FILE
  }

  public record Problem(Field field, String message) {}

  /// A change to the file, planned but not made.
  ///
  /// A plan that is not [#valid] holds the reasons and no text. A valid one holds the new text,
  /// which includes the key, so it is shown only through [#maskedBefore] and [#maskedAfter].
  public static final class Plan {
    private final @Nullable ServersFile file;
    private final @Nullable Identity server;
    private final byte @Nullable [] after;
    private final @Nullable String summary;
    private final @Nullable String maskedBefore;
    private final @Nullable String maskedAfter;
    private final List<Problem> problems;
    private final List<String> warnings;

    private Plan(
        ServersFile file,
        Identity server,
        byte[] after,
        String summary,
        String maskedBefore,
        String maskedAfter,
        List<String> warnings) {
      this.file = file;
      this.server = server;
      this.after = after;
      this.summary = summary;
      this.maskedBefore = maskedBefore;
      this.maskedAfter = maskedAfter;
      this.problems = List.of();
      this.warnings = List.copyOf(warnings);
    }

    private Plan(List<Problem> problems) {
      this.file = null;
      this.server = null;
      this.after = null;
      this.summary = null;
      this.maskedBefore = null;
      this.maskedAfter = null;
      this.problems = List.copyOf(problems);
      this.warnings = List.of();
    }

    private static Plan refused(List<Problem> problems) {
      return new Plan(problems);
    }

    /// Whether the change can be made.
    public boolean valid() {
      return problems.isEmpty();
    }

    /// The name of the added or updated entry as it appears after the change.
    ///
    /// @throws IllegalStateException if the plan was refused
    public String serverName() {
      return serverIdentity().name();
    }

    /// The identity of the entry this plan writes, for comparison with the saved file.
    public Identity serverIdentity() {
      return require(server);
    }

    /// Why the change cannot be made, one sentence each; empty for a valid plan.
    public List<String> problems() {
      return problems.stream().map(Problem::message).toList();
    }

    /// Why the change cannot be made, with the affected field of each problem.
    public List<Problem> fieldProblems() {
      return problems;
    }

    /// What is worth knowing before confirming that does not stop the change.
    public List<String> warnings() {
      return warnings;
    }

    /// One line saying what the change does, such as "Add the server main".
    public String summary() {
      return require(summary);
    }

    /// The file as it is, with every key hidden.
    public String maskedBefore() {
      return require(maskedBefore);
    }

    /// The file as it would be, with every key hidden. A key that the change replaces reads as a
    /// new key where the file before reads as an old one, so the diff still shows it.
    public String maskedAfter() {
      return require(maskedAfter);
    }

    /// Whether the new text is the old one, which a change that sets what is already set gives.
    public boolean changesNothing() {
      return valid() && Arrays.equals(require(file).bytes, after);
    }

    private static <T> T require(@Nullable T value) {
      if (value == null) throw new IllegalStateException("the plan was refused");
      return value;
    }

    /// Makes the change: writes the new text to a temporary file beside the file and moves it over
    /// the file in one step, so the file is its old bytes or its new bytes and never half of each.
    /// The new file has the old one's permissions, or only its owner's when the old ones cannot be
    /// read. Call this only after the person has confirmed the change.
    ///
    /// @throws ChangedException if the file is not the one the plan was made from
    /// @throws IOException if the file cannot be written; the message holds no key
    public void write() throws IOException {
      if (!valid()) throw new IllegalStateException("the plan was refused");
      var file = require(this.file);
      var after = require(this.after);
      var target = file.path;
      // A servers file can be kept in a site folder.
      NewerWorld.requireOlderFormAbove(target);
      Set<PosixFilePermission> mode = null;
      if (file.absent) {
        // A file that appeared since the plan was made is somebody's, and is not replaced.
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw new ChangedException();
        try {
          Files.createDirectories(target.getParent());
        } catch (IOException e) {
          throw writeFailure(e);
        }
        mode = PosixFilePermissions.fromString("rw-------");
      } else {
        byte[] now;
        try {
          now = ServerConfiguration.readBytes(target);
        } catch (ReadException e) {
          throw new WriteException(
              "Studio couldn’t read the servers file, so it didn’t save this change.",
              e.reason().name());
        }
        if (!Arrays.equals(now, file.bytes)) throw new ChangedException();
        try {
          mode = Files.getPosixFilePermissions(target, LinkOption.NOFOLLOW_LINKS);
        } catch (UnsupportedOperationException e) {
          // Not a POSIX file system, so there is no mode to keep.
        } catch (IOException e) {
          throw writeFailure(e);
        }
      }
      Path temporary = null;
      try {
        // A temporary file starts private to its owner on a POSIX system, so the key is never
        // readable by anyone else while the file is written.
        temporary = Files.createTempFile(target.getParent(), ".servers-", ".tmp");
        try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
          var buffer = ByteBuffer.wrap(after);
          while (buffer.hasRemaining()) channel.write(buffer);
          channel.force(true);
        }
        if (mode != null) Files.setPosixFilePermissions(temporary, mode);
        if (file.absent) Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
        else
          Files.move(
              temporary,
              target,
              StandardCopyOption.ATOMIC_MOVE,
              StandardCopyOption.REPLACE_EXISTING);
        temporary = null;
      } catch (IOException | RuntimeException e) {
        throw writeFailure(e);
      } finally {
        if (temporary != null) {
          try {
            Files.deleteIfExists(temporary);
          } catch (IOException e) {
            // Nothing more can be done about a stray temporary file; it holds the new text.
          }
        }
      }
    }

    private static WriteException writeFailure(Exception failure) {
      // Keep the technical detail without carrying any path or file contents into the dialog.
      return new WriteException(
          "Studio couldn’t save the servers file.", failure.getClass().getSimpleName());
    }

    @Override
    public String toString() {
      return "ServersFile.Plan[" + (valid() ? summary : problems) + "]";
    }
  }

  @Override
  public String toString() {
    return "ServersFile[" + path + ", " + configuration + "]";
  }
}
