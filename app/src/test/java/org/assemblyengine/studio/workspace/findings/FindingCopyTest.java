package org.assemblyengine.studio.workspace.findings;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.OptionalInt;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.inspector.FindingCopy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class FindingCopyTest {
  /// The title beside a finding's line is drawn as plain text, where the catalog's backticks showed
  /// as they are: "`site.ae` holds only the site block".
  @Test
  void theInlineTitleShowsNoBackticks() {
    var finding =
        new Findings.Finding(
            "site.ae",
            Findings.ERROR,
            "AE2002",
            "platform",
            "not_accepted",
            "`site.ae` holds only the site block, so a cells block cannot be here.",
            "site.ae:7:1",
            null);
    assertEquals(
        "site.ae holds only the site block, so a cells block cannot be here.",
        FindingCopy.inlineTitle(finding, finding.message()));
  }

  /// The open card holds the whole explanation, so the line keeps its first sentence. The engine
  /// breaks sentences with a newline, which the line drew as nothing: "support.Build".
  @Test
  void theInlineTitleKeepsTheFirstSentenceOfTheElementsMessage() {
    var finding =
        new Findings.Finding(
            "platform.ae",
            Findings.ERROR,
            "AE5010",
            "platform_two",
            null,
            "The cells of `platform_two` leave a component of blocks with no support.\n"
                + "Build a support under the component. A cells element that sets air raises it.",
            "platform.ae:15:1",
            null);
    assertEquals(
        "platform_two: The cells of platform_two leave a component of blocks with no support.",
        FindingCopy.inlineTitle(finding, "platform_two: " + finding.message()));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "AE2005|grade|More than one block is named `grade`: `earthwork grade` in `fixture/grade.ae`"
            + " line 1 and `earthwork grade` in `grade.ae` line 1. Element names are shared."
            + "|More than one block is named grade",
        "AE2003||The site block belongs in `site.ae`, not in a design file."
            + "|The site block belongs in site.ae, not in a design file"
      })
  void aFindingHeadlineNamesTheProblemInOneLine(
      String code, String name, String message, String headline) {
    var diagnostic = new Diagnostic("grade.ae", 0, 0, 5, 1, code, name, null, message);
    assertEquals(headline, FindingCopy.headline(Findings.fromDiagnostic(diagnostic)));
  }

  @Test
  void aHeadlineEndsWhereTheEnginesFirstLineEnds() {
    var diagnostic =
        new Diagnostic(
            "fixture/site.ae",
            0,
            0,
            4,
            1,
            "AE2003",
            null,
            null,
            "The site block belongs in `site.ae`, not in a design file.\nMove it to `site.ae`.");
    assertEquals(
        "The site block belongs in site.ae, not in a design file",
        FindingCopy.headline(Findings.fromDiagnostic(diagnostic)));
  }

  @ParameterizedTest
  @CsvSource({
    "sets_no_cells, No cells to change",
    "nothing_written, The cells are already in place"
  })
  void aNoWriteWarningExplainsWhichResultTheEngineFound(String cause, String title) {
    var diagnostic =
        new Diagnostic("grade.ae", 0, 10, 15, 2, "AE5007", null, cause, "grade wrote nothing.");
    var finding = Findings.fromDiagnostic(diagnostic);
    assertEquals(title, FindingCopy.title(finding));
    assertEquals("AE5007\ngrade wrote nothing.\n" + cause, FindingCopy.details(finding));
  }

  @ParameterizedTest
  @CsvSource(
      value = {
        "stale, The design or the ground changed since the last solve, 1 element to solve",
        "absent, Needs solve, 1 element to solve",
        "invalid, Studio couldn’t read the solve result, 1 error",
        "missing_cause, Problem with the solve, 1 error",
        "'', Problem with the solve, 1 error"
      },
      nullValues = "missing_cause")
  void solveCauseDeterminesTheSourceCopyAndStatus(String cause, String title, String count)
      throws Exception {
    var diagnostic =
        new Diagnostic("grade.ae", 0, 10, 15, 1, "AE3005", null, cause, "Solve finding.");
    var severity = SolveStanding.of(diagnostic).needed() ? Findings.NEEDS_SOLVE : Findings.ERROR;
    var finding =
        new Findings.Finding(
            diagnostic.file(),
            severity,
            diagnostic.code(),
            "grade",
            cause,
            diagnostic.message(),
            "grade.ae:1:11",
            diagnostic);
    assertEquals(title, FindingCopy.title(finding));
    assertEquals(
        "stale".equals(cause) ? "Needs solve" : title, FindingCopy.inlineTitle(finding, title));
    assertEquals(
        diagnostic.code()
            + "\n"
            + diagnostic.message()
            + (cause == null || cause.isBlank() ? "" : "\n" + cause),
        FindingCopy.details(finding));

    var server =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (_, method, args) ->
                    switch (method.getName()) {
                      case "state" -> LanguageServer.State.READY;
                      case "diagnostics" -> List.of(diagnostic);
                      case "pendingSolveCount" -> OptionalInt.empty();
                      default -> throw new AssertionError(method);
                    });
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      assertEquals(count, FindingCount.item(server, null).getText());
    });
  }
}
