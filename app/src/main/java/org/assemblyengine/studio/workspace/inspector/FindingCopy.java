package org.assemblyengine.studio.workspace.inspector;

import java.util.regex.Pattern;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.jspecify.annotations.Nullable;

public final class FindingCopy {
  static final String MISSING_BLOCK = "Block is missing from the block list";
  private static final String SYNTAX = "AE1001";
  private static final Pattern UNEXPECTED_CHARACTER =
      Pattern.compile("^`([^`]+)` cannot appear here");
  private static final Pattern UNEXPECTED_NAMED =
      Pattern.compile("^the character (U\\+[0-9A-F]+) cannot appear here");

  private FindingCopy() {}

  /// A title short enough for one line: the preview bar and the findings list name the problem here
  /// and leave the engine's full explanation to Details. Where Studio has no title of its own, it
  /// is the first clause of the engine's message.
  public static String headline(Finding f) {
    var diagnostic = f.diagnostic();
    if (diagnostic != null && unlistedBlock(diagnostic)) {
      var name = diagnostic.namedPart();
      return name == null || name.isBlank() ? "Unlisted block" : name + " · Unlisted block";
    }
    String title = title(f);
    if (!title.equals(f.message())) return title;
    int end = title.length();
    for (String stop : new String[] {". ", ".\n", ": ", "\n"}) {
      int at = title.indexOf(stop);
      if (at > 0) end = Math.min(end, at);
    }
    String clause = title.substring(0, end).replace("`", "");
    return clause.endsWith(".") ? clause.substring(0, clause.length() - 1) : clause;
  }

  public static String title(Finding f) {
    if (unlistedBlock(f.diagnostic())) return MISSING_BLOCK;
    var solve = solveStanding(f);
    if (solve.needed()) return solveTitle(solve);
    return switch (f.code()) {
      case SYNTAX -> syntaxTitle(f);
      case "AE2500" -> "This choice is not available";
      case "AE3004" -> "Overlapping cells";
      case "AE3005" ->
          "invalid".equals(f.cause())
              ? "Studio couldn’t read the solve result"
              : "Problem with the solve";
      case "AE5007" ->
          switch (f.cause()) {
            case "sets_no_cells" -> "No cells to change";
            case "nothing_written" -> "The cells are already in place";
            case null, default -> "No cells written";
          };
      case "AE7001" ->
          "no_cells".equals(f.cause()) ? "No cells to render" : "Studio couldn’t render the plan";
      default -> f.message();
    };
  }

  /// Why an element waits for a solve, as the findings list and the solve preview say it.
  ///
  /// A solve records what it read of the design and of the world, and a change to either makes it
  /// out of date. A build changes the ground too, so the text must not point at the design alone.
  ///
  /// @param standing a standing that needs a solve
  public static String solveTitle(SolveStanding standing) {
    return switch (standing) {
      case STALE -> "The design or the ground changed since the last solve";
      case ABSENT -> "Needs solve";
      case DEPENDENCY -> "Waiting for another solve";
      case NONE -> throw new IllegalArgumentException("The element needs no solve.");
    };
  }

  /// This source finding already has the offending value in the editor and the Inspector. Keep its
  /// full explanation available while those surfaces name the problem briefly.
  public static boolean unlistedBlock(@Nullable Diagnostic diagnostic) {
    return diagnostic != null
        && "AE5001".equals(diagnostic.code())
        && "unlisted_block".equals(diagnostic.cause());
  }

  /// Whether the finding says the source text itself cannot be read, so the only place to fix it is
  /// the source and no setting is involved.
  static boolean syntax(Finding finding) {
    return SYNTAX.equals(finding.code());
  }

  /// Only the legacy unexpected-character copy needs an element name appended.
  static boolean namesCharacter(Finding finding) {
    return syntax(finding)
        && "unexpected_character".equals(finding.cause())
        && !statesExpectation(finding);
  }

  static boolean statesExpectation(Finding finding) {
    return syntax(finding)
        && finding.message() != null
        && finding.message().startsWith("Expected ");
  }

  /// What the syntax error is, in the engine's own words: the first sentence of its message, with
  /// the stray character named when the engine names one.
  private static String syntaxTitle(Finding finding) {
    if (statesExpectation(finding)) {
      String message = finding.message();
      int end = message.indexOf('\n');
      return end < 0 ? message : message.substring(0, end);
    }
    var message = finding.message() == null ? "" : finding.message().strip();
    var character = UNEXPECTED_CHARACTER.matcher(message);
    if (character.find()) return "Unexpected " + character.group(1);
    var named = UNEXPECTED_NAMED.matcher(message);
    if (named.find()) return "Unexpected character " + named.group(1);
    String first = firstSentence(message).replace("`", "");
    // An engine that sends only its catalog message names the cause in code words.
    if (first.isEmpty()
        || first.equals(finding.cause())
        || first.equals("The file cannot be read as the .ae language: " + finding.cause()))
      return fallback(finding.cause());
    return first;
  }

  private static String fallback(@Nullable String cause) {
    return switch (cause == null ? "" : cause) {
      case "unexpected_character" -> "Unexpected character";
      case "unexpected_end" -> "The file ends too soon";
      case "integer_out_of_range" -> "Number is too large";
      case "invalid_encoding" -> "File is not valid UTF-8";
      default -> "Syntax error";
    };
  }

  private static String firstSentence(String message) {
    int line = message.indexOf('\n');
    var first = line < 0 ? message : message.substring(0, line);
    int stop = first.indexOf(". ");
    if (stop >= 0) first = first.substring(0, stop);
    first = first.strip();
    return first.endsWith(".") ? first.substring(0, first.length() - 1) : first;
  }

  /// A title for a place that draws plain text: the catalog marks names such as `site.ae` with
  /// backticks, which only code-aware places can show as code.
  public static String plain(String title) {
    return title.replace("`", "");
  }

  /// The title drawn beside a finding's line in the editor, which is plain text: the catalog's
  /// backticks around names such as `site.ae` showed there as they are. The line has room for one
  /// sentence, and a press on it opens the card with the rest.
  public static String inlineTitle(Finding finding, String fullTitle) {
    if (unlistedBlock(finding.diagnostic())) return "Unlisted block";
    return solveStanding(finding) == SolveStanding.STALE
        ? "Needs solve"
        : leadSentence(plain(fullTitle));
  }

  /// The first sentence with its full stop. Engine messages break between sentences with a newline,
  /// which the line drew as nothing: "support.Build".
  private static String leadSentence(String text) {
    var first = text.strip();
    int line = first.indexOf('\n');
    if (line >= 0) first = first.substring(0, line).strip();
    int stop = first.indexOf(". ");
    return stop < 0 ? first : first.substring(0, stop + 1);
  }

  private static SolveStanding solveStanding(Finding finding) {
    return finding.diagnostic() == null
        ? SolveStanding.of(finding.code(), finding.cause())
        : SolveStanding.of(finding.diagnostic());
  }

  public static String details(Finding finding) {
    var cause = finding.cause();
    var raw =
        finding.code().isBlank() ? finding.message() : finding.code() + "\n" + finding.message();
    var text = cause == null || cause.isBlank() ? raw : raw + "\n" + cause;
    var unlisted = finding.cells().unlisted();
    return unlisted.isEmpty() ? text : text + "\n" + unlisted;
  }
}
