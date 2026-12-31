package org.assemblyengine.studio.workspace.inspector;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.ui.kit.ReferenceList.Reference;
import org.jspecify.annotations.Nullable;

/// How the Inspector names the design's files and elements to the builder.
final class DesignNames {
  private DesignNames() {}

  /// The Engine qualifies every element of this assembly, including installed library elements.
  /// Their storage paths govern edit access, while the element ID governs reference spelling.
  static Map<String, String> spellings(List<Element> elements, @Nullable String assembly) {
    if (assembly == null) return Map.of();
    var prefix = assembly + ".";
    var spellings = new LinkedHashMap<String, String>();
    for (var element : elements) {
      if (!element.name().startsWith(prefix)) continue;
      var local = element.name().substring(prefix.length());
      if (local.matches("[a-z][a-z0-9_]*")) spellings.put(element.name(), local);
    }
    return Map.copyOf(spellings);
  }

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
