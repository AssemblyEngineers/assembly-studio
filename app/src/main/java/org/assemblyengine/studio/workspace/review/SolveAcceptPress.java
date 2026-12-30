package org.assemblyengine.studio.workspace.review;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.SolverAcceptance;
import org.assemblyengine.studio.proposal.SolverOffer;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.editor.DesignHistory;
import org.assemblyengine.studio.workspace.editor.EditorPanel.SolveAdmission;
import org.assemblyengine.studio.workspace.editor.SolveEditing;
import org.jspecify.annotations.Nullable;

/// Accept on an open solve, or on a review set: whether the editor can take it now, the press that
/// waits for the editor when it cannot, the acceptance the editor writes, and what Review shows of
/// its answer.
///
/// Presses, waits and answers run on the event thread. The acceptance itself writes on the editor's
/// file thread, which is where the [SolverAcceptance.Host] built here is called: it reads open
/// buffers through the editor and writes checkpoints through the proposal it captured. The answer
/// comes back on the event thread with the editor still reserved, and does nothing once the window
/// has closed.
final class SolveAcceptPress {
  private final SolveReviews solves;
  private final SolveResults results;
  private final SolveEditing editor;
  private final SolvePresentation solveView;
  private final ProposalHistory history;
  private final OpenReview open;
  private final ReviewReturn decisions;
  private final ReviewSteps steps;
  private final StatusBar status;
  private final ReviewPane pane;
  private final JobPreviews previews;

  /// @param decisions holds Review's decision while the acceptance runs
  SolveAcceptPress(
      SolveReviews solves,
      SolveResults results,
      SolveEditing editor,
      SolvePresentation solveView,
      ProposalHistory history,
      OpenReview open,
      ReviewReturn decisions,
      ReviewSteps steps,
      StatusBar status,
      ReviewPane pane,
      JobPreviews previews) {
    this.solves = solves;
    this.results = results;
    this.editor = editor;
    this.solveView = solveView;
    this.history = history;
    this.open = open;
    this.decisions = decisions;
    this.steps = steps;
    this.status = status;
    this.pane = pane;
    this.previews = previews;
  }

  /// Turns a refused Accept on the open solve into a wait for the editor, when only the editor's
  /// check stands in the way. Whether Review's other commands allow Accept is asked first.
  boolean defer() {
    // The dispatcher has already refused this press. Its message is for display; only the live
    // admission of a single solve can turn the press into a wait.
    var review = solves.single();
    if (review == null) return false;
    var facts = facts(review);
    return switch (solves.admission(review, facts)) {
      case WAIT_FOR_EDITOR -> {
        queue(review, facts.designGeneration());
        yield true;
      }
      case ALREADY_QUEUED -> true;
      default -> false;
    };
  }

  /// Why Accept on the open solve cannot run now, or null when it can.
  @Nullable String reason(SolveReviews.Single review) {
    return singleAcceptReason(review, solves.admission(review, facts(review)));
  }

  private SolveReviews.AcceptanceFacts facts(SolveReviews.Single review) {
    return new SolveReviews.AcceptanceFacts(
        editor.designEditGeneration(),
        review.survey()
            ? null
            : editor.openVersion(Objects.requireNonNull(review.offer().design())),
        results.owns(review),
        editor.solveAdmission());
  }

  private static @Nullable String singleAcceptReason(
      SolveReviews.Single review, SolveReviews.Admission admission) {
    return switch (admission) {
      case READY -> null;
      case WAIT_FOR_EDITOR, ALREADY_QUEUED -> SolveAdmission.BUSY.reason();
      case EDITOR_CLOSED -> SolveAdmission.CLOSED.reason();
      case STALE_DESIGN -> ProposalController.designChanged(review);
      case STALE_REVIEW, REPLACED_PRESS, REPLACED_REVIEW -> ProposalController.unavailable(review);
    };
  }

  /// Accept on the open solve: it runs now, waits for the editor, or says why it cannot.
  void press(SolveReviews.Single review) {
    var facts = facts(review);
    var admission = solves.admission(review, facts);
    switch (admission) {
      case READY -> {
        decisions.beginDecision();
        accept(review, facts.designGeneration());
      }
      case ALREADY_QUEUED -> {}
      case WAIT_FOR_EDITOR -> queue(review, facts.designGeneration());
      default -> status.message(singleAcceptReason(review, admission));
    }
  }

  private void queue(SolveReviews.Single review, long designGeneration) {
    decisions.beginDecision();
    showDeferred(solves.defer(review, designGeneration));
  }

  private void showDeferred(SolveReviews.Deferred waiting) {
    clearMessages();
    solveView.waiting(waiting);
    open.refreshActions();
    open.changed();
    // The check might have finished between the original refusal and queuing the press.
    SwingUtilities.invokeLater(() -> resume(waiting));
  }

  /// The editor's file operations changed, so a press waiting for the editor may run now.
  void resumeWaiting() {
    var waiting = solves.pending();
    if (waiting != null && editor.solveAdmission() != SolveAdmission.BUSY)
      SwingUtilities.invokeLater(() -> resume(waiting));
  }

  private void resume(SolveReviews.Deferred waiting) {
    if (open.closed()) return;
    var review = waiting.review();
    switch (solves.resume(waiting, facts(review))) {
      case READY -> accept(review, waiting.designGeneration());
      case WAIT_FOR_EDITOR, ALREADY_QUEUED, REPLACED_PRESS -> {}
      case EDITOR_CLOSED -> showAdmissionRefusal(review, SolveAdmission.CLOSED);
      case REPLACED_REVIEW ->
          refuseDeferred(
              review,
              "This "
                  + review.origin().kind()
                  + " was replaced or disconnected. "
                  + review.origin().again());
      case STALE_DESIGN ->
          refuseDeferred(
              review,
              "This proposal is out of date: the design changed. " + review.origin().again());
      case STALE_REVIEW -> refuseDeferred(review, ProposalController.unavailable(review));
    }
  }

  private void refuseDeferred(SolveReviews.Single review, String problem) {
    decisions.endDecision();
    solveView.endProgress(review);
    solves.requireRerun(review);
    previews.revokeData(review.offer().job(), review.origin(), "discarded");
    if (open.closed() || solves.single() != review) return;
    status.problem(ReviewSteps.PROBLEM, problem, null, null, null);
    open.refreshActions();
    open.changed();
  }

  private void clearMessages() {
    steps.clearProblem();
    status.message(null);
  }

  /// Hands `review` to the editor to accept, once Review's decision has begun.
  void accept(SolveReviews.Offer review, long designGeneration) {
    steps.beginFileChange();
    clearMessages();
    solveView.saving(review);
    if (open.closed()) return;
    var admission =
        editor.acceptSolvers(
            review.requests(),
            host(review),
            (accepted, problem) -> {
              if (open.closed()) return;
              // An acceptance with no problem has its offers.
              if (problem == null) publish(review, Objects.requireNonNull(accepted));
              else showRefusal(review, problem);
            });
    if (admission != SolveAdmission.READY) {
      // Saving progress can publish UI changes before the editor takes its reservation.
      if (review instanceof SolveReviews.Single single && admission == SolveAdmission.BUSY) {
        steps.endFileChange();
        showDeferred(solves.defer(single, designGeneration));
      } else showAdmissionRefusal(review, admission);
      return;
    }
    pane.refreshActions();
    open.changed();
  }

  private void end(SolveReviews.Offer review) {
    steps.endFileChange();
    decisions.endDecision();
    solveView.endProgress(review);
  }

  private void showAdmissionRefusal(SolveReviews.Offer review, SolveAdmission refusal) {
    end(review);
    status.message(refusal.reason());
    refreshActions(review);
  }

  private void showRefusal(SolveReviews.Offer review, WorkspaceEditApplier.Refused problem) {
    end(review);
    // A refused world survey stays open until the builder decides it. The same exact
    // result can be checked again, for instance after a conflicting file is moved away.
    if (!(review instanceof SolveReviews.Single single
        && single.survey()
        && Objects.requireNonNull(single.request().result()).surveyGuard().isPresent())) {
      solves.requireRerun(review);
      if (review instanceof SolveReviews.Single single)
        previews.revokeData(single.offer().job(), single.origin(), "discarded");
      else pane.solveOutOfDate(problem.message());
    }
    if (open.closed()) return;
    steps.problem(problem.message(), problem.details(), null, null, null);
    refreshActions(review);
  }

  private void refreshActions(SolveReviews.Offer review) {
    if (review instanceof SolveReviews.Single) pane.refreshActions();
    else open.refreshActions();
    open.changed();
  }

  private void publish(SolveReviews.Offer review, List<SolverOffer> accepted) {
    if (review instanceof SolveReviews.Batch) steps.endFileChange();
    // Accept waits for the site's proposal; when there is none, its commands say why.
    var proposal = Objects.requireNonNull(open.proposal());
    history.remember(
        proposal,
        proposal.keepAcceptedSolve(),
        accepted.stream()
            .flatMap(offer ->
                Stream.concat(
                    Stream.ofNullable(offer.design()),
                    offer.edits().stream().map(SolverOffer.DesignEdit::file)))
            .distinct()
            .toList());
    var decision = history.last();
    var single = review instanceof SolveReviews.Single solve ? solve : null;
    // Dispatch while the binding still belongs to this solve. Observe failure after publication
    // because the extension's decision callback can enter a nested event loop in between.
    var discard = single == null ? null : results.discard(single);
    if (single != null) {
      previews.decide(single.offer().job(), single.origin(), "accepted");
    }
    solves.clear();
    steps.endFileChange();
    if (open.closed()) return;
    // Closing the review clears the solve view's notice, so it runs before Solve accepted is said.
    open.end();
    if (open.closed()) return;
    solveView.accepted(
        decision,
        editor.designEditGeneration(),
        single != null && single.survey(),
        unchangedSince(accepted));
    open.refreshActions();
    open.changed();
    if (single != null)
      reportDiscardFailure(single.offer().job(), decision, Objects.requireNonNull(discard));
  }

  /// Whether the design and kit files the accept wrote are still as it left them, on disk and in
  /// their tabs. An open tab reloading one, one opened since, and the watcher seeing the write,
  /// come after the accept is said and aren't changes since it. Text another tab holds unsaved says
  /// nothing of them, and neither does text one of theirs already held. Never true when it wrote no
  /// such file.
  private BooleanSupplier unchangedSince(List<SolverOffer> accepted) {
    var written = new LinkedHashMap<Path, Written>();
    for (var offer : accepted) {
      for (var file : offer.destinations()) {
        var name = file.toString();
        if (name.endsWith(".ae") || name.endsWith(".aekit"))
          written.put(file, new Written(bytes(results.site().resolve(file)), openText(file)));
      }
    }
    return () ->
        !written.isEmpty()
            && written.entrySet().stream()
                .allMatch(file ->
                    file.getValue()
                        .stands(
                            bytes(results.site().resolve(file.getKey())), openText(file.getKey())));
  }

  private record Written(byte @Nullable [] onDisk, @Nullable String inTab) {
    /// Whether the file holds what it did, and its tab, if it has one now, holds that or what it
    /// held then.
    boolean stands(byte @Nullable [] disk, @Nullable String tab) {
      return Arrays.equals(onDisk, disk)
          && (tab == null
              || tab.equals(inTab)
              || disk != null && tab.equals(new String(disk, StandardCharsets.UTF_8)));
    }
  }

  private @Nullable String openText(Path file) {
    return editor.openDesignText(file).orElse(null);
  }

  // Null for a file that can't be read, which then counts as changed once it can.
  private static byte @Nullable [] bytes(Path file) {
    try {
      return Files.readAllBytes(file);
    } catch (IOException unreadable) {
      return null;
    }
  }

  private void reportDiscardFailure(
      String job, DesignHistory.@Nullable Step decision, CompletableFuture<Void> discard) {
    discard.whenComplete((ignored, failure) -> {
      if (failure == null) return;
      SwingUtilities.invokeLater(() -> {
        if (!open.closed()
            && !open.isOpen()
            && solveView.confirms(decision)
            && history.last() == decision
            && Objects.requireNonNull(open.proposal()).canUndoSolve())
          status.message(SolveResults.discardFailure(job, failure).strip());
      });
    });
  }

  /// The host an acceptance reports its checkpoints to, for one solve or a review set.
  private SolverAcceptance.Host host(SolveReviews.Offer review) {
    // Accept waits for the site's proposal, as above.
    var owner = Objects.requireNonNull(open.proposal());
    return new SolverAcceptance.Host() {
      public SolverAcceptance.@Nullable Buffer buffer(Path path) {
        return editor
            .editBuffer(path)
            .map(b -> new SolverAcceptance.Buffer(b.text(), b.version()))
            .orElse(null);
      }

      public Proposal worldProposal() {
        return owner;
      }

      public boolean solvedSavedFiles() {
        return review instanceof SolveReviews.Batch;
      }

      public org.assemblyengine.studio.cli.@Nullable Invocation checkInvocation() {
        return results.check(review instanceof SolveReviews.Single single && single.survey());
      }

      public java.util.Map<String, SolverAcceptance.Buffer> openBuffers() {
        return editor.solveBuffers();
      }

      public String checkpoint() throws IOException {
        return owner.checkpointBeforeSolve();
      }

      public String guardedCheckpoint() throws IOException {
        return owner.checkpointBeforeGuardedSolve();
      }

      public void guardedCommitted() throws IOException {
        owner.keepGuardedCheckpoint();
      }

      public void checkpointRolledBack(String before) throws IOException {
        owner.checkpointRolledBack(before);
      }

      public boolean current() {
        return solves.canCommit(review, results::owns);
      }

      public void checkpointAccepted(List<SolverOffer> accepted) throws IOException {
        owner.checkpointAcceptedSolve(accepted);
      }
    };
  }
}
