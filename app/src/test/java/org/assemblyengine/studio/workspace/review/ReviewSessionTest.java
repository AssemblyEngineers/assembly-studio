package org.assemblyengine.studio.workspace.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.assemblyengine.studio.checkpoint.FileChange;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.shapes.AddressChanges;
import org.assemblyengine.studio.workspace.editor.DesignHistory;
import org.junit.jupiter.api.Test;

class ReviewSessionTest {
  private static final Optional<String> COMPILE = Optional.of("compile");

  @Test
  void lateAnswersBelongToEachKeepEvenWhenTheCompileIsTheSame() {
    var session = new ReviewSession();
    var first = step();
    var second = step();
    var firstAnswer = changes("bridge");
    var secondAnswer = changes("ramp");

    session.show(review(1, "bridge"), false);
    var firstRequest = session.requestAddresses(COMPILE);
    session.keep(first, () -> COMPILE);
    session.closeReview();
    session.show(review(2, "ramp"), false);
    var secondRequest = session.requestAddresses(COMPILE);
    session.keep(second, () -> COMPILE);
    session.closeReview();
    session.reopen(first);

    assertFalse(session.isCurrent(firstRequest));
    assertFalse(session.isCurrent(secondRequest));
    assertFalse(session.completeKept(secondRequest, secondAnswer, first));
    assertTrue(session.completeKept(firstRequest, firstAnswer, first));
    assertEquals(firstAnswer, session.keptChanges(first));
    assertEquals(secondAnswer, session.keptChanges(second));
  }

  @Test
  void forgettingAStepRetiresItsPendingEvidence() {
    var session = new ReviewSession();
    var step = step();
    session.show(review(1, "bridge"), false);
    var request = session.requestAddresses(COMPILE);
    session.keep(step, () -> COMPILE);
    session.forget(step);

    assertFalse(session.completeKept(request, changes("bridge"), step));
    assertNull(session.keptChanges(step));
  }

  @Test
  void keepsAnAnswerDeliveredBetweenDiskCommitAndPublication() {
    var session = new ReviewSession();
    var kept = step();
    var found = changes("bridge");

    session.show(review(1, "bridge"), false);
    session.requestAddresses(COMPILE);
    session.answerDuringDecision(found);
    session.keep(kept, () -> COMPILE);
    session.closeReview();
    session.reopen(kept);

    assertEquals(found, session.changes());
    assertEquals(1, session.answersWhileClosing());
  }

  @Test
  void savedReadIsScopedToTheExactComparison() {
    var session = new ReviewSession();
    var request = new CompletableFuture<List<AddressChanges.Change>>();
    session.show(review(1, "bridge"), false);
    session.trackSaved(request);

    session.show(review(1, "bridge"), false);
    assertTrue(session.isSavedRequest(request));

    session.show(review(1, "ramp"), false);
    assertTrue(request.isCancelled());
    assertFalse(session.isSavedRequest(request));
  }

  @Test
  void onlyTheCurrentAdoptionCanReleaseItsPublication() {
    var session = new ReviewSession();
    var before = review(1, "bridge");
    var after = review(1, "ramp");
    session.beginAdoption(before);
    session.beginAdoption(after);

    assertFalse(session.finishAdoption(before));
    assertTrue(session.adopting());
    assertTrue(session.finishAdoption(after));
    assertFalse(session.adopting());

    session.beginAdoption(after);
    session.closeReview();
    assertFalse(session.finishAdoption(after));
  }

  private static Review review(long checkpoint, String after) {
    var file =
        new Review.FileDiff("design.ae", FileChange.Kind.CHANGED, false, true, "before", after);
    return new Review(
        checkpoint,
        Instant.EPOCH,
        List.of(file),
        Optional.empty(),
        "",
        Optional.empty(),
        Optional.empty(),
        List.of());
  }

  private static DesignHistory.Step step() {
    return new DesignHistory.Step(
        "Keep changes",
        List.of(Path.of("design.ae")),
        (redo, discard, done) -> done.accept(null),
        () -> {},
        false,
        null);
  }

  private static List<AddressChanges.Change> changes(String name) {
    return List.of(
        new AddressChanges.Change(
            name,
            null,
            name,
            name + " added",
            AddressChanges.Kind.ADDED,
            Optional.empty(),
            Optional.empty()));
  }
}
