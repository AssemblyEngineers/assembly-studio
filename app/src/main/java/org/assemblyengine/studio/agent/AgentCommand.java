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
/// @param pathWords the words of the command as a path in it would be read: like `tokens`, but a
///   `$` and a `~` stay in the word, so `$HOME/x` and `~/x` can be told from `HOME/x` and `x`
record AgentCommand(List<String> tokens, boolean simple, List<String> pathWords) {
  /// The characters a shell reads as a break between commands or a substitution.
  private static final String BREAKS = ";&|<>$(){}`";

  /// The breaks that leave a `$` or a `~` in the word it starts, which a path in a command may
  /// hold.
  private static final String PATH_BREAKS = ";&|<>()`";

  /// The characters a shell reads as more than a word: the breaks, quoting, and the characters that
  /// make a word a pattern or a home folder.
  private static final String SPECIAL = BREAKS + "'\"\\*?[]~!#";

  AgentCommand {
    tokens = List.copyOf(tokens);
    pathWords = List.copyOf(pathWords);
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
    return new AgentCommand(
        plain ? split(raw) : scan(raw, BREAKS), plain && !raw.isBlank(), scan(raw, PATH_BREAKS));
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
        if (item instanceof AgentSaid said) words.addAll(scan(said.raw(), BREAKS));
      }
    }
    var pathWords = new ArrayList<String>();
    for (var word : words) pathWords.addAll(scan(word, PATH_BREAKS));
    if (!simple) {
      // A command that is not plain is searched as text: a shell given an element reads it whole.
      var scanned = new ArrayList<String>();
      for (var word : words) scanned.addAll(scan(word, BREAKS));
      words = scanned;
    }
    return new AgentCommand(words, simple, pathWords);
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
  /// would, so `"ae" apply` and `a''e apply` are read as `ae apply`, and with everything in
  /// `breaks` and every line break treated as a space.
  private static List<String> scan(String text, String breaks) {
    var cleaned = new StringBuilder();
    for (char c : text.toCharArray()) {
      if (c == '\'' || c == '"' || c == '\\') continue;
      boolean breaking = breaks.indexOf(c) >= 0 || Character.isWhitespace(c) || c < ' ';
      cleaned.append(breaking ? ' ' : c);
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
    var world = policy.world();
    for (var word : tokens) {
      if (engine && AgentPolicy.REFUSED.contains(word)) return Optional.of(word);
      // Only a single, validated plan has arguments we can distinguish from subcommands.
      // An assembly can itself be named after a refused command.
      if (engine && world != null && word.equals("plan"))
        return plansAssembly(world.assembly()) ? Optional.empty() : Optional.of(word);
      engine |= engineName(word, policy);
    }
    return Optional.empty();
  }

  private boolean plansAssembly(String assembly) {
    if (!simple) return false;
    var args = afterJson();
    return (args.size() == 7 || args.size() == 9 && args.get(7).equals("--stage"))
        && args.getFirst().equals("plan")
        && args.get(1).equals("--snapshot")
        && args.get(2).matches("(?:sha256:)?[0-9a-f]{1,64}")
        && args.get(3).equals("--registry")
        && args.get(4).matches("(?:sha256:)?[0-9a-f]{1,64}")
        && args.get(5).equals("--assembly")
        && args.get(6).equals(assembly)
        && (args.size() == 7 || args.get(8).matches("[1-9][0-9]{0,6}"));
  }

  /// Whether `word` names an engine program, by its path or by its file name in any folder. Names
  /// are compared without regard to case, because a Mac's files are: `AE apply` runs the engine
  /// there. [#studioEngine] stays exact, so a name that only differs in case is refused whenever it
  /// is an engine subcommand and is never one of the quiet forms.
  static boolean engineName(String word, AgentPolicy policy) {
    var name = fileName(word);
    if (name.equalsIgnoreCase("ae") || name.equalsIgnoreCase("assembly")) return true;
    return policy
        .engine()
        .map(path -> path.getFileName().toString().equalsIgnoreCase(name))
        .orElse(false);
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
