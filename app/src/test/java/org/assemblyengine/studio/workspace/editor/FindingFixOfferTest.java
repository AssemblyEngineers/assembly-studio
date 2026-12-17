package org.assemblyengine.studio.workspace.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FindingFixOfferTest {
  private static final Path FILE = Path.of("site.ae");
  private static final Diagnostic FINDING =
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

  @Test
  void aMultiDocumentEditIsExcludedAsAWhole(@TempDir Path root) {
    var accepted = Map.of(root.resolve("site.ae").toUri().toString(), List.of(textEdit("stone")));
    var mixed = new LinkedHashMap<>(accepted);
    mixed.put(root.resolveSibling("outside.ae").toUri().toString(), List.of(textEdit("stone")));
    var offer = FindingFix.read(List.of(action(Map.of("changes", mixed))), FINDING, root, FILE);

    assertNull(offer.fix());
    assertEquals("This fix does not edit just one design file. Open its source.", offer.reason());
  }

  @Test
  void aSecondOfferWithTheSameIdentityIsAmbiguous(@TempDir Path root) {
    var siteUri = root.resolve(FILE).toUri().toString();
    var reply =
        List.of(
            action(Map.of("documentChanges", List.of())),
            action(Map.of("changes", Map.of(siteUri, List.of(textEdit("stone"))))));
    var offer = FindingFix.read(reply, FINDING, root, FILE);
    assertNull(offer.fix());
    assertEquals("The engine offered more than one matching fix.", offer.reason());
  }

  @Test
  void aPreviewUsesTheExactTextOfTheEdit(@TempDir Path root) {
    var changes = Map.of(root.resolve(FILE).toUri().toString(), List.of(textEdit("stone")));
    var fix =
        FindingFix.read(List.of(action(Map.of("changes", changes))), FINDING, root, FILE).fix();
    var range =
        new WorkspaceEdit.Range(new WorkspaceEdit.Position(0, 2), new WorkspaceEdit.Position(0, 4));
    assertEquals(List.of(new FindingFix.Snippet(range, "🧱", "stone")), fix.snippets("a 🧱 z\r\n"));
    assertThrows(IllegalArgumentException.class, () -> fix.snippets("abc🧱\n"));
  }

  @Test
  void anInvalidPositionExcludesTheOffer(@TempDir Path root) {
    var invalidRange =
        Map.of(
            "start",
            Map.of("line", -1L, "character", 0L),
            "end",
            Map.of("line", 0L, "character", 2L));
    var edit = Map.of("range", invalidRange, "newText", "stone");
    var changes = Map.of(root.resolve("site.ae").toUri().toString(), List.of(edit));

    var offer = FindingFix.read(List.of(action(Map.of("changes", changes))), FINDING, root, FILE);
    assertNull(offer.fix());
    assertEquals(
        "The engine returned unsupported text changes. Open their source.", offer.reason());
  }

  private static Map<String, Object> action(Map<String, ?> edit) {
    return Map.of(
        "kind",
        "quickfix",
        "title",
        FINDING.fixTitle(),
        "diagnostics",
        List.of(
            Map.of(
                "code",
                FINDING.code(),
                "message",
                FINDING.message(),
                "range",
                FindingFix.range(FINDING))),
        "edit",
        edit);
  }

  private static Map<String, Object> textEdit(String text) {
    return Map.of("range", FindingFix.range(FINDING), "newText", text);
  }
}
