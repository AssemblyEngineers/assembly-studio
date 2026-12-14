package org.assemblyengine.studio.workspace;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.serve.WorkspaceEdit;

/**
 * The engine can return fixes for overlapping ranges. Only accept the chosen diagnostic and title.
 */
final class FindingFix {
  private FindingFix() {}

  static Map<String, Object> range(Diagnostic d) {
    return Map.of(
        "start",
        Map.of("line", d.line(), "character", d.start()),
        "end",
        Map.of("line", d.line(), "character", d.end()));
  }

  static Optional<WorkspaceEdit> offered(
      Object reply, Diagnostic d, Path root, Map<String, Integer> versions) {
    if (!(reply instanceof List<?> actions)) return Optional.empty();
    for (var raw : actions) {
      if (!(raw instanceof Map<?, ?> action) || !appliesTo(action, d)) continue;
      var changes = textChanges(action);
      // Once an offer is selected, reject the whole edit if any file or edit is refused.
      if (changes != null) return readEdit(changes, root, versions);
    }
    return Optional.empty();
  }

  private static boolean appliesTo(Map<?, ?> action, Diagnostic diagnostic) {
    return "quickfix".equals(action.get("kind"))
        && !action.containsKey("command")
        && !action.containsKey("disabled")
        && diagnostic.fixTitle().equals(action.get("title"))
        && action.get("diagnostics") instanceof List<?> diagnostics
        && diagnostics.stream().anyMatch(value -> matches(value, diagnostic));
  }

  private static Map<?, ?> textChanges(Map<?, ?> action) {
    // The direct changes form cannot create, rename or delete files.
    if (action.get("edit") instanceof Map<?, ?> edit
        && edit.size() == 1
        && edit.get("changes") instanceof Map<?, ?> changes
        && !changes.isEmpty()) return changes;
    return null;
  }

  private static Optional<WorkspaceEdit> readEdit(
      Map<?, ?> changes, Path root, Map<String, Integer> versions) {
    var result = new ArrayList<WorkspaceEdit.Change>();
    for (var file : changes.entrySet()) {
      Path path = Path.of(URI.create((String) file.getKey())).normalize();
      if (!path.startsWith(root) || !path.toString().endsWith(".ae")) return Optional.empty();
      Integer version = versions.get(root.relativize(path).toString().replace('\\', '/'));
      var edits = readTextEdits((List<?>) file.getValue());
      if (edits == null) return Optional.empty();
      result.add(
          new WorkspaceEdit.FileEdit(
              path.toUri().toString(), version == null ? null : version.longValue(), edits));
    }
    return Optional.of(new WorkspaceEdit(result));
  }

  private static List<WorkspaceEdit.TextEdit> readTextEdits(List<?> items) {
    var edits = new ArrayList<WorkspaceEdit.TextEdit>();
    for (var item : items) {
      var text = (Map<?, ?>) item;
      var range = (Map<?, ?>) text.get("range");
      if (!(text.get("newText") instanceof String replacement)) return null;
      edits.add(
          new WorkspaceEdit.TextEdit(
              new WorkspaceEdit.Range(position(range.get("start")), position(range.get("end"))),
              replacement));
    }
    return edits;
  }

  private static boolean matches(Object value, Diagnostic d) {
    if (!(value instanceof Map<?, ?> diag)
        || !d.code().equals(diag.get("code"))
        || !d.message().equals(diag.get("message"))
        || !(diag.get("range") instanceof Map<?, ?> range)) return false;
    return position(range.get("start")).equals(new WorkspaceEdit.Position(d.line(), d.start()))
        && position(range.get("end")).equals(new WorkspaceEdit.Position(d.line(), d.end()));
  }

  private static WorkspaceEdit.Position position(Object value) {
    var p = (Map<?, ?>) value;
    return new WorkspaceEdit.Position(index(p.get("line")), index(p.get("character")));
  }

  private static long index(Object value) {
    if (!(value instanceof Integer || value instanceof Long) || ((Number) value).longValue() < 0)
      throw new IllegalArgumentException("Invalid edit position");
    return ((Number) value).longValue();
  }
}
