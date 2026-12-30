package org.assemblyengine.studio.agent;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.agent.AgentProtocol.ToolCall;
import org.assemblyengine.studio.diff.TextDiff;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// Formats reported tool calls for the transcript and permission cards.
///
/// Tool-call updates can arrive separately. Callers pass the fields merged so far, so each view can
/// show the latest command, locations and changes for the same call.
///
/// Agent-supplied text remains untrusted. Display values keep it as [AgentSaid] or use its code
/// representation. A permission card describes the adapter's request using those fields.
public final class AgentToolText {
  /// The most characters of a command or path a collapsed row shows. The rest is in the row's
  /// expanded text.
  public static final int ROW_LIMIT = 72;

  /// The lines of a text too long to compare that are shown from its start and from its end.
  public static final int ENDS = 5;

  private AgentToolText() {}

  /// The classification shared by the transcript and permission card.
  public enum Kind {
    TERMINAL("Terminal", "Run", "Run a command"),
    WRITE("Write file", "Edit", "Edit file"),
    READ("Read file", "Read", "Read file"),
    DELETE("Delete file", "Delete", "Delete file"),
    MOVE("Move file", "Move", "Move file"),
    SEARCH("Search files", "Search", "Search"),
    /// Claude Code's WebFetch: a page the agent fetches from the web.
    FETCH("Fetch a web page", "Fetch", "Fetch a web page"),
    /// Claude Code's WebSearch: words the agent sends to a search on the web.
    WEB_SEARCH("Search the web", "Search the web", "Search the web"),
    /// A command in the agent's sandbox that tries to reach a host, which Claude Code asks about.
    NETWORK("Connect to a network host", "Connect", "Connect to a network host"),
    /// Claude Code's Agent tool, also reported as Task. The helper shares the parent's permissions.
    /// Its tool calls arrive separately and identify their parent through [AgentToolText#parent].
    HELPER("Start a helper agent", "Start a helper agent", "Start a helper agent"),
    OTHER("Agent tool", "Agent tool", "Agent tool");

    private final String card;
    private final String verb;
    private final String bare;

    Kind(String card, String verb, String bare) {
      this.card = card;
      this.verb = verb;
      this.bare = bare;
    }

    /// What a request for such a call is headed with after "Permission requested".
    public String card() {
      return card;
    }
  }

  public static Kind kind(AgentFields fields) {
    // Prefer commands and then writes over a generic tool label.
    if (command(fields)) return Kind.TERMINAL;
    if (!changes(fields).isEmpty()) return Kind.WRITE;
    if (helper(fields)) return Kind.HELPER;
    var word = fields.word("kind", "edit", "read", "delete", "move", "search", "fetch");
    if (word.equals("edit")) return Kind.WRITE;
    return switch (word) {
      case "read" -> Kind.READ;
      case "delete" -> Kind.DELETE;
      case "move" -> Kind.MOVE;
      case "search" -> Kind.SEARCH;
      // The protocol's one kind for reaching the web: a search carries its query, a fetch a URL.
      case "fetch" -> input(fields).containsKey("query") ? Kind.WEB_SEARCH : Kind.FETCH;
      default -> Kind.OTHER;
    };
  }

  /// Claude-specific metadata supplies the tool name and parent call ID.
  private static Map<?, ?> claudeCode(AgentFields fields) {
    return fields.tree().get("_meta") instanceof Map<?, ?> metadata
            && metadata.get("claudeCode") instanceof Map<?, ?> claude
        ? claude
        : Map.of();
  }

  /// Whether the call starts a helper agent. The protocol gives it the kind of a thought, so only
  /// the tool's name tells it.
  public static boolean helper(AgentFields fields) {
    return claudeCode(fields).get("toolName") instanceof AgentSaid name
        && (name.code().equals("Agent") || name.code().equals("Task"));
  }

  /// The ID of the call that started the helper, if supplied.
  public static Optional<String> parent(AgentFields fields) {
    return claudeCode(fields).get("parentToolUseId") instanceof AgentSaid id && !id.isBlank()
        ? Optional.of(id.raw())
        : Optional.empty();
  }

  /// A file the call writes, with the text the protocol gave for it.
  ///
  /// @param path the file, as the agent named it
  /// @param before the text the file had, or null when the call creates it
  /// @param after the text the call writes
  public record Change(AgentSaid path, @Nullable AgentSaid before, AgentSaid after) {
    /// Whether the two texts are whole and so can be compared. One that was cut at
    /// [AgentLimits#DIFF_LINES] lines is too long to compare.
    public boolean comparable() {
      return !after.isCut() && (before == null || !before.isCut());
    }
  }

  /// The primary reported subject before row truncation. Commands take precedence over file paths.
  /// Web calls use their URL or query. Helpers use the description, falling back to the title.
  /// Other calls use the first reported path, if any.
  public static Optional<AgentSaid> subject(AgentFields fields, Path site) {
    if (command(fields)) return commandOf(fields);
    switch (kind(fields)) {
      case FETCH -> {
        return given(fields, "url");
      }
      case WEB_SEARCH -> {
        return given(fields, "query");
      }
      case HELPER -> {
        // What the helper is for, in the agent's words. Its whole prompt is in the details.
        var described = given(fields, "description");
        if (described.isPresent()) return described;
        var title = title(fields);
        return title.isBlank() ? Optional.empty() : Optional.of(title);
      }
      default -> {}
    }
    var places = places(fields, site);
    return places.isEmpty() ? Optional.empty() : Optional.of(places.getFirst());
  }

  /// Distinct files reported by the call, in display order. A shell call's paths come from its
  /// diffs so its command remains the primary subject. Other calls combine locations, input and
  /// diffs so a permission card can show every reported file.
  public static List<AgentSaid> files(AgentFields fields, @Nullable Path site) {
    if (!command(fields)) return places(fields, site);
    var written = new LinkedHashSet<AgentSaid>();
    for (var change : changes(fields)) written.add(inSite(change.path(), site));
    return List.copyOf(written);
  }

  /// A text the call's input gives under `key`, or nothing.
  static Optional<AgentSaid> given(AgentFields fields, String key) {
    return input(fields).get(key) instanceof AgentSaid said && !said.isBlank()
        ? Optional.of(said)
        : Optional.empty();
  }

  static Map<?, ?> input(AgentFields fields) {
    return fields.tree().get("rawInput") instanceof Map<?, ?> raw ? raw : Map.of();
  }

  /// The files the call names, each once: in its locations, in its input and over its diffs.
  private static List<AgentSaid> places(AgentFields fields, @Nullable Path site) {
    var places = new LinkedHashSet<AgentSaid>();
    for (var set : placeSets(fields, site)) places.addAll(set);
    return List.copyOf(places);
  }

  private static List<LinkedHashSet<AgentSaid>> placeSets(AgentFields fields, @Nullable Path site) {
    var located = new LinkedHashSet<AgentSaid>();
    if (fields.tree().get("locations") instanceof List<?> locations)
      for (var location : locations)
        if (location instanceof Map<?, ?> place
            && place.get("path") instanceof AgentSaid path
            && !path.isBlank()) located.add(inSite(path, site));
    var given = new LinkedHashSet<AgentSaid>();
    // Every one is read: a call that names two paths touches both, whichever key comes first.
    for (var key : List.of("file_path", "path", "notebook_path"))
      if (input(fields).get(key) instanceof AgentSaid path && !path.isBlank())
        given.add(inSite(path, site));
    var written = new LinkedHashSet<AgentSaid>();
    for (var change : changes(fields)) written.add(inSite(change.path(), site));
    return List.of(located, given, written);
  }

  /// Whether the call names different files in its locations, its input and its diffs.
  private static boolean placesDiffer(AgentFields fields, Path site) {
    LinkedHashSet<AgentSaid> first = null;
    for (var set : placeSets(fields, site)) {
      if (set.isEmpty()) continue;
      if (first == null) first = set;
      else if (!first.equals(set)) return true;
    }
    return false;
  }

  /// Whether the call runs a shell command, by its kind or by the command it carries.
  public static boolean command(AgentFields fields) {
    return !fields.word("kind", "execute").isEmpty() || input(fields).get("command") != null;
  }

  /// The reported command, subject to display limits. Non-string values such as argument lists are
  /// rendered as JSON so their structure stays visible.
  static Optional<AgentSaid> commandOf(AgentFields fields) {
    var command = input(fields).get("command");
    if (command == null) return Optional.empty();
    var said =
        command instanceof AgentSaid text
            ? text
            : AgentSaid.cut(
                Json.encode(plain(command)), AgentLimits.COMMAND, AgentLimits.COMMAND_LINES);
    return said.isBlank() ? Optional.empty() : Optional.of(said);
  }

  private static @Nullable Object plain(@Nullable Object value) {
    if (value instanceof AgentSaid said) return said.raw();
    if (value instanceof AgentFields.Cut cut) return "… " + cut.more() + " more";
    if (value instanceof Map<?, ?> map) {
      var copy = new LinkedHashMap<String, @Nullable Object>();
      map.forEach((key, item) -> copy.put(String.valueOf(key), plain(item)));
      return copy;
    }
    if (value instanceof List<?> items) return items.stream().map(AgentToolText::plain).toList();
    return value;
  }

  /// Display text for an adapter's permission request.
  ///
  /// The card attributes the reported operation to the agent because Studio cannot verify what the
  /// adapter will execute. The user responds to the permission request through the adapter.
  ///
  /// @param kind the call classification shared with its transcript row
  /// @param says the heading that attributes the operation to the agent
  /// @param exact the reported command, path or other subject within protocol display limits, or
  ///   empty when absent
  /// @param unsaid the message used when the subject is absent
  /// @param described the agent's title when the subject is absent, displayed separately from the
  ///   missing-subject message
  /// @param files the distinct reported paths from [AgentToolText#files]
  /// @param changes the proposed changes and their corresponding files
  /// @param places the combined paths when at least two nonempty sources disagree, or an empty list
  /// @param moreContent how many content blocks past [AgentLimits#CONTENT_BLOCKS] were sent
  /// @param caution the consequence associated with allowing this kind of call, or an empty string
  public record Asked(
      Kind kind,
      String says,
      Optional<AgentSaid> exact,
      String unsaid,
      AgentSaid described,
      List<AgentSaid> files,
      List<Change> changes,
      List<AgentSaid> places,
      int moreContent,
      String caution) {}

  /// What Studio can say in plain words about a request to run its own engine.
  ///
  /// @param heading the question the card asks
  /// @param line what the engine does and where, in one sentence
  public record EngineEffect(String heading, String line) {}

  /// The plain words for a command that is one of Studio's own engine's changing subcommands: a
  /// simple command whose program is Studio's engine and whose first word after `--json` is `plan`,
  /// `render` or `fmt` without `--check`. Studio writes nothing about any other command, since it
  /// cannot know what a shell command it did not write will do.
  ///
  /// @param network whether the request asks for a sandboxed command to reach a host
  /// @param policy the rules in force, or null before there are any
  public static Optional<EngineEffect> engineEffect(
      AgentFields fields, boolean network, @Nullable AgentPolicy policy) {
    if (policy == null || network) return Optional.empty();
    var command = AgentCall.of(false, fields, policy).command();
    if (command == null || !command.simple() || command.tokens().isEmpty()) return Optional.empty();
    if (!AgentCommand.studioEngine(command.tokens().getFirst(), policy)) return Optional.empty();
    var rest = command.afterJson();
    if (rest.isEmpty()) return Optional.empty();
    return switch (rest.getFirst()) {
      case "plan" ->
          Optional.of(
              new EngineEffect(
                  "Create a plan?",
                  "The agent wants to create a plan of this site’s design. The engine saves the"
                      + " plan in this site and reaches no server."));
      case "render" ->
          Optional.of(
              new EngineEffect(
                  "Render plan images?",
                  "The agent wants to render images of a plan. The engine saves them in this site"
                      + " and reaches no server."));
      case "fmt" ->
          rest.contains("--check")
              ? Optional.empty()
              : Optional.of(
                  new EngineEffect(
                      "Format design and kit files?",
                      "The agent wants to rewrite the formatting of design and kit files in this"
                          + " site. When the turn ends, Review shows the changes and names any file it"
                          + " can’t restore."));
      default -> Optional.empty();
    };
  }

  /// Formats a permission request without a sandbox network override.
  public static Asked asked(AgentFields fields, Path site) {
    return asked(fields, site, false);
  }

  /// Formats a permission request using the tool-call fields merged so far.
  ///
  /// @param network whether Claude Code is asking for a sandboxed command to reach a host. This
  ///   uses the host as the subject.
  public static Asked asked(AgentFields fields, Path site, boolean network) {
    var kind = network ? Kind.NETWORK : kind(fields);
    var exact = network ? given(fields, "host") : subject(fields, site);
    var title = exact.isPresent() ? AgentSaid.nothing() : title(fields);
    var files = files(fields, site);
    // The count is Studio's, so a request for several files says so before any of their names.
    var many = kind != Kind.TERMINAL && files.size() > 1 ? " " + files.size() + " files:" : ":";
    var says =
        switch (kind) {
          case TERMINAL -> "The agent says it will run:";
          case WRITE -> "The agent says it will write" + many;
          case READ -> "The agent says it will read" + many;
          case DELETE -> "The agent says it will delete" + many;
          case MOVE -> "The agent says it will move" + many;
          case FETCH -> "The agent says it will fetch:";
          case WEB_SEARCH -> "The agent says it will search the web for:";
          case NETWORK -> "The agent says a command will connect to:";
          case HELPER -> "The agent says it will start a helper agent to:";
          case SEARCH, OTHER -> "The agent says it will use" + many;
        };
    var unsaid =
        switch (kind) {
          case TERMINAL -> "The agent did not say what command.";
          case WRITE, READ, DELETE, MOVE -> "The agent did not say what file.";
          case FETCH -> "The agent did not say what page.";
          case WEB_SEARCH -> "The agent did not say what it will search for.";
          case NETWORK -> "The agent did not say what host.";
          case HELPER -> "The agent did not say what the helper agent is for.";
          case SEARCH, OTHER -> "The agent did not say what this tool does.";
        };
    // Describe consequences specific to the operation so the warning adds to the heading.
    var caution =
        switch (kind) {
          case TERMINAL ->
              "Studio can’t check what a command will do. Read it before you allow it.";
          case WRITE, DELETE, MOVE ->
              "When the turn ends, Review shows changes to design files, to kit files under data"
                  + " and to data files that a design names, and names any kit it can’t restore. It"
                  + " may leave out any other file.";
          case READ, SEARCH -> "What the agent reads is sent to its model.";
          case FETCH, WEB_SEARCH ->
              "This is a network request. If you allow it, what it names leaves your computer, and"
                  + " what comes back is sent to the agent’s model.";
          // The card already says what a network request is, in a sentence of its own.
          case NETWORK -> "";
          case HELPER -> HELPER_PERMISSIONS;
          case OTHER ->
              "Studio can’t check this. If you allow it, the agent does it with your permissions.";
        };
    int more = 0;
    if (fields.tree().get("content") instanceof List<?> blocks
        && !blocks.isEmpty()
        && blocks.getLast() instanceof AgentFields.Cut cut) more = cut.more();
    return new Asked(
        kind,
        says,
        exact,
        unsaid,
        title,
        files,
        changes(fields),
        placesDiffer(fields, site) ? places(fields, site) : List.of(),
        more,
        caution);
  }

  /// What a helper agent may do, said on its card and under its row.
  public static final String HELPER_PERMISSIONS =
      "A helper agent works with the same permissions as this agent. Its tool calls show under"
          + " this row, and any that need your permission ask here the same way.";

  /// The agent's own title for the call, or nothing.
  public static AgentSaid title(AgentFields fields) {
    return fields.tree().get("title") instanceof AgentSaid title ? title : AgentSaid.nothing();
  }

  /// What the call printed, or nothing.
  public static AgentSaid output(AgentFields fields) {
    return fields.tree().get("rawOutput") instanceof AgentSaid output
        ? output
        : AgentSaid.nothing();
  }

  /// How the call is going: `pending`, `in_progress`, `completed` or `failed`.
  public static String status(AgentFields fields) {
    var status = fields.word("status", "in_progress", "completed", "failed");
    return status.isEmpty() ? "pending" : status;
  }

  /// Whether the call is Claude Code's request for a sandboxed command to reach a host, by the tool
  /// name the call was given, as [AgentProtocol.PermissionRequest#network] tells a request.
  public static boolean network(AgentProtocol.ToolCall tool) {
    if (tool.name().code().equals("SandboxNetworkAccess")) return true;
    return tool.fields().tree().get("_meta") instanceof Map<?, ?> metadata
        && metadata.get("claudeCode") instanceof Map<?, ?> claude
        && claude.get("toolName") instanceof AgentSaid name
        && name.code().equals("SandboxNetworkAccess");
  }

  /// The tool's name for the complete transcript: the one the agent's client gave, or its title.
  public static AgentSaid name(ToolCall tool) {
    if (!tool.name().isBlank()) return tool.name();
    if (tool.fields().tree().get("_meta") instanceof Map<?, ?> metadata
        && metadata.get("claudeCode") instanceof Map<?, ?> claude
        && claude.get("toolName") instanceof AgentSaid name) return name;
    return tool.title();
  }

  /// The lines a write changes, as a diff reads: `+` for a line it adds, `-` for one it removes.
  /// Unchanged lines far from a change are left out and marked with `…`.
  ///
  /// This compares the two texts, which takes time that grows with them. It is only for a change
  /// that is [Change#comparable], and never for the event thread.
  public static String diff(Change change) {
    var diff =
        TextDiff.of(change.before() == null ? "" : change.before().raw(), change.after().raw());
    var rows = diff.rows();
    var hidden = new boolean[rows.size()];
    for (var fold : diff.folds())
      for (int row = fold.start(); row < fold.end(); row++) hidden[row] = true;
    var text = new StringBuilder();
    for (int i = 0; i < rows.size(); i++) {
      if (hidden[i]) {
        if (i == 0 || !hidden[i - 1]) text.append("…\n");
        continue;
      }
      var row = rows.get(i);
      text.append(
              switch (row.kind()) {
                case ADDED -> "+ ";
                case REMOVED -> "- ";
                case CONTEXT -> "  ";
              })
          .append(AgentSaid.cut(row.text(), AgentLimits.DIFF, 1).code())
          .append('\n');
    }
    return text.toString().stripTrailing();
  }

  /// What stands for the lines of a write that is not compared: the first and the last lines of the
  /// new text Studio took in, and how much is between them. It reads the text once.
  public static String uncompared(Change change, String why) {
    var raw = change.after().raw();
    // A line break that ends the text starts no line.
    if (raw.endsWith("\n")) raw = raw.substring(0, raw.length() - 1);
    var lines = raw.split("\n", -1);
    var text = new StringBuilder(why);
    text.append(" The new text starts:\n");
    int head = Math.min(ENDS, lines.length);
    for (int at = 0; at < head; at++) text.append("+ ").append(line(lines[at])).append('\n');
    int tail = Math.max(head, lines.length - ENDS);
    if (tail > head)
      text.append("… ").append(String.format("%,d", tail - head)).append(" lines …\n");
    for (int at = tail; at < lines.length; at++)
      text.append("+ ").append(line(lines[at])).append('\n');
    if (change.after().isCut())
      text.append("… ")
          .append(String.format("%,d", change.after().moreLines()))
          .append(" more lines not shown");
    return text.toString().stripTrailing();
  }

  private static String line(String raw) {
    return AgentSaid.cut(raw, AgentLimits.TITLE, 1).code();
  }

  /// One line for a collapsed transcript row, in two parts that are drawn apart.
  ///
  /// @param studio Studio's word for what the call is
  /// @param agents what the agent says it acts on, cut to [#ROW_LIMIT] characters of its first line
  ///   and already in code mode, or an empty string
  public record Row(String studio, String agents) {
    /// Both parts as one sentence, for a screen reader.
    public String spoken() {
      return agents.isEmpty() ? studio : studio + ": " + agents;
    }
  }

  public static Row row(AgentFields fields, Path site) {
    return row(fields, site, false);
  }

  /// @param network whether the call is Claude Code's request for a sandboxed command to reach a
  ///   host, which [#network(ToolCall)] tells from the call's tool name
  public static Row row(AgentFields fields, Path site, boolean network) {
    if (network) {
      // Its kind is other, so the row read "Agent tool": its one fact is the host.
      var host = given(fields, "host").map(said -> said.codeLine(ROW_LIMIT)).orElse("");
      return new Row(host.isEmpty() ? Kind.NETWORK.bare : Kind.NETWORK.verb, host);
    }
    var kind = kind(fields);
    var subject = subject(fields, site).map(said -> said.codeLine(ROW_LIMIT)).orElse("");
    // A file search title can name the pattern that the first reported path omits.
    if (kind == Kind.SEARCH || kind == Kind.OTHER) subject = title(fields).codeLine(ROW_LIMIT);
    var files = files(fields, site);
    if (kind != Kind.TERMINAL
        && kind != Kind.SEARCH
        && kind != Kind.OTHER
        && kind != Kind.HELPER
        && files.size() > 1) {
      // Several files: Studio's part says how many, so the row never reads as the first alone.
      var names = new StringBuilder();
      for (var file : files) {
        if (!names.isEmpty()) names.append(", ");
        names.append(file.codeLine(ROW_LIMIT));
        if (names.length() > ROW_LIMIT) break;
      }
      if (names.length() > ROW_LIMIT) names.replace(ROW_LIMIT - 1, names.length(), "…");
      return new Row(kind.verb + " " + files.size() + " files", names.toString());
    }
    return new Row(subject.isEmpty() ? kind.bare : kind.verb, subject);
  }

  /// The files the call writes and their text, from the protocol's diff content.
  public static List<Change> changes(AgentFields fields) {
    var found = new ArrayList<Change>();
    if (fields.tree().get("content") instanceof List<?> blocks)
      for (var block : blocks)
        if (block instanceof Map<?, ?> item
            && item.get("type") instanceof AgentSaid type
            && type.raw().equals("diff")
            && item.get("path") instanceof AgentSaid path
            && item.get("newText") instanceof AgentSaid after)
          found.add(
              new Change(path, item.get("oldText") instanceof AgentSaid old ? old : null, after));
    return List.copyOf(found);
  }

  /// The text content the call carries besides its diffs, such as the description of a command.
  public static AgentSaid notes(AgentFields fields) {
    var text = new StringBuilder();
    boolean cut = false;
    if (fields.tree().get("content") instanceof List<?> blocks)
      for (var block : blocks)
        if (block instanceof Map<?, ?> item
            && item.get("type") instanceof AgentSaid type
            && type.raw().equals("content")
            && item.get("content") instanceof Map<?, ?> content
            && content.get("type") instanceof AgentSaid kind
            && kind.raw().equals("text")
            && content.get("text") instanceof AgentSaid words
            && !words.isBlank()) {
          if (!text.isEmpty()) text.append('\n');
          text.append(words.raw().strip());
          cut |= words.isCut();
        }
    if (cut) text.append("\n(cut)");
    return AgentSaid.of(text.toString());
  }

  /// Displays an absolute path lexically inside the site as a relative path. Path resolution and
  /// access checks are the adapter's responsibility.
  public static AgentSaid inSite(AgentSaid said, @Nullable Path site) {
    if (site == null || said.isCut()) return said;
    try {
      var file = Path.of(said.raw());
      var root = site.toAbsolutePath().normalize();
      if (file.isAbsolute() && file.normalize().startsWith(root) && !file.normalize().equals(root))
        return AgentSaid.of(root.relativize(file.normalize()).toString());
    } catch (InvalidPathException strange) {
      // An agent may name something that is not a path here. It is shown as it came.
    }
    return said;
  }
}
