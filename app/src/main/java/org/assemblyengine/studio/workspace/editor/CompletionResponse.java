package org.assemblyengine.studio.workspace.editor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.regex.Pattern;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.jspecify.annotations.Nullable;

/// Reads either a completion list or a bare array in the order the Engine supplied.
final class CompletionResponse {
  private CompletionResponse() {}

  static LanguageServer.Completions decode(@Nullable Object reply) {
    var items = new ArrayList<LanguageServer.Completion>();
    var values = reply instanceof Map<?, ?> map ? map.get("items") : reply;
    if (values instanceof List<?> list) {
      for (var value : list) {
        if (!(value instanceof Map<?, ?> item) || !(item.get("label") instanceof String label))
          continue;
        var insert = item.get("insertText") instanceof String text ? text : label;
        var data = item.get("data") instanceof Map<?, ?> facts ? facts : Map.of();
        items.add(
            new LanguageServer.Completion(
                insert,
                text(item.get("detail")),
                documentation(text(item.get("documentation")), data),
                "Engine",
                label,
                Boolean.TRUE.equals(data.get("required"))));
      }
    }
    return new LanguageServer.Completions(items, null);
  }

  /// The Engine already includes guidance, defaults and descriptions in its prose. Keep that
  /// wording, filling in facts supplied only in data, including exact fractions and zero.
  private static String documentation(String doc, Map<?, ?> data) {
    var lines = new StringJoiner("\n");
    if (!doc.isBlank()) lines.add(doc);
    if (data.get("required") instanceof Boolean required) {
      addMissing(lines, doc, required ? "Required" : "Optional");
    }
    var minimum = spelling(data.get("minimum"));
    var maximum = spelling(data.get("maximum"));
    var unit = text(data.get("unit"));
    var description = text(data.get("description"));
    // A default or a number in the author's description can equal a bound.
    var guidance =
        (("\n" + doc).endsWith("\n" + description))
            ? doc.substring(0, doc.length() - description.length())
            : doc;
    if (missingBound(guidance, minimum, true)) lines.add("Minimum: " + minimum);
    if (missingBound(guidance, maximum, false)) lines.add("Maximum: " + maximum);
    if (missing(guidance, unit)) lines.add("Unit: " + unit);
    var value = spelling(data.get("default"));
    if (!value.isBlank()) addMissing(lines, doc, "Default: " + value);
    if (Boolean.TRUE.equals(data.get("default"))) addMissing(lines, doc, "Default");
    addMissing(lines, doc, description);
    return lines.toString();
  }

  // Match the whole bound in its own position. A fraction's denominator is not a bound.
  private static boolean missingBound(String doc, String value, boolean lower) {
    if (value.isBlank()) return false;
    String prefix = lower ? "Limits: (?:from )?" : "Limits: (?:up to |.+ to )";
    String label = lower ? "Minimum: " : "Maximum: ";
    var bound =
        Pattern.compile(
            "^(?:" + prefix + "|" + label + ")" + Pattern.quote(value) + "(?= to | \\(|\\.$|$)");
    return doc.lines().noneMatch(line -> bound.matcher(line).find());
  }

  // A unit such as m can occur inside a word.
  private static boolean missing(String doc, String fact) {
    if (fact.isBlank()) return false;
    String word = "[\\p{L}\\p{N}]";
    var token = Pattern.compile("(?<!" + word + ")" + Pattern.quote(fact) + "(?!" + word + ")");
    return doc.lines()
        .noneMatch(line -> !line.startsWith("Default: ") && token.matcher(line).find());
  }

  private static void addMissing(StringJoiner lines, String doc, String fact) {
    if (!fact.isBlank() && !("\n" + doc + "\n").contains("\n" + fact + "\n")) lines.add(fact);
  }

  private static String spelling(@Nullable Object value) {
    return value instanceof Number number ? number.toString() : text(value);
  }

  private static String text(@Nullable Object value) {
    return value instanceof String text ? text.replace("\r\n", "\n").replace('\r', '\n') : "";
  }
}
