package org.assemblyengine.studio.workspace.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FindingFixTest {
  @Test
  void theRequestKeepsBothLinesOfTheReportedRange(@TempDir Path root) {
    var file = Path.of("piece.ae");
    var diagnostic =
        new Diagnostic(
            file.toString(),
            2,
            4,
            1,
            1,
            "AE1001",
            null,
            null,
            "Invalid value",
            null,
            "",
            "",
            null,
            true,
            null,
            null,
            null,
            new Diagnostic.Evidence(3, "", List.of(), null));
    assertEquals(
        Map.of(
            "start", Map.of("line", 2, "character", 4),
            "end", Map.of("line", 3, "character", 1)),
        FindingFix.request(root, file, diagnostic).get("range"));
  }

  @Test
  void findingsInEitherStateFolderCannotOfferEdits() {
    for (var store : List.of(".ae", ".ae-world")) {
      var diagnostic =
          new Diagnostic(
              store + "/libraries/blocks/wall.ae",
              0,
              2,
              4,
              1,
              "AE3003",
              "wall",
              "invalid",
              "Unknown block",
              null,
              "Use a declared block.",
              "Replace block");
      assertNull(FindingFix.file(diagnostic));
    }
  }

  @Test
  void onlyAppliesMatchingEngineEditsInsideTheSite(@TempDir Path root) {
    var d =
        new Diagnostic(
            "site.ae",
            0,
            2,
            4,
            1,
            "AE3003",
            "wall",
            "invalid",
            "Unknown block",
            null,
            "Use a declared block.",
            "Replace block");
    var range = FindingFix.range(d);
    var diagnostic = Map.of("range", range, "message", d.message(), "code", d.code());
    var change = List.of(Map.of("range", range, "newText", "stone"));
    var file = Path.of("site.ae");
    var action =
        new HashMap<String, Object>(
            Map.of(
                "kind",
                "quickfix",
                "title",
                d.fixTitle(),
                "diagnostics",
                List.of(diagnostic),
                "edit",
                Map.of("changes", Map.of(root.resolve("site.ae").toUri().toString(), change))));
    var fix = FindingFix.read(List.of(action), d, root, file).fix();
    assertEquals("Replace block", fix.title());
    var applied = fix.workspaceEdit(8);
    var edit = (WorkspaceEdit.FileEdit) applied.changes().getFirst();
    assertEquals(8L, edit.version());
    assertEquals("stone", edit.edits().getFirst().newText());
    action.put(
        "diagnostics",
        List.of(Map.of("range", range, "message", "Different finding", "code", d.code())));
    assertNull(FindingFix.read(List.of(action), d, root, file).fix());
    action.put("diagnostics", List.of(diagnostic));
    for (var other : List.of(root.resolveSibling("outside.ae"), root.resolve("settings.json"))) {
      action.put("edit", Map.of("changes", Map.of(other.toUri().toString(), change)));
      assertNull(FindingFix.read(List.of(action), d, root, file).fix());
    }
  }

  @Test
  void theReviewShowsTheLineThatTheFixChanges() throws Exception {
    // Four lines as the engine counts them: a, b, c and d.
    var text = "a\rb\nc\nd\n";
    var range =
        new WorkspaceEdit.Range(new WorkspaceEdit.Position(2, 0), new WorkspaceEdit.Position(2, 1));
    var edits = List.of(new WorkspaceEdit.TextEdit(range, "X"));
    var fix = new FindingFix("Replace", range, "file:///site.ae", edits);

    assertEquals("c", fix.snippets(text).getFirst().before());
    assertEquals(
        "a\rb\nX\nd\n", WorkspaceEditApplier.proposedText(Path.of("site.ae"), text, edits));
  }
}
