package org.assemblyengine.studio.editor;

import java.util.Map;
import org.assemblyengine.studio.ui.Markdown;
import org.jspecify.annotations.Nullable;

/// The contents of an Engine hover. Plain text has no markup, even when it contains backticks.
record LanguageDocumentation(String text, boolean markdown) {
  static @Nullable LanguageDocumentation read(@Nullable Object reply) {
    if (!(reply instanceof Map<?, ?> hover)) return null;
    Object contents = hover.get("contents");
    if (contents instanceof Map<?, ?> markup) {
      return read(markup.get("value"), "markdown".equals(markup.get("kind")));
    }
    return read(contents, false);
  }

  private static @Nullable LanguageDocumentation read(@Nullable Object value, boolean markdown) {
    return value instanceof String text && !text.isBlank()
        ? new LanguageDocumentation(text, markdown)
        : null;
  }

  String preview() {
    String words = text;
    if (markdown && text.length() <= Markdown.LIMIT) {
      words =
          Markdown.read(text).stream()
              .map(Markdown.Block::text)
              .filter(block -> !block.isBlank())
              .findFirst()
              .orElse(text);
    }
    String line = words.lines().filter(part -> !part.isBlank()).findFirst().orElse("").strip();
    int limit = line.offsetByCodePoints(0, Math.min(100, line.codePointCount(0, line.length())));
    return limit == line.length() ? line : line.substring(0, limit).stripTrailing() + "…";
  }
}
