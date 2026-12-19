package org.assemblyengine.studio.agent;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/// A command an agent says it will run, read the way [AgentGate] needs it.
///
/// Studio cannot see what runs, so this reads only what the agent reported. A command is simple
/// when it is a program and words, with nothing a shell reads as more: no `; & | < > $ ( ) { }`,
/// backtick, quote, backslash, glob character, line break or character outside plain printable
/// ASCII. Only a simple command can be allowed by a quiet form or a grant. Any other command is
/// still searched for an engine subcommand Studio refuses.
///
/// @param tokens the words of the command. A command sent as a list keeps its elements.
/// @param simple whether the command is a program and plain words
record AgentCommand(List<String> tokens, boolean simple) {
  /// The characters a shell reads as a break between commands or a substitution.
  private static final String BREAKS = ";&|<>$(){}`";

  /// The characters a shell reads as more than a word: the breaks, quoting, and the characters that
  /// make a word a pattern or a home folder.
  private static final String SPECIAL = BREAKS + "'\"\\*?[]~!#";

  AgentCommand {
    tokens = List.copyOf(tokens);
  }

  /// The command the call reports, or nothing when it reports none.
  static Optional<AgentCommand> of(AgentFields call) {
    var sent = AgentToolText.input(call).get("command");
    if (sent instanceof AgentSaid text) return Optional.of(parse(text));
    if (sent instanceof List<?> items) return Optional.of(parse(items));
    return Optional.empty();
  }

  private static AgentCommand parse(AgentSaid text) {
    var raw = text.raw();
    boolean plain = !text.isCut() && plain(raw, true);
    return new AgentCommand(plain ? split(raw) : scan(raw), plain && !raw.isBlank());
  }

  /// A command sent as a list is matched on its elements. It is simple only when every element is
  /// one plain word, since an element with a space in it may be a whole command line for a shell.
  private static AgentCommand parse(List<?> items) {
    var words = new ArrayList<String>();
    boolean simple = !items.isEmpty();
    for (var item : items) {
      if (item instanceof AgentSaid said && !said.isCut()) {
        words.add(said.raw());
        simple &= !said.raw().isEmpty() && plain(said.raw(), false);
      } else {
        simple = false;
        if (item instanceof AgentSaid said) words.addAll(scan(said.raw()));
      }
    }
    if (!simple) {
      // A command that is not plain is searched as text: a shell given an element reads it whole.
      var scanned = new ArrayList<String>();
      for (var word : words) scanned.addAll(scan(word));
      words = scanned;
    }
    return new AgentCommand(words, simple);
  }

  private static boolean plain(String text, boolean spaces) {
    for (int at = 0; at < text.length(); at++) {
      char c = text.charAt(at);
      boolean space = c == ' ';
      if (space ? !spaces : c < '!' || c > '~') return false;
      if (SPECIAL.indexOf(c) >= 0) return false;
    }
    return true;
  }

  private static List<String> split(String text) {
    var words = new ArrayList<String>();
    for (var word : text.split(" ")) if (!word.isEmpty()) words.add(word);
    return words;
  }

  /// The words of a command that is not plain, with quotes and backslashes removed as a shell
  /// would, so `"ae" apply` and `a''e apply` are read as `ae apply`, and with everything else a
  /// shell reads as a break between commands treated as a space.
  private static List<String> scan(String text) {
    var cleaned = new StringBuilder();
    for (char c : text.toCharArray()) {
      if (c == '\'' || c == '"' || c == '\\') continue;
      boolean breaks = BREAKS.indexOf(c) >= 0 || Character.isWhitespace(c) || c < ' ';
      cleaned.append(breaks ? ' ' : c);
    }
    return split(cleaned.toString());
  }

  /// The words after the program.
  List<String> arguments() {
    return tokens.isEmpty() ? List.of() : tokens.subList(1, tokens.size());
  }

  /// The refused engine subcommand the command names, or nothing. An engine subcommand is refused
  /// wherever it stands after an engine program, so no way of writing a chain or a wrapper such as
  /// `env ae apply` gets by.
  Optional<String> refused(AgentPolicy policy) {
    boolean engine = false;
    for (var word : tokens) {
      if (engine && AgentPolicy.REFUSED.contains(word)) return Optional.of(word);
      engine |= engineName(word, policy);
    }
    return Optional.empty();
  }

  /// Whether `word` names an engine program, by its path or by its file name in any folder.
  static boolean engineName(String word, AgentPolicy policy) {
    var name = fileName(word);
    if (name.equals("ae") || name.equals("assembly")) return true;
    return policy.engine().map(path -> path.getFileName().toString().equals(name)).orElse(false);
  }

  /// Whether `word` is the program Studio checks this site with: its path, or its bare name, which
  /// the agent's search path (the engine's folder first) resolves to it.
  static boolean studioEngine(String word, AgentPolicy policy) {
    if (policy.engine().isEmpty()) return false;
    var engine = policy.engine().get();
    if (!word.contains("/")) return word.equals(engine.getFileName().toString());
    try {
      return Path.of(word).isAbsolute() && Path.of(word).normalize().equals(engine);
    } catch (InvalidPathException odd) {
      return false;
    }
  }

  private static String fileName(String word) {
    return word.substring(word.lastIndexOf('/') + 1);
  }

  /// The subcommand of an engine command in the form `<program> [--json] <subcommand> ...`, or
  /// nothing when the word after them is an option or there is none.
  Optional<String> subcommand() {
    var rest = afterJson();
    return rest.isEmpty() || rest.getFirst().startsWith("-")
        ? Optional.empty()
        : Optional.of(rest.getFirst());
  }

  /// The words after the program and one `--json`.
  List<String> afterJson() {
    var arguments = arguments();
    return !arguments.isEmpty() && arguments.getFirst().equals("--json")
        ? arguments.subList(1, arguments.size())
        : arguments;
  }

  /// Whether the command passed `--json`, which changes how the engine prints and nothing else.
  boolean json() {
    return !arguments().isEmpty() && arguments().getFirst().equals("--json");
  }

  /// The words of the command as one line, for a person.
  String line() {
    return String.join(" ", tokens);
  }
}
