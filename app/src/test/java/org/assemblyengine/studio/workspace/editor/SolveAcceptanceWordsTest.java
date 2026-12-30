package org.assemblyengine.studio.workspace.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Collections;
import org.assemblyengine.studio.contracts.NewerWorld;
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

  // Plant: the sentence of a converted world in place of the refusal denies that a file changed.
  @Test
  void aSetThatAConversionStoppedPartwayKeepsItsFilesAndSaysToUpdate() {
    var two = Collections.nCopies(2, (SolverOffer.Request) null);
    var left =
        "Studio couldn’t put every file back. These are still changed: design.ae. "
            + NewerWorld.ADVICE;
    // The rollback keeps the refusal that stopped it with the failure.
    var stopped = Refusals.stoppedPartway(left);
    stopped.addSuppressed(new NewerWorld.Refused());

    var said = SolveAcceptanceRun.refusal(two, stopped);
    var shown = NewerWorld.words(said.message(), null);

    assertEquals("Studio couldn’t accept these solves. " + left, shown.line());
    assertFalse(shown.again());
  }

  @Test
  void aSolveRefusedBeforeItsFirstWriteIsTheConvertedWorldsSentence() {
    var two = Collections.nCopies(2, (SolverOffer.Request) null);

    var said = SolveAcceptanceRun.refusal(two, new NewerWorld.Refused());

    assertEquals(NewerWorld.SENTENCE, said.message());
  }
}
