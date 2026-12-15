package org.assemblyengine.studio.workspace;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Optional;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;

/// A diagnostic start in editor coordinates (one-based line and column), retaining the zero-based
/// exclusive end column for validation against the actual document.
record DiagnosticLocation(Path file, int line, int column, int end) {
  static Optional<DiagnosticLocation> fromFinding(Finding finding) {
    return finding.diagnostic() == null
        ? from(finding.sourceLocation())
        : from(finding.diagnostic());
  }

  boolean fits(String text) {
    int startOffset = 0;
    for (int i = 1; i < line; i++) {
      int newline = text.indexOf('\n', startOffset);
      if (newline < 0) return false;
      startOffset = newline + 1;
    }
    int newline = text.indexOf('\n', startOffset);
    int lineEnd = newline < 0 ? text.length() : newline;
    if (lineEnd > startOffset && text.charAt(lineEnd - 1) == '\r') lineEnd--;
    int length = lineEnd - startOffset;
    return column - 1 <= length && end <= length;
  }

  static Optional<DiagnosticLocation> from(
      org.assemblyengine.studio.findings.Findings.SourceLocation location) {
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

  static Optional<DiagnosticLocation> from(Diagnostic diagnostic) {
    if (diagnostic == null
        || !diagnostic.positioned()
        || diagnostic.line() < 0
        || diagnostic.start() < 0
        || diagnostic.end() < diagnostic.start()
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
              diagnostic.end()));
    } catch (InvalidPathException | NullPointerException e) {
      return Optional.empty();
    }
  }
}
