package org.assemblyengine.studio.workspace.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Collections;
import org.assemblyengine.studio.proposal.Refusals;
import org.assemblyengine.studio.proposal.SolverOffer;
import org.junit.jupiter.api.Test;

class SolveAcceptanceWordsTest {
  // Plant: a set says no files changed whatever the refusal says.
  @Test
  void aSetThatCouldNotBeRolledBackDoesNotSayNothingChanged() {
    var two = Collections.nCopies(2, (SolverOffer.Request) null);
    var left = "Studio couldn’t put every file back. These are still changed: design.ae.";

    var said = SolveAcceptanceRun.refusal(two, Refusals.stoppedPartway(left));

    assertEquals("Studio couldn’t accept these solves. " + left, said.message());
  }
}
