package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FindingFixOfferTest {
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
  void aRefusedFileRejectsTheFirstMatchingOfferInFull(@TempDir Path root) {
    var accepted = Map.of(root.resolve("site.ae").toUri().toString(), List.of(textEdit("stone")));
    var mixed = new LinkedHashMap<>(accepted);
    mixed.put(root.resolveSibling("outside.ae").toUri().toString(), List.of(textEdit("stone")));
    var reply = List.of(action(Map.of("changes", mixed)), action(Map.of("changes", accepted)));

    assertTrue(FindingFix.offered(reply, FINDING, root, Map.of()).isEmpty());
  }

  @Test
  void skipsOtherEditFormsAndKeepsFileOrderAndRequestedVersions(@TempDir Path root) {
    var designUri = root.resolve("design.ae").toUri().toString();
    var siteUri = root.resolve("site.ae").toUri().toString();
    var files = new LinkedHashMap<String, List<Map<String, Object>>>();
    files.put(designUri, List.of(textEdit("stone"), textEdit("dirt")));
    files.put(siteUri, List.of(textEdit("sand")));
    var reply =
        List.of(action(Map.of("documentChanges", List.of())), action(Map.of("changes", files)));
    var range =
        new WorkspaceEdit.Range(new WorkspaceEdit.Position(0, 2), new WorkspaceEdit.Position(0, 4));

    var edit = FindingFix.offered(reply, FINDING, root, Map.of("design.ae", 9)).orElseThrow();

    assertEquals(
        List.of(
            new WorkspaceEdit.FileEdit(
                designUri,
                9L,
                List.of(
                    new WorkspaceEdit.TextEdit(range, "stone"),
                    new WorkspaceEdit.TextEdit(range, "dirt"))),
            new WorkspaceEdit.FileEdit(
                siteUri, null, List.of(new WorkspaceEdit.TextEdit(range, "sand")))),
        edit.changes());
  }

  @Test
  void anInvalidPositionInTheSelectedEditRetainsItsError(@TempDir Path root) {
    var invalidRange =
        Map.of(
            "start",
            Map.of("line", -1L, "character", 0L),
            "end",
            Map.of("line", 0L, "character", 2L));
    var edit = Map.of("range", invalidRange, "newText", "stone");
    var changes = Map.of(root.resolve("site.ae").toUri().toString(), List.of(edit));

    var failure =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                FindingFix.offered(
                    List.of(action(Map.of("changes", changes))), FINDING, root, Map.of()));
    assertEquals("Invalid edit position", failure.getMessage());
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
