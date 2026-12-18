package org.assemblyengine.studio.workspace.findings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.List;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.ExtensionUiFixture;
import org.assemblyengine.studio.workspace.editor.FindingFix;
import org.junit.jupiter.api.Test;

class FindingFixComparisonTest {
  private static final Path FIRST = Path.of("repairs/east/piers.ae");
  private static final Path SECOND = Path.of("repairs/west/piers.ae");

  @Test
  void aFixWithoutAKnownDeclarationShowsItsFullPathAndExactRange() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var diagnostic =
          new Diagnostic(FIRST.toString(), 2, 4, 7, 1, "AE1001", null, null, "Unexpected text.");
      var edit =
          new FindingFix.Snippet(new Range(new Position(2, 4), new Position(2, 7)), "bad", "");
      var row = new FindingFixReview.Row(diagnostic, "Remove text", List.of(edit), List.of(), null);
      var comparison = new FindingFixComparison(id -> {});
      comparison.show(
          Findings.fromDiagnostic(diagnostic),
          row,
          new FindingFixReview.Update(List.of(row), false, null),
          null,
          "Preview selection stays on west_edge in " + SECOND + ".",
          null,
          null);
      assertNull(namedText(comparison, "findingFixTarget"));
      assertEquals(FIRST.toString(), namedText(comparison, "findingFixPath").getText());
      assertTrue(textVisible(comparison, "Line 3, columns 5 to 7"));
    });
  }

  private static JTextComponent namedText(Component surface, String name) {
    return (JTextComponent) ExtensionUiFixture.named(surface, name);
  }

  private static boolean textVisible(Component root, String text) {
    if (!root.isVisible()) return false;
    if (root instanceof JTextComponent field && field.getText().contains(text)) return true;
    if (root instanceof Container parent)
      for (var child : parent.getComponents()) if (textVisible(child, text)) return true;
    return false;
  }
}
