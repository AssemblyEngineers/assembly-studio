package org.assemblyengine.studio.lsp;

import java.nio.file.Path;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic.SourceRange;
import org.jspecify.annotations.Nullable;

/// Only the status following a publication identifies the buffers that produced its links. A
/// confirmed disk link may open the file at a point, but has no text to mark.
public record FindingPlace(
    Path file, SourceRange range, String label, @Nullable String source, boolean confirmed) {
  public FindingPlace(Path file, SourceRange range, String label, @Nullable String source) {
    this(file, range, label, source, true);
  }

  FindingPlace unconfirmed() {
    return new FindingPlace(file, range, label, null, false);
  }

  public boolean matches(String text) {
    return confirmed && source != null && source.equals(text) && range.offsetIn(text) >= 0;
  }

  @Override
  public String toString() {
    return file + " " + range + " " + label;
  }
}
