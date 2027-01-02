package org.assemblyengine.studio.workspace.editor;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Optional;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.findings.Findings.SourceLocation;
import org.assemblyengine.studio.lsp.FindingPlace;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic.SourceRange;
import org.assemblyengine.studio.lsp.RepairLocation;
import org.assemblyengine.studio.serve.StopPlace;
import org.jspecify.annotations.Nullable;

/// The primary source location in editor coordinates, with an optional checked repair range. Keep
/// the primary location for a file that opens with different text.
public record DiagnosticLocation(
    Path file,
    int line,
    int column,
    int end,
    @Nullable RepairLocation repair,
    int endLine,
    @Nullable String source,
    @Nullable StopPlace stop,
    boolean approximate) {
  @Override
  public String toString() {
    return file + " (" + line + ", " + column + ")";
  }

  public static DiagnosticLocation from(StopPlace place) {
    return new DiagnosticLocation(
        place.file(), place.start().line(), 1, 0, null, place.start().line(), null, place, false);
  }

  public DiagnosticLocation(
      Path file, int line, int column, int end, @Nullable RepairLocation repair) {
    this(file, line, column, end, repair, line, null, null, false);
  }

  public static DiagnosticLocation from(FindingPlace place) {
    var range = place.range();
    return new DiagnosticLocation(
        place.file(),
        range.line() + 1,
        range.start() + 1,
        range.end(),
        null,
        range.endLine() + 1,
        place.source(),
        null,
        place.source() == null);
  }

  public DiagnosticLocation(Path file, int line, int column, int end) {
    this(file, line, column, end, null);
  }

  public static Optional<DiagnosticLocation> fromFinding(Finding finding) {
    return finding.diagnostic() == null
        ? from(finding.sourceLocation())
        : from(finding.diagnostic());
  }

  boolean fits(String text) {
    return (source == null || source.equals(text))
        && new SourceRange(line - 1, column - 1, endLine - 1, end).offsetIn(text) >= 0;
  }

  @Nullable DiagnosticLocation resolveIn(String text) {
    // EditorPanel clamps a point to the document. Only confirmed ranges select text.
    if (approximate) return this;
    if (stop != null) {
      var range = stop.checked(text).orElse(null);
      return range == null
          ? null
          : new DiagnosticLocation(
              file,
              range.line() + 1,
              range.start() + 1,
              range.end(),
              null,
              range.endLine() + 1,
              null,
              null,
              false);
    }
    if (repair != null && repair.matches(text)) {
      var range = repair.range();
      return new DiagnosticLocation(file, range.line() + 1, range.start() + 1, range.end());
    }
    return fits(text) ? this : null;
  }

  public DiagnosticLocation primary() {
    return repair == null ? this : new DiagnosticLocation(file, line, column, end);
  }

  static Optional<DiagnosticLocation> from(@Nullable SourceLocation location) {
    if (location == null || location.path() == null || location.line() < 1 || location.column() < 1)
      return Optional.empty();
    var path = location.path();
    var text = path.toString();
    if (path.isAbsolute() || text.isEmpty() || text.contains("\\") || text.matches("^[A-Za-z]:.*"))
      return Optional.empty();
    for (var part : path) {
      if (part.toString().equals(".") || part.toString().equals("..")) return Optional.empty();
    }
    return Optional.of(
        new DiagnosticLocation(path, location.line(), location.column(), location.column() - 1));
  }

  public static Optional<DiagnosticLocation> from(@Nullable Diagnostic diagnostic) {
    if (diagnostic == null
        || !diagnostic.positioned()
        || diagnostic.line() < 0
        || diagnostic.start() < 0
        || !diagnostic.primaryRange().ordered()
        || diagnostic.endLine() == Integer.MAX_VALUE
        || diagnostic.line() == Integer.MAX_VALUE
        || diagnostic.start() == Integer.MAX_VALUE) {
      return Optional.empty();
    }

    try {
      return Optional.of(
          new DiagnosticLocation(
              Path.of(diagnostic.file()),
              diagnostic.line() + 1,
              diagnostic.start() + 1,
              diagnostic.end(),
              diagnostic.repairLocation(),
              diagnostic.endLine() + 1,
              diagnostic.evidence().source(),
              null,
              false));
    } catch (InvalidPathException | NullPointerException e) {
      return Optional.empty();
    }
  }
}
