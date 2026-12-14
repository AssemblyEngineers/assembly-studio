package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.cli.StaleSolve;
import org.assemblyengine.studio.proposal.SolverOffer;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.junit.jupiter.api.Test;

class SolveReviewsTest {
  @Test
  void aCancelledPressCannotClaimAnEquivalentLaterPress() {
    var reviews = new SolveReviews();
    var review = single();
    reviews.show(review);
    var cancelled = reviews.defer(7);
    reviews.cancelDeferred();
    var waiting = reviews.defer(7);

    assertEquals(cancelled, waiting);
    assertFalse(reviews.claim(cancelled));
    assertTrue(reviews.claim(waiting));
    assertFalse(reviews.claim(waiting));
    assertNull(reviews.deferredRefusal(waiting, 7, candidate -> candidate == review));
  }

  @Test
  void aDeferredPressIsBoundToReviewIdentityOwnerAndDesignGeneration() {
    var reviews = new SolveReviews();
    var current = single();
    reviews.show(current);
    var waiting = reviews.defer(7);

    assertEquals(
        SolveReviews.Refusal.DESIGN_CHANGED, reviews.deferredRefusal(waiting, 8, owner -> true));
    assertEquals(
        SolveReviews.Refusal.REPLACED, reviews.deferredRefusal(waiting, 7, owner -> false));
    assertFalse(reviews.canCommit(current, owner -> false));

    var replacement = single();
    assertEquals(current, replacement);
    reviews.show(replacement);
    assertEquals(SolveReviews.Refusal.REPLACED, reviews.deferredRefusal(waiting, 7, owner -> true));
    assertFalse(reviews.canCommit(current, owner -> true));
    reviews.requireRerun(current);
    assertTrue(reviews.canCommit(replacement, owner -> true));
  }

  @Test
  void aBatchHasOneCommitGuardAndKeepsSolveOrder() {
    var reviews = new SolveReviews();
    var first = member("bridge");
    var second = member("ramp");
    var review = new SolveReviews.Batch(List.of(first, second), 7, 20);
    reviews.show(review);

    assertEquals(List.of(first.request(), second.request()), review.requests());
    assertTrue(reviews.canCommit(review, owner -> false));
    assertEquals(
        SolveReviews.Block.OutOfDate.INSTANCE,
        reviews.batchBlock(8, file -> true, () -> "Waiting"));
    assertEquals(
        new SolveReviews.Block.CloseFile(Path.of("ramp.ae")),
        reviews.batchBlock(7, Path.of("ramp.ae")::equals, () -> "Waiting"));
    assertEquals(
        new SolveReviews.Block.Wait("Waiting"),
        reviews.batchBlock(7, file -> false, () -> "Waiting"));
    assertNull(reviews.batchBlock(7, file -> false, () -> null));

    assertFalse(reviews.designFileChanged(19));
    assertTrue(reviews.canCommit(review, owner -> false));
    assertTrue(reviews.designFileChanged(20));
    assertFalse(reviews.canCommit(review, owner -> false));
    assertEquals(
        SolveReviews.Block.OutOfDate.INSTANCE, reviews.batchBlock(7, file -> false, () -> null));
  }

  @Test
  void cancellationAfterPreparationRetiresTheWholeSet() {
    var member = member("bridge");
    var finished = new StaleSolveEvents.ReviewSet(List.of(member.job()));
    var prepared = new SolveResults.PreparedSet(finished, List.of(member));
    var run = new SolveResults.Run(new StaleSolve(), 7, 20);

    assertEquals(prepared, prepared.afterCancellation(run));
    run.command().cancel();
    var cancelled = prepared.afterCancellation(run);
    assertEquals(List.of(), cancelled.members());
    assertEquals(
        new StaleSolveEvents.Cancelled(finished.jobs(), true),
        assertInstanceOf(StaleSolveEvents.Cancelled.class, cancelled.outcome()));
  }

  private static SolveReviews.Single single() {
    return new SolveReviews.Single(request("bridge"), offer("bridge"), null, List.of());
  }

  private static SolveReviews.Member member(String name) {
    return new SolveReviews.Member(
        new StaleSolveEvents.Job(name, "component", "solver", name, Optional.empty()),
        request(name),
        offer(name),
        List.of(),
        null);
  }

  private static SolverOffer.Request request(String name) {
    return new SolverOffer.Request(name, "component", null, null);
  }

  private static SolverOffer offer(String name) {
    return new SolverOffer(
        name, null, null, null, List.of(), Path.of(name + ".ae"), null, null, null, null, null);
  }
}
