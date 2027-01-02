package org.assemblyengine.studio.lsp;

import java.nio.file.Path;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic.SourceRange;

/// A labelled link is usable only in the buffer whose positions were checked on publication.
public record FindingPlace(Path file, SourceRange range, String label, String source) {
  public boolean matches(String text) {
    return source.equals(text) && range.offsetIn(text) >= 0;
  }

  @Override
  public String toString() {
    return file + " " + range + " " + label;
  }
}
