package org.assemblyengine.studio.kits;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The blocks of a text in the design language, with where each part of them stands, as
/// `contracts/language.ebnf` gives them. A kit and a design file are both written in it. The engine
/// has no request that adds, names or removes an entry of a kit, so Studio places those edits
/// itself. This judges nothing: the engine reads each text Studio makes before the text is taken.
///
/// Offsets are in UTF-16 units.
final class SourceBlocks {
  /// A block, `type name { ... }`, from the first character of its type to the one past its brace.
  record Block(String type, String name, int start, int nameStart, int nameEnd, Fields body) {
    int end() {
      return body.end();
    }

    Optional<Member> member(String wanted) {
      return body.member(wanted);
    }
  }

  record Member(String name, int start, Value value) {}

  sealed interface Value {
    int start();

    int end();
  }

  /// A word or a number, as written.
  record Scalar(int start, int end, String text) implements Value {}

  /// A string, with its escapes undone.
  record Quoted(int start, int end, String text) implements Value {}

  record Items(int start, int end, List<Value> values) implements Value {}

  record Fields(int start, int end, List<Member> members) implements Value {
    Optional<Member> member(String wanted) {
      return members.stream().filter(member -> member.name().equals(wanted)).findFirst();
    }
  }

  /// The language nests lists and records this deep at most.
  private static final int DEPTH = 64;

  // Possessive, so that a long string or comment does not use up the stack.
  private static final Pattern TOKEN =
      Pattern.compile(
          "(?<gap>[ \\t\\r\\n]++|#[^\\r\\n]*+)"
              + "|(?<string>\"(?:[^\"\\\\\\r\\n]++|\\\\[\"\\\\])*+\")"
              + "|[a-z][a-z0-9_]*+|-?[0-9]++(?:[./][0-9]++)?+|[={}\\[\\],]");

  private record Token(int start, int end, String text, boolean quoted) {
    boolean is(String punctuation) {
      return !quoted && text.equals(punctuation);
    }

    boolean name() {
      return !quoted && text.charAt(0) >= 'a' && text.charAt(0) <= 'z';
    }
  }

  private final List<Token> tokens;
  private int next;

  private SourceBlocks(List<Token> tokens) {
    this.tokens = tokens;
  }

  /// The blocks of `text` in order, or empty when it does not read as blocks.
  static Optional<List<Block>> parse(String text) {
    var tokens = new ArrayList<Token>();
    Matcher token = TOKEN.matcher(text);
    int at = 0;
    while (at < text.length()) {
      if (!token.region(at, text.length()).lookingAt()) return Optional.empty();
      at = token.end();
      if (token.group("gap") != null) continue;
      boolean quoted = token.group("string") != null;
      var spelled =
          quoted
              ? unescaped(token.group().substring(1, token.group().length() - 1))
              : token.group();
      tokens.add(new Token(token.start(), token.end(), spelled, quoted));
    }
    try {
      var reader = new SourceBlocks(tokens);
      var blocks = new ArrayList<Block>();
      while (reader.next < tokens.size()) blocks.add(reader.block());
      return Optional.of(blocks);
    } catch (IllegalArgumentException unreadable) {
      return Optional.empty();
    }
  }

  /// The comments that stand from `from` to `to` of `text`, which [#parse] read, each as written.
  static List<String> comments(String text, int from, int to) {
    var comments = new ArrayList<String>();
    var token = TOKEN.matcher(text).region(from, to);
    while (token.lookingAt()) {
      if (token.group().startsWith("#")) comments.add(token.group());
      token.region(token.end(), to);
    }
    return comments;
  }

  private static String unescaped(String string) {
    return string.replace("\\\\", "\u0000").replace("\\\"", "\"").replace('\u0000', '\\');
  }

  private Token take() {
    if (next >= tokens.size()) throw new IllegalArgumentException("The text ends too soon.");
    return tokens.get(next++);
  }

  private boolean at(String punctuation) {
    return next < tokens.size() && tokens.get(next).is(punctuation);
  }

  private Token name() {
    var token = take();
    if (!token.name()) throw new IllegalArgumentException("A name was expected.");
    return token;
  }

  private Token punctuation(String wanted) {
    var token = take();
    if (!token.is(wanted)) throw new IllegalArgumentException(wanted + " was expected.");
    return token;
  }

  private Block block() {
    var type = name();
    var name = name();
    var brace = punctuation("{");
    return new Block(
        type.text(), name.text(), type.start(), name.start(), name.end(), fields(brace.start(), 1));
  }

  private Fields fields(int start, int depth) {
    var members = new ArrayList<Member>();
    while (!at("}")) {
      var name = name();
      punctuation("=");
      members.add(new Member(name.text(), name.start(), value(depth)));
    }
    return new Fields(start, take().end(), members);
  }

  private Value value(int depth) {
    var token = take();
    if (token.quoted()) return new Quoted(token.start(), token.end(), token.text());
    if (token.is("{") || token.is("[")) {
      if (depth >= DEPTH) throw new IllegalArgumentException("The text nests too deep.");
      return token.is("{") ? fields(token.start(), depth + 1) : items(token.start(), depth + 1);
    }
    if (token.is("}") || token.is("]") || token.is("=") || token.is(","))
      throw new IllegalArgumentException("A value was expected.");
    return new Scalar(token.start(), token.end(), token.text());
  }

  private Items items(int start, int depth) {
    var values = new ArrayList<Value>();
    while (!at("]")) {
      values.add(value(depth));
      if (!at("]")) punctuation(",");
    }
    return new Items(start, take().end(), values);
  }
}
