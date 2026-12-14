package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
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
        CheckpointReview.reason(NO_DESIGN, context(CHOSEN, null)));
    assertEquals(
        "No world snapshot is chosen for design checks, so the engine has placed no cells."
            + " Choose a snapshot to see them.",
        CheckpointReview.reason(NO_DESIGN, context(null, CHOSEN)));
    assertEquals(
        "The engine has not placed the cells of any element yet.",
        CheckpointReview.reason(NO_DESIGN, context(CHOSEN, CHOSEN)));
    assertEquals(
        "The engine did not send the cells in time. It may still be checking the design.",
        CheckpointReview.reason(new TimeoutException(), context(CHOSEN, CHOSEN)));
  }

  @Test
  void theExactRefusalIsKeptForDetails() {
    var unread = CheckpointReview.unread(new IOException("Why.", NO_DESIGN));
    assertEquals("Why.", unread.reason());
    assertEquals(
        "ae/scene/designCells: Invalid params (code -32602)\n"
            + org.assemblyengine.studio.json.Json.encode(NO_DESIGN.data()),
        unread.detail());
    var plain = CheckpointReview.unread(new IOException("Not checked yet."));
    assertEquals("", plain.detail(), "a reason with nothing behind it has no Details");
  }

  @Test
  void aCleanCheckWithNoPlacedCellsDoesNotReadAsAPass() {
    assertEquals(
        "No findings in the changed files, but their cells were not checked: no block list is"
            + " chosen.",
        ProposedFileCheck.changedFilesCheck(
            0, 0, ProposedFileCheck.unplaced(context(CHOSEN, null))));
    assertEquals(
        "Checked as proposed. No findings in the changed files.",
        ProposedFileCheck.changedFilesCheck(
            0, 0, ProposedFileCheck.unplaced(context(CHOSEN, CHOSEN))));
    assertEquals(
        "1 finding in the changed files. Their cells were not checked: no block list is chosen.",
        ProposedFileCheck.changedFilesCheck(
            1, 0, ProposedFileCheck.unplaced(context(CHOSEN, null))),
        "findings about the text do not mean the cells were checked");
    assertEquals(
        "1 finding in the changed files.",
        ProposedFileCheck.changedFilesCheck(
            1, 0, ProposedFileCheck.unplaced(context(CHOSEN, CHOSEN))));
  }

  private static ProposedFileCheck check(
      boolean running,
      boolean chosen,
      boolean current,
      int findings,
      LanguageServer.CheckStop stop) {
    return ProposedFileCheck.evaluate(
        new ProposedFileCheck.EngineState(running, chosen, current, stop), findings, 0, null);
  }

  private static final String OTHER_INPUTS =
      "The proposed files have not been checked with the selected inputs.";

  /// Choosing a new block list invalidates the earlier clean result, even before a new check
  /// starts.
  @Test
  void aCompileOfOtherInputsIsNotACheckWithTheChosenOnes() {
    assertEquals(
        OTHER_INPUTS,
        check(false, false, true, 0, null).message(),
        "the old compile's clean result is not a check with the block list chosen now");
    assertEquals(OTHER_INPUTS, check(false, false, true, 2, null).message());
    assertEquals("Checking the proposed files…", check(true, true, false, 0, null).message());
    assertEquals(
        "The engine has not checked the proposed files.",
        check(false, true, false, 0, null).message());
    assertEquals(
        "Checked as proposed. No findings in the changed files.",
        check(false, true, true, 0, null).message());
    assertEquals("1 finding in the changed files.", check(false, true, true, 1, null).message());
  }

  /// A stop from before the inputs were chosen is not handed to Review, so while their own check
  /// has yet to report, Review does not say that it stopped.
  @Test
  void aStopFromBeforeTheChoiceIsNotAStopOfItsCheck() {
    assertEquals(OTHER_INPUTS, check(false, false, true, 0, null).message());
    assertEquals(
        "Checking the proposed files…",
        check(true, false, true, 0, stop("time_limit")).message(),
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
        UNCHECKED + "Choose Retry design checks.",
        check(false, false, false, 2, stop("exited")).message());
    assertEquals(
        UNCHECKED
            + "The engine checks them again once the design, the world snapshot or the block"
            + " list changes. Restarting the engine checks the same files again, and may stop"
            + " the same way.",
        check(false, false, true, 0, stop("time_limit")).message());
    assertEquals(
        UNCHECKED
            + "The engine checks them again by itself. Restart the engine if no check follows.",
        check(false, false, true, 0, stop("overflow")).message());
    assertEquals(
        UNCHECKED
            + "Restart the engine to check them. It may stop the same way while it is short of"
            + " resources.",
        check(false, false, true, 0, stop("resource")).message());
    assertEquals(
        UNCHECKED + "Restart the engine to check them.",
        check(false, false, true, 0, stop(null)).message());
    assertEquals(
        "Checking the proposed files…",
        check(true, false, true, 0, stop("time_limit")).message(),
        "a check asked for again is running");
    assertEquals(
        "1 finding in the changed files.",
        check(false, true, true, 1, stop("time_limit")).message(),
        "a compile of the chosen inputs is a check with them");
  }

  /// The line names a step only where its button is shown, and the button is the step it names.
  @Test
  void theStepBesideAStoppedCheckIsTheOneItsLineNames() {
    assertEquals(
        "language.retry-design-checks", check(false, false, true, 0, stop("exited")).action());
    for (var reason : java.util.Arrays.asList("time_limit", "overflow", "resource", null))
      assertEquals("language.restart", check(false, false, true, 0, stop(reason)).action(), reason);
    assertNull(check(true, false, true, 0, stop("exited")).action(), "a check is running");
    assertNull(check(false, true, true, 0, stop("exited")).action(), "the check is current");
    assertNull(check(false, false, true, 0, null).action(), "nothing stopped");
  }

  /// The findings are current exactly when the check line reports what the check found.
  @Test
  void findingsStandAsTheCheckLineDoes() {
    var current = ProposedFileCheck.Standing.CURRENT;
    var stale = ProposedFileCheck.Standing.STALE;
    assertEquals(current, check(false, true, true, 0, null).standing());
    assertEquals(current, check(false, true, false, 1, null).standing());
    assertEquals(
        stale,
        check(false, true, false, 0, null).standing(),
        "the engine has not checked the files");
    assertEquals(stale, ProposedFileCheck.openEdits().standing());
    assertEquals(stale, ProposedFileCheck.adopting().standing());
    assertEquals(stale, check(true, true, true, 1, null).standing());
    assertEquals(stale, check(false, false, true, 1, null).standing(), "checked with other inputs");
    assertEquals(ProposedFileCheck.Standing.HELD, ProposedFileCheck.held().standing());
    for (boolean checking : new boolean[] {false, true})
      for (boolean chosen : new boolean[] {false, true})
        for (boolean designCurrent : new boolean[] {false, true})
          for (int findings : new int[] {0, 2}) {
            var result = check(checking, chosen, designCurrent, findings, null);
            assertEquals(
                result.message().equals(ProposedFileCheck.changedFilesCheck(findings, 0, null)),
                result.standing() == current,
                result.message());
          }
  }

  @Test
  void onlyARelevantCheckCanAttributePendingCellsToASolve() {
    var waiting = new ProposedFileCheck.EngineState(false, false, true, null);
    var stopped = new ProposedFileCheck.EngineState(false, false, true, stop("exited"));
    var complete = new ProposedFileCheck.EngineState(false, true, true, null);
    for (var state : java.util.List.of(waiting, stopped, complete)) {
      var check = ProposedFileCheck.evaluate(state, 2, 2, null);
      assertEquals(state == complete, check.cellsPending());
    }
    assertEquals(
        "2 elements need a solve in the changed files.",
        ProposedFileCheck.evaluate(complete, 2, 2, null).message());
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
        ProposedFileCheck.stoppingElsewhere(all, java.util.List.of(changed)),
        "two in other files, and one of the site with no place in a file");
    assertEquals(
        0,
        ProposedFileCheck.stoppingElsewhere(
            java.util.List.of(changed), java.util.List.of(changed)));
    assertEquals(4, ProposedFileCheck.stoppingElsewhere(all, java.util.List.of()));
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
