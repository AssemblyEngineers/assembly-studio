package org.assemblyengine.studio.workspace.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.cli.StaleSolve;
import org.assemblyengine.studio.proposal.SolverOffer;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.workspace.editor.EditorPanel.SolveAdmission;
import org.assemblyengine.studio.workspace.review.SolveReviews.AcceptanceFacts;
import org.assemblyengine.studio.workspace.review.SolveReviews.Admission;
import org.junit.jupiter.api.Test;

class SolveReviewsTest {
  @Test
  void aCancelledPressCannotClaimAnEquivalentLaterPress() {
    var reviews = new SolveReviews();
    var review = single();
    reviews.show(review);
    var ready = new AcceptanceFacts(7, null, true, SolveAdmission.READY);
    var checking = new AcceptanceFacts(7, null, true, SolveAdmission.BUSY);

    assertEquals(Admission.READY, reviews.admission(review, ready));
    assertEquals(Admission.WAIT_FOR_EDITOR, reviews.admission(review, checking));
    var cancelled = reviews.defer(review, 7);
    assertEquals(Admission.WAIT_FOR_EDITOR, reviews.resume(cancelled, checking));
    assertSame(cancelled, reviews.cancelDeferred());
    var waiting = reviews.defer(review, 7);

    assertSame(waiting, reviews.defer(review, 7));
    assertEquals(cancelled, waiting);
    assertEquals(Admission.ALREADY_QUEUED, reviews.admission(review, ready));
    assertEquals(Admission.REPLACED_PRESS, reviews.resume(cancelled, ready));
    assertEquals(Admission.READY, reviews.resume(waiting, ready));
    assertEquals(Admission.REPLACED_PRESS, reviews.resume(waiting, ready));
  }

  @Test
  void aClosedEditorRefusesBothImmediateAndQueuedAcceptance() {
    var reviews = new SolveReviews();
    var review = single();
    reviews.show(review);
    var closed = new AcceptanceFacts(7, null, true, SolveAdmission.CLOSED);

    assertEquals(Admission.EDITOR_CLOSED, reviews.admission(review, closed));
    var waiting = reviews.defer(review, 7);
    assertEquals(Admission.EDITOR_CLOSED, reviews.resume(waiting, closed));
    assertFalse(reviews.deferred());
  }

  @Test
  void aDeferredPressDoesNotFollowAReplacementReviewOrJob() {
    var reviews = new SolveReviews();
    var current = single();
    reviews.show(current);

    var waiting = reviews.defer(current, 7);
    assertEquals(
        Admission.REPLACED_REVIEW,
        reviews.resume(waiting, new AcceptanceFacts(7, null, false, SolveAdmission.READY)));
    assertFalse(reviews.canCommit(current, owner -> false));

    var nextPress = reviews.defer(current, 7);
    var replacement = single();
    assertEquals(current, replacement);
    reviews.show(replacement);
    var ready = new AcceptanceFacts(7, null, true, SolveAdmission.READY);
    assertEquals(Admission.REPLACED_REVIEW, reviews.resume(nextPress, ready));
    assertEquals(Admission.READY, reviews.admission(replacement, ready));
    assertFalse(reviews.canCommit(current, owner -> true));
    reviews.requireRerun(current);
    assertTrue(reviews.canCommit(replacement, owner -> true));
  }

  @Test
  void bothPathsCheckTheDocumentVersionAndTheQueuedPressAlsoChecksItsEditGeneration() {
    var reviews = new SolveReviews();
    var review = single();
    reviews.show(review);

    var opened = new AcceptanceFacts(7, 1L, true, SolveAdmission.READY);
    assertEquals(Admission.STALE_DESIGN, reviews.admission(review, opened));
    assertEquals(Admission.STALE_DESIGN, reviews.resume(reviews.defer(review, 7), opened));

    var edited = new AcceptanceFacts(8, null, true, SolveAdmission.READY);
    assertEquals(Admission.STALE_DESIGN, reviews.resume(reviews.defer(review, 7), edited));
  }

  @Test
  void onlyAnOwnedWorldSurveyMayResumeAfterAnUnrelatedEdit() {
    var reviews = new SolveReviews();
    var job = "a".repeat(64);
    var guard = new WorkspaceEdit.SurveyGuard(job, "sha256:" + "b".repeat(64));
    var result =
        new JobClient.Result(
            job,
            JobClient.Outcome.DONE,
            List.of(),
            new JobClient.Report("Surveyed", List.of()),
            Optional.of(new WorkspaceEdit(List.of(guard))),
            Optional.empty());
    var offer =
        new SolverOffer(
            job, null, null, List.of(), List.of(), List.of(), List.of(), null, null, null, null,
            null);
    var world =
        new SolveReviews.Single(
            new SolverOffer.Request(job, "component", null, result, "sample"),
            offer,
            null,
            List.of(),
            List.of());
    reviews.show(world);
    var waiting = reviews.defer(world, 7);
    reviews.heardDesignChange(10);
    var edited = new AcceptanceFacts(8, null, true, SolveAdmission.READY);
    assertEquals(Admission.READY, reviews.resume(waiting, edited));
    assertTrue(reviews.canCommit(world, owner -> true));
    assertEquals(
        Admission.REPLACED_REVIEW,
        reviews.resume(
            reviews.defer(world, 7), new AcceptanceFacts(8, null, false, SolveAdmission.READY)));
    var site =
        new SolveReviews.Single(
            new SolverOffer.Request(job, "component", null, null, "sample"),
            offer,
            null,
            List.of(),
            List.of());
    reviews.show(site);
    assertEquals(Admission.STALE_DESIGN, reviews.resume(reviews.defer(site, 7), edited));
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
        reviews.batchBlock(8, file -> true, () -> SolveAdmission.BUSY));
    assertEquals(
        new SolveReviews.Block.Unsaved(Path.of("ramp.ae")),
        reviews.batchBlock(7, Path.of("ramp.ae")::equals, () -> SolveAdmission.BUSY));
    assertEquals(
        new SolveReviews.Block.EditorUnavailable(SolveAdmission.BUSY),
        reviews.batchBlock(7, file -> false, () -> SolveAdmission.BUSY));
    assertNull(reviews.batchBlock(7, file -> false, () -> SolveAdmission.READY));

    assertFalse(reviews.designFileChanged(19));
    assertTrue(reviews.canCommit(review, owner -> false));
    assertTrue(reviews.designFileChanged(20));
    assertFalse(reviews.canCommit(review, owner -> false));
    assertEquals(
        SolveReviews.Block.OutOfDate.INSTANCE,
        reviews.batchBlock(7, file -> false, () -> SolveAdmission.READY));
  }

  @Test
  void cancellationAfterPreparationRetiresTheWholeSet() {
    var member = member("bridge");
    var finished = new StaleSolveEvents.ReviewSet(List.of(member.job()));
    var prepared = new SolveResults.PreparedSet(finished, List.of(member), 20);
    var run = new SolveResults.Run(new StaleSolve(), 7);

    assertEquals(prepared, prepared.afterCancellation(run));
    run.command().cancel();
    var cancelled = prepared.afterCancellation(run);
    assertEquals(List.of(), cancelled.members());
    assertEquals(
        new StaleSolveEvents.Cancelled(finished.jobs(), true),
        assertInstanceOf(StaleSolveEvents.Cancelled.class, cancelled.outcome()));
  }

  private static SolveReviews.Single single() {
    return new SolveReviews.Single(request("bridge"), offer("bridge"), null, List.of(), List.of());
  }

  private static SolveReviews.Member member(String name) {
    return new SolveReviews.Member(
        new StaleSolveEvents.Job(name, "component", "solver", name, Optional.empty()),
        request(name),
        offer(name),
        List.of(),
        List.of(),
        null);
  }

  private static SolverOffer.Request request(String name) {
    return new SolverOffer.Request(name, "component", null, null);
  }

  private static SolverOffer offer(String name) {
    return new SolverOffer(
        name,
        null,
        null,
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        Path.of(name + ".ae"),
        null,
        null,
        null,
        null);
  }
}
