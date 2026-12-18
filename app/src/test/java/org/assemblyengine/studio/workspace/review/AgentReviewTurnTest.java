package org.assemblyengine.studio.workspace.review;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;

class AgentReviewTurnTest {
  @Test
  void onlyTheReservedTurnCanFinishAndOnlyOnce() {
    var state = new AgentReviewTurn();
    var turn = new ProposalController.AgentTurn(1, true);
    state.reserve();
    var preparing = state.<ProposalController.AgentTurn>begin();
    state.prepared(turn);
    assertFalse(state.canFinish(turn));
    assertTrue(state.finished(preparing, false));

    assertTrue(state.canFinish(turn));
    assertFalse(state.canFinish(new ProposalController.AgentTurn(1, true)));
    var finishing = state.<String>begin();
    assertFalse(state.finished(preparing, true));
    assertFalse(state.canFinish(turn));
    assertTrue(state.finished(finishing, true));
    assertFalse(state.reserved());
    assertFalse(state.canFinish(turn));
  }

  @Test
  void closeReleasesTheReservationAndRejectsItsPendingOperation() {
    var state = new AgentReviewTurn();
    state.reserve();
    var operation = state.<String>begin();

    state.close();

    assertFalse(state.reserved());
    assertThrows(CompletionException.class, operation::join);
    assertFalse(state.finished(operation, true));
  }
}
