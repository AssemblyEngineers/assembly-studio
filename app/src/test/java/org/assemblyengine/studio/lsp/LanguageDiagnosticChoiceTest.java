package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.assemblyengine.studio.contracts.FindingCells;
import org.junit.jupiter.api.Test;

final class LanguageDiagnosticChoiceTest {
  @Test
  void aChoiceRequiresTheReportedVersionLiteralAndWholeMemberName() {
    var literal = "diagonal";
    var assignment = "  facing \t= " + literal;
    var text = "fill = {\r\n" + assignment + "\r\n}\r\n";
    int start = assignment.indexOf(literal);
    var diagnostic =
        new LanguageServer.Diagnostic(
            "site.ae",
            1,
            start,
            start + literal.length(),
            1,
            "AE2001",
            null,
            "unsupported_choice",
            "Choose a facing",
            FindingCells.none(),
            "",
            "",
            "facing",
            true,
            null,
            new LanguageServer.Diagnostic.ChoiceSource(literal, 7));

    assertTrue(diagnostic.currentChoice(text, "facing", 7));
    assertFalse(diagnostic.currentChoice(text, "facing", 8));
    assertFalse(diagnostic.currentChoice(text, "floor", 7));
    assertFalse(diagnostic.currentChoice(text.replace("  facing", " _facing"), "facing", 7));
    assertFalse(diagnostic.currentChoice(text.replace(literal, "backward"), "facing", 7));
    assertFalse(diagnostic.currentChoice(text.replace("=", "+"), "facing", 7));
    assertFalse(diagnostic.currentChoice("fill = {\r\n  facing", "facing", 7));
  }
}
