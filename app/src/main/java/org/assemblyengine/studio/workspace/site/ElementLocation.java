package org.assemblyengine.studio.workspace.site;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.jspecify.annotations.Nullable;

/// Where an element's declaration starts: a design file relative to the site, and its line counted
/// from 1.
public record ElementLocation(Path file, int line) {
  /// The element's location, or empty when the engine's range does not name one of `files`.
  public static Optional<ElementLocation> from(@Nullable Element element, List<Path> files) {
    if (element == null
        || element.first() < 0
        || element.last() < element.first()
        || element.first() == Integer.MAX_VALUE
        || element.last() == Integer.MAX_VALUE) return Optional.empty();
    try {
      var path = Path.of(element.path());
      if (path.isAbsolute()
          || path.toString().isEmpty()
          || !path.equals(path.normalize())
          || path.startsWith("..")
          || !path.toString().endsWith(".ae")
          || !files.contains(path)) return Optional.empty();
      return Optional.of(new ElementLocation(path, element.first() + 1));
    } catch (InvalidPathException | NullPointerException e) {
      return Optional.empty();
    }
  }
}
