// Copied from engine/logging in assembly-engine by update_pin.py. Change the original.
package org.assemblyengine.logging;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Takes out of a log line what a user would not want to send to someone else: where their home
/// folder is, which servers they use, and passwords and keys.
///
/// This is the second line of defense. It knows addresses and secrets by their shape, so it cannot
/// see that a plain word is a user's or a server's name. Code that logs must leave those out
/// itself.
///
/// Every pattern is bounded or possessive, so that a long line takes no more time than its length.
final class Masking {
  /// What to look for, and what stands there instead.
  record Rule(Pattern pattern, String replacement) {
    String apply(CharSequence text) {
      return pattern.matcher(text).replaceAll(replacement);
    }
  }

  private static final String SERVER = "[server]";
  private static final String REMOVED = "[removed]";
  private static final String SECRET_WORD =
      "(?:password|passwd|passphrase|secret|token|api[-_]?key|private[-_]?key|access[-_]?key"
          + "|credential)";
  private static final String PASSWORD = "pass(?:word|wd|phrase)";
  // A text in quotes, in which a backslash protects the next character. The quotes may have
  // backslashes themselves, as in JSON that stands in a string. There four of them are one
  // backslash of the text, and three before a quote are a quote of the text.
  private static final String QUOTED =
      "\\\\\"(?:[^\"\\\\\\n]|\\\\{4}|\\\\{3}\"|\\\\(?!\"))*+(?:\\\\\")?"
          + "|\"(?:[^\"\\\\\\n]|\\\\.)*+\"?|'(?:[^'\\\\\\n]|\\\\.)*+'?";
  // The quote that may end a name or start a value, in JSON that stands in strings of strings too.
  private static final String QUOTE = "\\\\{0,7}[\"']?";
  // A text up to a space. A separator before the space is not part of it.
  private static final String WORD = "(?:[^\\s,;&]|[,;&](?!\\s|$))++";
  // An element of a list as Java prints it, up to the next comma and space or the closing bracket.
  private static final String ELEMENT = "(?:[^,\\]\\r\\n]|,(?!\\s)|\\](?!\\s|[\\]),.;:]|$))++";
  private static final String SECRET_OPTION =
      "--(?:[\\w-]{0,30}" + SECRET_WORD + "[\\w-]{0,20}|(?:[\\w-]{0,30}-)?key)";
  // What a compiler calls a token. Only these words say so: "invalid token: foo" may be a secret.
  private static final String SYNTAX = "(?<=\\bunexpected )token:\\s{1,3}\\S{1,15}(?:\\s|$)";
  private static final String FAULT = "[\\w-]{0,40}(?:exception|error):";
  // The name of a server's key in servers.json and in the settings of the sync mod, alone or at the
  // end of a longer name such as serverKey, but not in a word such as monkey. An escaped line break
  // or tab may stand before it.
  private static final String KEY_NAME =
      "(?:(?:(?<![A-Za-z])|(?<=\\\\[nrt]))(?i:key)|(?<=[a-z])Key|(?i:serverkey)|(?<=-D)key)";
  // A word that is long enough for a key. With a dot or a slash in it, it needs a digit as well, or
  // it may be the name of a class or a path. The search for the digit ends at any blank, also at
  // one
  // that does not break the line, or it would run on to the end of the text from every key.
  private static final String LONG_KEY =
      "[\"'`]?(?:[\\w-]{32}|(?=[^\\s\\h\\d]*+\\d)[\\w.~+/-]{32})";
  // What else the Engine calls a key: a fingerprint and the keys of transactions. A server's key
  // has no colon, so it never looks like one of these.
  private static final String OTHER_KEY =
      QUOTE + "(?:sha256:|fidelity:|p-[0-9a-f]{16}:)|\\[removed\\]";
  // Between the name of a key and the key. Only a key in quotes may stand on the next line, because
  // a message that ends in "key:" may have a stack trace there.
  private static final String KEY_SEPARATOR = "\\s*+[:=](?:\\h*+|\\s*+(?=\\\\*+[\"']))";
  // Around the separator of a secret. Settings may be aligned with any number of blanks.
  private static final String BLANKS = "(?:\\h*+|\\s{0,3})";
  // A message such as "unknown key: serverKey = ..." names a setting where the secret would be.
  private static final String SETTING =
      ("[\\[{(]*+[\"'\\\\]*+[\\w.-]{0,40}(?:(?i:" + SECRET_WORD + ")[\\w-]{0,20}|(?-i:" + KEY_NAME)
          + ("))[\"'\\\\]*+(?:\\h*+[:=]\\h*+|\\h++(?=" + LONG_KEY + "))")
          + ("|[\\[(\"']*+(?i:" + SECRET_OPTION + ")[\"']?,?\\s{1,3}");
  // A secret after its name. A setting that stands there goes together with its value.
  private static final String VALUE =
      ("(?:(?:" + QUOTED + ")(?![\"'\\\\]*+\\h*+[:=])")
          + ("|(?:" + SETTING + ")?(?:" + QUOTED + "|" + WORD + "))");

  // A word in the name of a home folder.
  private static final String NAME = "[^/\\\\\\s:\"',;=?]++";
  // What follows is an option or announces a key, so it is not a word of such a name. Key is also a
  // surname, which the path goes on after.
  private static final String NO_KEY =
      "(?!--|[\\w-]{0,20}" + KEY_NAME + "\\b(?!/|\\\\{1,2}(?![\"'\\\\])))";
  private static final String NUMBER = "(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)";
  private static final String PORT = "(?::\\d{1,5})?";
  private static final String FILE =
      "\\.(?:java|kts?|ae|json|toml|py|md|log|txt|xml|ya?ml|gradle|properties)";

  private static final List<Rule> RULES =
      List.of(
          // Secrets, before anything takes their lines apart.
          rule("(?i)(authorization[\"']?" + BLANKS + "[:=]\\s{0,3})[^\\r\\n]++", "$1" + REMOVED),
          rule("(?i)\\b(bearer\\s{1,3})[\\w.~+/=-]++", "$1" + REMOVED),
          // A server's key may start like one of these tokens and go on after its end.
          rule("\\b(?:gh[pousr]_|github_pat_|sk-)[\\w-]{10,}+(?:[.~+/=-]++\\w++)*+=*+", REMOVED),
          rule(
              "(?s)-----BEGIN [A-Z ]{0,30}PRIVATE KEY-----.*?"
                  + "(?:-----END [A-Z ]{0,30}PRIVATE KEY-----|\\z)",
              REMOVED),
          // A password may consist of several words, so without quotes the whole line goes.
          rule(
              ("(?i)(" + PASSWORD + "(?!" + FAULT + ")[\\w-]{0,20}:\\s{1,3})")
                  + "(?![\"'])[^\\r\\n]++",
              "$1" + REMOVED),
          rule(
              ("(?i)((?!" + SYNTAX + ")" + SECRET_WORD + "(?!" + FAULT + ")")
                  + ("[\\w-]{0,20}" + QUOTE + BLANKS + "[:=]" + BLANKS + ")" + VALUE),
              "$1" + REMOVED),
          rule(
              ("(?i)(" + SECRET_OPTION + "[\"']?\\s{0,3},\\s{0,3})")
                  + ("(?:" + QUOTED + "|" + ELEMENT + ")"),
              "$1" + REMOVED),
          rule(
              ("(?i)(" + SECRET_OPTION + "\\s{1,3}(?:[:=]\\s{1,3})?+)")
                  + ("(?:" + QUOTED + "|\\S++)"),
              "$1" + REMOVED),
          // A server's key that is joined to an address or a path, before their rules take its
          // name.
          rule(
              ("((?<=\\S)[^\\s\\w.-][\\w.-]{0,40}" + KEY_NAME + QUOTE)
                  + ("(?:" + KEY_SEPARATOR + "|\\h++(?=" + LONG_KEY + ")))")
                  + ("(?!\\s|" + OTHER_KEY + ")" + VALUE),
              "$1" + REMOVED),
          // Servers.
          rule("(?i)\\b([a-z][a-z0-9+.-]{0,15}://)[^/\\s\"'<>]++", "$1" + SERVER),
          // A version such as 25.0.5.1+1 has the shape of an address, except for what follows it.
          rule("(?<![\\w.])" + NUMBER + "(?:\\." + NUMBER + "){3}(?![\\d+]|\\.\\d)" + PORT, SERVER),
          rule("\\[?" + ipv6() + "(?:%\\w{1,20})?(?:\\]" + PORT + ")?", SERVER),
          rule("(?<![\\w.-])[\\w.-]++/(?:<unresolved>" + PORT + "|\\[server\\])", SERVER),
          rule("(UnknownHostException: )[^\\s:]++", "$1" + SERVER),
          // A user at a host. After the @ of a module comes a digit, after that of an object no
          // dot.
          rule("(?<![\\w.+-])[\\w.+-]++@[a-zA-Z][\\w-]*+(?:\\.[\\w-]++)++" + PORT, SERVER),
          // A name with a dot and a port, unless it is a file with a line, or a line and a column.
          // After "key" the digits may be the start of a key, which the last rules take as a whole.
          rule(
              ("(?<![\\w.-])[\\w-]++(?:\\.[\\w-]++)++(?<!" + FILE + "|" + KEY_NAME + ")")
                  + ":\\d{2,5}(?!\\w|:\\d)",
              SERVER),
          // Any name with five digits, like the usual ports of a game server. Few files have that
          // many lines. It also takes "pid:40406", so write a number as "pid=40406" or "pid 40406".
          rule(
              ("(?<![\\w.:-])[a-zA-Z][\\w-]*+(?:\\.[\\w-]++)*+(?<!\\.(?:java|kt)|" + KEY_NAME + ")")
                  + ":\\d{5}(?!\\w|:\\d)",
              SERVER),
          // Home folders of other users, after the secrets, which may have a slash as well. Words
          // after a space belong to the name only when the path goes on after them and the last one
          // starts with a letter that is not small, unlike "and a/b". A number may follow it.
          rule(
              ("(/Users/|/home/|\\\\Users\\\\{1,2})" + NAME)
                  + ("(?:(?: " + NO_KEY + NAME + ")? (?=\\(?[\\p{L}&&[^\\p{Ll}]])")
                  + (NO_KEY + NAME + "(?: \\d++)?(?=[/\\\\]))?"),
              "$1[user]"),
          // The key of a server can be any word. It comes last, because it takes only one word and
          // would leave the rest of an address. In a properties file there may be only a space
          // before it. Then a short one is told from a sentence only when the line has nothing
          // else.
          rule(
              ("(" + KEY_NAME + QUOTE + "(?:" + KEY_SEPARATOR + "|\\h++(?=" + LONG_KEY + ")))")
                  + ("(?!\\s|" + OTHER_KEY + ")" + VALUE),
              "$1" + REMOVED),
          rule(
              "(?m)(^\\h*+(?i:key)\\h++)(?![:=]|" + OTHER_KEY + ")\\S++(?=\\h*+$)",
              "$1" + REMOVED));

  private final List<Rule> rules = new ArrayList<>();

  /// Masks for the user with this home folder.
  Masking(Path home) {
    // Some service accounts have the root of the file system as their home folder, or none at all.
    // Either would be found everywhere.
    if (home.isAbsolute() && home.getNameCount() > 0) {
      String path = home.toString();
      String uri = home.toUri().getRawPath();
      var forms = new ArrayList<String>();
      forms.add(path.replace("\\", "\\\\"));
      forms.add(path);
      forms.add(path.replace('\\', '/'));
      forms.add(uri.endsWith("/") ? uri.substring(0, uri.length() - 1) : uri);
      for (String form : forms.stream().distinct().toList()) {
        rules.add(rule("(?i)" + Pattern.quote(form) + "(?![\\w-]|\\.\\w)", "~"));
      }
    }
    rules.addAll(RULES);
  }

  /// The rules in the order in which they apply, so that a test can count what each of them reads.
  List<Rule> rules() {
    return List.copyOf(rules);
  }

  /// The text without what the rules find.
  String mask(String text) {
    String masked = text;
    for (Rule rule : rules) {
      masked = rule.apply(masked);
    }
    return masked;
  }

  /// An address of eight groups, or a shorter one with `::` in it.
  private static String ipv6() {
    String group = "[0-9a-fA-F]{1,4}";
    String full = "(?:" + group + ":){7}" + group;
    String compact =
        "(?:" + group + "(?::" + group + "){0,6})?::(?:" + group + "(?::" + group + "){0,6})?";
    return "(?<![\\w:.])(?:" + full + "|(?=[0-9a-fA-F:]*\\d)" + compact + ")(?![\\w:])";
  }

  private static Rule rule(String pattern, String replacement) {
    return new Rule(Pattern.compile(pattern), escaped(replacement));
  }

  /// The replacement with only its leading `$1` read as a group.
  private static String escaped(String replacement) {
    return replacement.startsWith("$1")
        ? "$1" + Matcher.quoteReplacement(replacement.substring(2))
        : Matcher.quoteReplacement(replacement);
  }
}
