package org.assemblyengine.studio.workspace.inspector;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.ui.kit.ReferenceList.Reference;

/// How the Inspector names the design's files and elements to the builder.
final class DesignNames {
  private DesignNames() {}

  /// The reference each element setting offers for an element, by element name.
  static Map<String, Reference> references(List<Element> elements) {
    var details = new LinkedHashMap<String, Reference>();
    for (var element : elements) {
      details.put(
          element.name(),
          new Reference(
              element.name(),
              element.kind(),
              element.kind() + " in " + fileName(element.path()),
              false));
    }
    return Map.copyOf(details);
  }

  /// The file name of `path`, or `path` itself when it has none or is not a path.
  static String fileName(String path) {
    try {
      var fileName = Path.of(path).getFileName();
      return fileName == null || fileName.toString().isEmpty() ? path : fileName.toString();
    } catch (InvalidPathException e) {
      return path;
    }
  }
}
