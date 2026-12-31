package org.assemblyengine.studio.workspace.inspector;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.ui.kit.ReferenceList.Reference;
import org.jspecify.annotations.Nullable;

/// How the Inspector names the design's files and elements to the builder.
final class DesignNames {
  private DesignNames() {}

  /// Only declarations in this assembly lose its prefix. A library namespace can have the same
  /// spelling as the assembly, and a foreign declaration can have the same local name.
  static Map<String, String> spellings(List<Element> elements, @Nullable String assembly) {
    if (assembly == null) return Map.of();
    var prefix = assembly + ".";
    var root = Path.of(assembly);
    var spellings = new LinkedHashMap<String, String>();
    for (var element : elements) {
      if (!element.name().startsWith(prefix)) continue;
      var local = element.name().substring(prefix.length());
      if (!local.matches("[a-z][a-z0-9_]*")) continue;
      try {
        if (DesignFiles.acceptsElements(Path.of(element.path()), root))
          spellings.put(element.name(), local);
      } catch (InvalidPathException ignored) {
        // A path we cannot identify as local cannot justify dropping the namespace.
      }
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
