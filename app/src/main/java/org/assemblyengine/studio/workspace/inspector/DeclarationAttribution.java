package org.assemblyengine.studio.workspace.inspector;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.jspecify.annotations.Nullable;

/// Resolves findings and selections against one list of declarations. A refresh shares the file
/// lookup across its findings and outcomes, and discards it when it finishes.
public final class DeclarationAttribution {
  private final List<Element> elements;
  private @Nullable Map<String, List<Element>> byFile;

  DeclarationAttribution(List<Element> elements) {
    this.elements = elements;
  }

  @Nullable Element selectedDeclaration(@Nullable String name, @Nullable Path file) {
    return selectedDeclaration(elements, name, file);
  }

  /// A selection identifies a declaration only when its name and optional file are unique.
  public static @Nullable Element selectedDeclaration(
      List<Element> elements, @Nullable String name, @Nullable Path file) {
    if (name == null) return null;
    var path = file == null ? null : SitePath.slashed(file);
    Element selected = null;
    for (var element : elements) {
      if (!name.equals(element.name()) || path != null && !path.equals(element.path())) continue;
      if (selected != null) return null;
      selected = element;
    }
    return selected;
  }

  /// A declaration that matches neither the range nor the anchor cannot win attribution.
  boolean attributesTo(Element declaration, Diagnostic diagnostic) {
    if (!declaration.path().equals(diagnostic.file())) return false;
    var name = anchorName(diagnostic);
    if (!containsPrimaryRange(declaration, diagnostic)
        && !matchesAnchor(declaration, diagnostic, name)) return false;
    return declaration.equals(resolve(declarationsIn(diagnostic.file()), diagnostic, name));
  }

  @Nullable Element declarationFor(Diagnostic diagnostic) {
    var name = anchorName(diagnostic);
    if (!diagnostic.positioned() && name == null) return null;
    return resolve(declarationsIn(diagnostic.file()), diagnostic, name);
  }

  /// A single finding can be resolved without preparing a file lookup.
  public static @Nullable Element declarationFor(
      List<Element> elements, @Nullable Diagnostic diagnostic) {
    if (diagnostic == null) return null;
    var name = anchorName(diagnostic);
    if (!diagnostic.positioned() && name == null) return null;
    return resolve(elements, diagnostic, name);
  }

  private List<Element> declarationsIn(String file) {
    // Selection and unrelated findings can be rejected without grouping the declarations.
    if (byFile == null) {
      byFile = new HashMap<>();
      for (var element : elements)
        byFile.computeIfAbsent(element.path(), unused -> new ArrayList<>()).add(element);
    }
    return byFile.getOrDefault(file, List.of());
  }

  /// A unique primary range wins even if the anchor disagrees. An ambiguous range cannot fall back
  /// to an anchor because it already names more than one declaration.
  private static @Nullable Element resolve(
      List<Element> candidates, Diagnostic diagnostic, @Nullable String name) {
    Element exact = null;
    Element anchor = null;
    boolean ambiguousAnchor = false;
    for (var element : candidates) {
      if (!element.path().equals(diagnostic.file())) continue;
      if (containsPrimaryRange(element, diagnostic)) {
        if (exact != null) return null;
        exact = element;
      } else if (exact == null && !ambiguousAnchor && matchesAnchor(element, diagnostic, name)) {
        ambiguousAnchor = anchor != null;
        anchor = element;
      }
    }
    return exact != null ? exact : ambiguousAnchor ? null : anchor;
  }

  private static @Nullable String anchorName(Diagnostic diagnostic) {
    var name = diagnostic.namedPart();
    return name == null || name.isBlank() ? null : name;
  }

  /// The engine can anchor a finding outside the declaration on its first line. A supplied name
  /// must agree with that anchor. Without a position, only a unique name in the file can match.
  private static boolean matchesAnchor(
      Element element, Diagnostic diagnostic, @Nullable String name) {
    if (!diagnostic.positioned()) return name != null && name.equals(element.name());
    return element.first() == diagnostic.line() && (name == null || name.equals(element.name()));
  }

  private static boolean containsPrimaryRange(Element element, Diagnostic diagnostic) {
    var line = diagnostic.line();
    return diagnostic.positioned()
        && containsRange(element, line, diagnostic.start(), diagnostic.endLine(), diagnostic.end());
  }

  /// A checked range starts inside the declaration and may end at its exclusive boundary.
  public static boolean containsRange(Element element, Range range) {
    var start = range.start();
    var end = range.end();
    return containsRange(element, start.line(), start.character(), end.line(), end.character());
  }

  private static boolean containsRange(
      Element element, long firstLine, long firstCharacter, long lastLine, long endCharacter) {
    return element.containsPosition(firstLine, firstCharacter)
        && lastLine <= element.last()
        && (lastLine != element.last() || endCharacter <= element.endCharacter());
  }
}
