package org.assemblyengine.studio.lsp;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic.SourceRange;
import org.jspecify.annotations.Nullable;

/// A related range checked against the same source as the finding. The text is kept privately so a
/// disk finding can be used after opening its file, provided the editor receives those bytes.
public final class RepairLocation {
  private final SourceRange range;
  private final String checkedText;

  private RepairLocation(SourceRange range, String checkedText) {
    this.range = range;
    this.checkedText = checkedText;
  }

  public SourceRange range() {
    return range;
  }

  /// The length in UTF-16 units, so callers can rule out a changed buffer without copying it.
  public int sourceLength() {
    return checkedText.length();
  }

  public boolean matches(@Nullable String text) {
    return checkedText.equals(text);
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof RepairLocation location
        && range.equals(location.range)
        && checkedText.equals(location.checkedText);
  }

  @Override
  public int hashCode() {
    return 31 * range.hashCode() + checkedText.hashCode();
  }

  static boolean advertised(@Nullable Object value) {
    return value instanceof Map<?, ?> diagnostic
        && "AE5001".equals(diagnostic.get("code"))
        && diagnostic.get("data") instanceof Map<?, ?> data
        && "unlisted_block".equals(data.get("cause"))
        && "source".equals(data.get("category"))
        && data.get("root") == null
        && diagnostic.get("relatedInformation") instanceof List<?> related
        && related.size() == 1;
  }

  /// For this cause the Engine relates the block literal to the declaration name. A disk
  /// publication carries no buffer version, so check both reported anchors against the source.
  /// Related messages are free-form and can never establish the meaning of a range.
  static @Nullable RepairLocation checked(
      URI document,
      Map<String, @Nullable Object> diagnostic,
      SourceRange primary,
      @Nullable String text,
      @Nullable Path assembly) {
    if (text == null || !advertised(diagnostic)) return null;
    // advertised() has found both members.
    var data = (Map<?, ?>) Objects.requireNonNull(diagnostic.get("data"));
    if (!(data.get("name") instanceof String name)) return null;
    // A world reports a qualified element, while the declaration spells its local name.
    if (assembly != null) {
      var prefix = assembly + ".";
      if (!name.startsWith(prefix)) return null;
      name = name.substring(prefix.length());
      if (name.contains(".")) return null;
    }
    if (name.isEmpty() || !matches(text, primary, name)) return null;
    var related =
        relatedRange(
            document, (List<?>) Objects.requireNonNull(diagnostic.get("relatedInformation")));
    if (related == null
        || related.line() < primary.line()
        || related.line() == primary.line() && related.start() < primary.end()) return null;
    var block = blockFact(data.get("facts"));
    return block != null && matches(text, related, '"' + block + '"')
        ? new RepairLocation(related, text)
        : null;
  }

  private static boolean matches(String text, SourceRange range, String literal) {
    if (range.endLine() != range.line()) return false;
    int offset = range.offsetIn(text);
    return offset >= 0
        && range.end() - range.start() == literal.length()
        && text.startsWith(literal, offset);
  }

  private static @Nullable String blockFact(@Nullable Object value) {
    if (!(value instanceof List<?> facts)) return null;
    String block = null;
    for (var fact : facts) {
      if (!(fact instanceof Map<?, ?> row) || !"block".equals(row.get("name"))) continue;
      if (block != null || !(row.get("value") instanceof String id) || id.isEmpty()) return null;
      block = id;
    }
    return block;
  }

  private static @Nullable SourceRange relatedRange(URI document, List<?> related) {
    if (!(related.getFirst() instanceof Map<?, ?> item)
        || !(item.get("location") instanceof Map<?, ?> location)
        || !(location.get("uri") instanceof String uri)
        || !(location.get("range") instanceof Map<?, ?> range)
        || !(range.get("start") instanceof Map<?, ?> start)
        || !(range.get("end") instanceof Map<?, ?> end)) return null;
    try {
      if (!document.equals(URI.create(uri))) return null;
      int line = LspValues.integer(start.get("line"));
      int from = LspValues.integer(start.get("character"));
      int to = LspValues.integer(end.get("character"));
      return line == LspValues.integer(end.get("line")) && to > from
          ? new SourceRange(line, from, to)
          : null;
    } catch (IllegalArgumentException malformed) {
      return null;
    }
  }
}
