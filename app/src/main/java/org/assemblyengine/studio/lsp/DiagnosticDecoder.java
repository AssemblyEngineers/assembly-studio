package org.assemblyengine.studio.lsp;

import static org.assemblyengine.studio.lsp.LspValues.integer;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.contracts.FindingCells;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.DocumentLifecycle.Buffer;
import org.assemblyengine.studio.lsp.DocumentLifecycle.Publication;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.jspecify.annotations.Nullable;

/// Reads the findings of one `textDocument/publishDiagnostics` into Studio's diagnostics.
///
/// Parsing only: a malformed finding throws, and the server decides what that ends. Reading the
/// source a repair location is checked against is the one file access, bounded and under the site.
final class DiagnosticDecoder {
  // Limit bytes on disk and UTF-16 units in open buffers. An optional location must not delay
  // the protocol reader or retain a large source snapshot.
  private static final int MAX_REPAIR_SOURCE = 1024 * 1024;

  private final Path site;
  private final @Nullable Path assembly;

  DiagnosticDecoder(Path site, @Nullable Path assembly) {
    this.site = site;
    this.assembly = assembly;
  }

  /// The findings `raw` lists for the publication's document.
  ///
  /// @throws IllegalArgumentException when a finding is malformed
  List<Diagnostic> decode(Publication publication, URI document, @Nullable Object raw) {
    var entries = Json.array(Objects.requireNonNull(raw, "Missing member"));
    var repairText =
        entries.stream().anyMatch(RepairLocation::advertised) ? repairText(publication) : null;
    var path = SitePath.slashed(publication.file());
    var findings = new ArrayList<Diagnostic>();
    for (Object item : entries)
      findings.add(
          decode(
              path,
              publication.open(),
              document,
              repairText,
              assembly,
              Json.object(Objects.requireNonNull(item, "Missing member"))));
    return findings;
  }

  /// The text a repair location is checked against: the open buffer, else the saved file.
  @Nullable String repairText(Publication publication) {
    if (publication.open() != null) return editorRepairText(publication.open().text());
    // A late publication of a closed overlay does not say what is in the saved file.
    return publication.diskBacked() ? readRepairText(site, publication.file()) : null;
  }

  /// Reads a bounded UTF-8 snapshot, preserving the BOM and line endings the editor can address.
  static @Nullable String readRepairText(Path site, Path file) {
    try {
      var bytes = SitePath.readBytes(site, file, MAX_REPAIR_SOURCE);
      return bytes == null
          ? null
          : editorRepairText(
              StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
    } catch (IOException | IllegalArgumentException unreadable) {
      return null;
    }
  }

  private static @Nullable String editorRepairText(String text) {
    if (text.length() > MAX_REPAIR_SOURCE) return null;
    // The Engine counts a lone CR as a new line. The source editor's document counts LF.
    for (int cr = text.indexOf('\r'); cr >= 0; cr = text.indexOf('\r', cr + 2))
      if (cr + 1 == text.length() || text.charAt(cr + 1) != '\n') return null;
    return text;
  }

  static Diagnostic decode(
      String path,
      @Nullable Buffer source,
      URI document,
      @Nullable String repairText,
      @Nullable Path assembly,
      Map<String, @Nullable Object> d) {
    var primary = primaryRange(d.get("range"));
    var data =
        d.get("data") instanceof Map<?, ?> ? Json.object(d.get("data")) : Map.<String, Object>of();
    int severity = integer(d.get("severity"));
    if ((severity != 1
            && severity != 2
            && (severity != 3 || !"pending".equals(data.get("standing"))))
        || !(d.get("code") instanceof String code)
        || !(d.get("message") instanceof String message))
      throw new IllegalArgumentException("Invalid diagnostic");
    boolean positioned =
        data.containsKey("line")
            ? data.get("line") != null
            : primary.line() != 0 || primary.start() != 0 || primary.end() != 0;
    return new Diagnostic(
        path,
        primary.line(),
        primary.start(),
        primary.end(),
        severity,
        code,
        str(data.get("member")),
        str(data.get("cause")),
        message,
        FindingCells.parse(data.get("cells"), data.get("cellsOmitted")),
        firstText(data.get("steps"), "text"),
        fixTitle(data.get("fixes")),
        str(data.get("name")),
        positioned,
        str(data.get("standing")),
        choiceSource(source, data, primary),
        positioned && (assembly == null || DesignFiles.acceptsElements(Path.of(path), assembly))
            ? RepairLocation.checked(document, d, primary, repairText, assembly)
            : null);
  }

  private static Diagnostic.SourceRange primaryRange(@Nullable Object value) {
    var range = Json.object(Objects.requireNonNull(value, "Missing member"));
    var start = Json.object(Objects.requireNonNull(range.get("start"), "Missing member"));
    var end = Json.object(Objects.requireNonNull(range.get("end"), "Missing member"));
    int line = integer(start.get("line"));
    int column = integer(start.get("character"));
    int endLine = integer(end.get("line"));
    int endColumn = integer(end.get("character"));
    if (line < 0 || column < 0 || endLine != line || endColumn < column)
      throw new IllegalArgumentException("Invalid diagnostic range");
    return new Diagnostic.SourceRange(line, column, endColumn);
  }

  private static Diagnostic.@Nullable ChoiceSource choiceSource(
      @Nullable Buffer source, Map<String, @Nullable Object> data, Diagnostic.SourceRange range) {
    if (source == null || !"unsupported_choice".equals(data.get("cause"))) return null;
    var text = source.text();
    int from = Diagnostic.sourceOffset(text, range.line(), range.start(), range.end());
    int length = range.end() - range.start();
    // The held value is the bare word the finding marks.
    if (from < 0 || length < 1) return null;
    return new Diagnostic.ChoiceSource(text.substring(from, from + length), source.version());
  }

  private static String fixTitle(@Nullable Object values) {
    if (values instanceof List<?> rows)
      for (var value : rows)
        if (value instanceof Map<?, ?> row
            && Boolean.TRUE.equals(row.get("preferred"))
            && row.get("title") instanceof String title
            && !title.isBlank()) return title;
    return firstText(values, "title");
  }

  private static String firstText(@Nullable Object values, String key) {
    if (values instanceof List<?> rows
        && !rows.isEmpty()
        && rows.getFirst() instanceof Map<?, ?> row
        && row.get(key) instanceof String text) return text;
    return "";
  }

  private static @Nullable String str(@Nullable Object o) {
    return o == null ? null : o.toString();
  }
}
