package org.assemblyengine.studio.workspace.review;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.junit.jupiter.api.Test;

/// What the status bar says while a solve of everything out of date runs and once it is cancelled.
class StaleSolveTextTest {
  private static StaleSolveEvents.Job job(String element) {
    return new StaleSolveEvents.Job(
        element, "test.chain", "lay", element + "-job", Optional.empty());
  }

  // Plant: a step count without its total reads "1 of -1 done."
  @Test
  void progressNamesTheElementItsPlaceAndItsStep() {
    assertEquals(
        "Solving trunk (element 1).",
        ProposalController.progressText(new StaleSolveEvents.Progress("trunk", 1, -1, -1)));
    assertEquals(
        "Solving bridge (element 2). 3 of 5 done.",
        ProposalController.progressText(new StaleSolveEvents.Progress("bridge", 2, 3, 5)));
    assertEquals(
        "Solving cut (element 3).",
        ProposalController.progressText(new StaleSolveEvents.Progress("cut", 3, 1, -1)));
  }

  // Plant: a message that calls every cancelled run's jobs unfinished misdescribes a run that
  // finished before the cancel came.
  @Test
  void aRunThatFinishedBeforeTheCancelIsNotCalledUnfinished() {
    assertEquals(
        "Solve cancelled. No files changed. The finished solves of trunk, bridge stay in"
            + " .ae/jobs.",
        ProposalController.cancelledText(
            new StaleSolveEvents.Cancelled(List.of(job("trunk"), job("bridge")), true)));
  }

  // Plant: a message that does not name the started jobs leaves the builder no way to find what
  // the engine could not tidy up.
  @Test
  void cancelledSaysNothingChangedAndWhatWasLeft() {
    assertEquals(
        "Solve cancelled. No files changed.",
        ProposalController.cancelledText(new StaleSolveEvents.Cancelled(List.of(), false)));
    assertEquals(
        "Solve cancelled. No files changed. The unfinished solve of trunk stays in .ae/jobs.",
        ProposalController.cancelledText(
            new StaleSolveEvents.Cancelled(List.of(job("trunk")), false)));
    assertEquals(
        "Solve cancelled. No files changed. The unfinished solves of trunk, bridge stay in"
            + " .ae/jobs.",
        ProposalController.cancelledText(
            new StaleSolveEvents.Cancelled(List.of(job("trunk"), job("bridge")), false)));
  }
}
