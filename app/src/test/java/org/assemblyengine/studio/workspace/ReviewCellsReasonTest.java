package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.serve.ServeError;
import org.junit.jupiter.api.Test;

/// The engine refuses design cells with `no_design` when it placed none, and that happens when the
/// inputs that place cells are not chosen: the reviewer is told which one, not that the engine is
/// slow.
class ReviewCellsReasonTest {
  private static final ServeError NO_DESIGN =
      ServeError.of(
          -32602,
          "Invalid params",
          Map.of("finding", Map.of("cause", "no_design", "code", "AE7006")));
  private static final LanguageContext.Input CHOSEN = new LanguageContext.Input("abc", "client");

  private static Optional<LanguageContext> context(
      LanguageContext.Input snapshot, LanguageContext.Input registry) {
    return Optional.of(new LanguageContext(1, snapshot, registry));
  }

  @Test
  void noDesignNamesTheInputThatIsNotChosen() {
    assertEquals(
        "No block list is chosen for design checks, so the engine has placed no cells."
            + " Choose a block list to see them.",
        ProposalController.reason(NO_DESIGN, context(CHOSEN, null)));
    assertEquals(
        "No world snapshot is chosen for design checks, so the engine has placed no cells."
            + " Choose a snapshot to see them.",
        ProposalController.reason(NO_DESIGN, context(null, CHOSEN)));
    assertEquals(
        "The engine has not placed the cells of any element yet.",
        ProposalController.reason(NO_DESIGN, context(CHOSEN, CHOSEN)));
    assertEquals(
        "The engine did not send the cells in time. It may still be checking the design.",
        ProposalController.reason(new TimeoutException(), context(CHOSEN, CHOSEN)));
  }

  @Test
  void theExactRefusalIsKeptForDetails() {
    var unread = ProposalController.unread(new IOException("Why.", NO_DESIGN));
    assertEquals("Why.", unread.reason());
    assertEquals(
        "ae/scene/designCells: Invalid params (code -32602)\n"
            + org.assemblyengine.studio.json.Json.encode(NO_DESIGN.data()),
        unread.detail());
    var plain = ProposalController.unread(new IOException("Not checked yet."));
    assertEquals("", plain.detail(), "a reason with nothing behind it has no Details");
  }

  @Test
  void aCleanCheckWithNoPlacedCellsDoesNotReadAsAPass() {
    assertEquals(
        "No findings in the changed files, but their cells were not checked: no block list is"
            + " chosen.",
        ProposalController.changedFilesCheck(
            0, 0, ProposalController.unplaced(context(CHOSEN, null))));
    assertEquals(
        "Checked as proposed. No findings in the changed files.",
        ProposalController.changedFilesCheck(
            0, 0, ProposalController.unplaced(context(CHOSEN, CHOSEN))));
    assertEquals(
        "1 finding in the changed files. Their cells were not checked: no block list is chosen.",
        ProposalController.changedFilesCheck(
            1, 0, ProposalController.unplaced(context(CHOSEN, null))),
        "findings about the text do not mean the cells were checked");
    assertEquals(
        "1 finding in the changed files.",
        ProposalController.changedFilesCheck(
            1, 0, ProposalController.unplaced(context(CHOSEN, CHOSEN))));
  }

  /// The bug the maintainer saw: once a block list was chosen, the compile from before it still
  /// read as a clean check with it. A compile of other inputs reads as still checking.
  @Test
  void aCompileOfOtherInputsIsNotACheckWithTheChosenOnes() {
    assertEquals(
        "Checking the proposed files…",
        ProposalController.checkText(false, false, true, 0, 0, null, null),
        "the old compile's clean result is not a check with the block list chosen now");
    assertEquals(
        "Checking the proposed files…",
        ProposalController.checkText(false, false, true, 2, 0, null, null));
    assertEquals(
        "Checking the proposed files…",
        ProposalController.checkText(true, true, false, 0, 0, null, null));
    assertEquals(
        "The engine has not checked the proposed files.",
        ProposalController.checkText(false, true, false, 0, 0, null, null));
    assertEquals(
        "Checked as proposed. No findings in the changed files.",
        ProposalController.checkText(false, true, true, 0, 0, null, null));
    assertEquals(
        "1 finding in the changed files.",
        ProposalController.checkText(false, true, true, 1, 0, null, null));
  }

  /// A stop from before the inputs were chosen is not handed to Review, so while their own check
  /// has yet to report, Review does not say that it stopped.
  @Test
  void aStopFromBeforeTheChoiceIsNotAStopOfItsCheck() {
    assertEquals(
        "Checking the proposed files…",
        ProposalController.checkText(false, false, true, 0, 0, null, null));
    assertEquals(
        "Checking the proposed files…",
        ProposalController.checkText(true, false, true, 0, 0, null, stop("time_limit")),
        "a running check is not a stopped one");
  }

  private static org.assemblyengine.studio.lsp.LanguageServer.CheckStop stop(String reason) {
    return new org.assemblyengine.studio.lsp.LanguageServer.CheckStop(
        "It stopped.", reason, "exited".equals(reason));
  }

  private static final String UNCHECKED =
      "It stopped. The proposed files are not checked with the world snapshot and block list"
          + " chosen now. ";

  /// The check of newly chosen inputs stopped. Nothing is checking, so Review says the check
  /// stopped and what gets the files checked, which differs by why the engine stopped.
  @Test
  void aCheckThatStoppedAfterTheInputsChangedSaysWhatChecksTheFilesAgain() {
    assertEquals(
        UNCHECKED + "Retry design checks to check them.",
        ProposalController.checkText(false, false, false, 2, 0, null, stop("exited")));
    assertEquals(
        UNCHECKED
            + "The engine checks them again once the design, the world snapshot or the block"
            + " list changes. Restarting the engine checks the same files again, and may stop"
            + " the same way.",
        ProposalController.checkText(false, false, true, 0, 0, null, stop("time_limit")));
    assertEquals(
        UNCHECKED
            + "The engine checks them again by itself. Restart the engine if no check follows.",
        ProposalController.checkText(false, false, true, 0, 0, null, stop("overflow")));
    assertEquals(
        UNCHECKED
            + "Restart the engine to check them. It may stop the same way while it is short of"
            + " resources.",
        ProposalController.checkText(false, false, true, 0, 0, null, stop("resource")));
    assertEquals(
        UNCHECKED + "Restart the engine to check them.",
        ProposalController.checkText(false, false, true, 0, 0, null, stop(null)));
    assertEquals(
        "Checking the proposed files…",
        ProposalController.checkText(true, false, true, 0, 0, null, stop("time_limit")),
        "a check asked for again is running");
    assertEquals(
        "1 finding in the changed files.",
        ProposalController.checkText(false, true, true, 1, 0, null, stop("time_limit")),
        "a compile of the chosen inputs is a check with them");
  }

  /// The line names a step only where its button is shown, and the button is the step it names.
  @Test
  void theStepBesideAStoppedCheckIsTheOneItsLineNames() {
    assertEquals(
        "language.retry-design-checks",
        ProposalController.checkAction(false, false, stop("exited")));
    for (var reason : java.util.Arrays.asList("time_limit", "overflow", "resource", null))
      assertEquals(
          "language.restart", ProposalController.checkAction(false, false, stop(reason)), reason);
    assertNull(ProposalController.checkAction(true, false, stop("exited")), "a check is running");
    assertNull(ProposalController.checkAction(false, true, stop("exited")), "the check is current");
    assertNull(ProposalController.checkAction(false, false, null), "nothing stopped");
  }

  /// The findings are current exactly when the check line reports what the check found.
  @Test
  void findingsStandAsTheCheckLineDoes() {
    var current = ProposalFiles.Standing.CURRENT;
    var stale = ProposalFiles.Standing.STALE;
    assertEquals(current, ProposalController.findingsStanding(false, false, false, true, true, 0));
    assertEquals(current, ProposalController.findingsStanding(false, false, false, true, false, 1));
    assertEquals(
        stale,
        ProposalController.findingsStanding(false, false, false, true, false, 0),
        "the engine has not checked the files");
    assertEquals(
        stale,
        ProposalController.findingsStanding(false, true, false, true, true, 1),
        "open text differs from the files, or they are being published");
    assertEquals(stale, ProposalController.findingsStanding(false, false, true, true, true, 1));
    assertEquals(
        stale,
        ProposalController.findingsStanding(false, false, false, false, true, 1),
        "checked with other inputs, or stopped");
    assertEquals(
        ProposalFiles.Standing.HELD,
        ProposalController.findingsStanding(true, false, false, true, true, 1));
    for (boolean checking : new boolean[] {false, true})
      for (boolean chosen : new boolean[] {false, true})
        for (boolean designCurrent : new boolean[] {false, true})
          for (int findings : new int[] {0, 2}) {
            var line =
                ProposalController.checkText(
                    checking, chosen, designCurrent, findings, 0, null, null);
            assertEquals(
                line.equals(ProposalController.changedFilesCheck(findings, 0, null)),
                ProposalController.findingsStanding(
                        false, false, checking, chosen, designCurrent, findings)
                    == current,
                line);
          }
  }

  @Test
  void findingsThatStopAPlanInOtherFilesAreCounted() {
    var changed = finding("plots/east.ae", "error");
    var broken = finding("plots/west.ae", "error");
    var alsoBroken = finding("lib/names.ae", "error");
    var warned = finding("plots/west.ae", "warning");
    var planOnly =
        new org.assemblyengine.studio.findings.Findings.Finding(
            "Plan p-1", "error", "AE5000", null, null, "stopped", "p-1", null);
    var all = java.util.List.of(changed, broken, warned, alsoBroken, planOnly);
    assertEquals(
        3,
        ProposalController.stoppingElsewhere(all, java.util.List.of(changed)),
        "two in other files, and one of the site with no place in a file");
    assertEquals(
        0,
        ProposalController.stoppingElsewhere(
            java.util.List.of(changed), java.util.List.of(changed)));
    assertEquals(4, ProposalController.stoppingElsewhere(all, java.util.List.of()));
  }

  private static org.assemblyengine.studio.findings.Findings.Finding finding(
      String file, String severity) {
    var diagnostic =
        new org.assemblyengine.studio.lsp.LanguageServer.Diagnostic(
            file, 1, 0, 3, severity.equals("error") ? 1 : 2, "AE4090", "x", "c", "m", null);
    return new org.assemblyengine.studio.findings.Findings.Finding(
        file, severity, "AE4090", null, null, "m", file + ":1:1", diagnostic);
  }
}
