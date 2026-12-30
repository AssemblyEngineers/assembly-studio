package org.assemblyengine.studio.workspace.review;

import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.review.ProposalWork.EditorApproval;
import org.assemblyengine.studio.workspace.review.ProposalWork.EditorCommit;
import org.assemblyengine.studio.workspace.review.ProposalWork.PreparedKeep;
import org.jspecify.annotations.Nullable;

/// The one lane Review's disk work runs in, one step at a time, and what the window is told of it.
///
/// It owns the proposal worker, the decision a step is carrying out (so another press can say what
/// it waits for), whether the editor is changing files for Review, and the status bar's slot for a
/// step that failed. Only the lane names or clears the decision in flight. A step's continuation
/// runs on the event thread; after it, even when it throws, the commands are refreshed and a job
/// result that waited for Review is offered, unless the window closed meanwhile.
final class ReviewSteps implements AutoCloseable {
  /// The status bar's key for a Review step that failed.
  static final String PROBLEM = "review-problem";

  static final String WAIT = "Wait for the current proposal step to finish.";

  private final ProposalWork work = new ProposalWork(SwingUtilities::invokeLater);
  private final StatusBar status;
  private final Component dialogParent;
  private final ProposalWork.Reservation siteWrite;
  private final Executor reviewWrite;
  private final Supplier<Path> site;
  private final BooleanSupplier closed;
  private final Runnable started;
  private final Runnable settled;
  private @Nullable DecisionSubject inFlight;
  private boolean changingFiles;

  /// @param siteWrite reserves the site's files from the editor before a checkpoint step writes
  /// @param reviewWrite runs a Keep's final check at the front of the editor's file queue
  /// @param started runs on the event thread as a step starts
  /// @param settled runs on the event thread after a step's continuation, in its `finally`
  /// @param site the root of the site, which a file that cannot be read is named within
  ReviewSteps(
      StatusBar status,
      Component dialogParent,
      ProposalWork.Reservation siteWrite,
      Executor reviewWrite,
      BooleanSupplier closed,
      Runnable started,
      Runnable settled,
      Supplier<Path> site) {
    this.status = status;
    this.dialogParent = dialogParent;
    this.siteWrite = siteWrite;
    this.reviewWrite = reviewWrite;
    this.closed = closed;
    this.started = started;
    this.settled = settled;
    this.site = site;
  }

  /// Whether a step is running or the editor is changing files for Review.
  boolean busy() {
    return work.busy() || changingFiles;
  }

  /// What a command waits for while the lane is busy, or null when it is free.
  @Nullable String waitReason() {
    if (work.busy() && inFlight != null) return inFlight.waitReason();
    return busy() ? WAIT : null;
  }

  /// A checkpoint can be in flight before the editor starts writing or after it has reloaded.
  boolean changingFiles() {
    return changingFiles;
  }

  void beginFileChange() {
    changingFiles = true;
  }

  void endFileChange() {
    changingFiles = false;
  }

  /// Runs `operation` on the worker, then `done` on the event thread with what it gave. A failure
  /// is said on the status bar.
  <T> void background(ProposalWork.Operation<T> operation, Consumer<T> done) {
    background(operation, done, this::failed);
  }

  /// [#background], after the editor has handed over the site's files.
  <T> void checkpointStep(ProposalWork.Operation<T> operation, Consumer<T> done) {
    checkpointStep(operation, done, this::failed);
  }

  /// Runs `operation` on the worker, then `done` on the event thread with what it gave, or `failed`
  /// with why it could not.
  <T> void background(
      ProposalWork.Operation<T> operation, Consumer<T> done, Consumer<Throwable> failed) {
    run(operation, null, null, done, failed);
  }

  /// [#background], after the editor has handed over the site's files.
  <T extends @Nullable Object> void checkpointStep(
      ProposalWork.Operation<T> operation, Consumer<T> done, Consumer<Throwable> failed) {
    run(operation, siteWrite, null, done, failed);
  }

  /// [#checkpointStep] carrying out `subject`, which another press waits for by name.
  <T> void checkpointStep(
      @Nullable DecisionSubject subject,
      ProposalWork.Operation<T> operation,
      Consumer<T> done,
      Consumer<Throwable> failed) {
    run(operation, siteWrite, subject, done, failed);
  }

  private <T> void run(
      ProposalWork.Operation<T> operation,
      ProposalWork.@Nullable Reservation write,
      @Nullable DecisionSubject subject,
      Consumer<T> done,
      Consumer<Throwable> failed) {
    if (subject != null) inFlight = subject;
    status.clearProblem(PROBLEM);
    work.step(operation, write, started, result(done, failed));
  }

  /// A Keep whose final check runs at the front of the editor's file queue, after every save the
  /// builder started before pressing.
  <T extends @Nullable Object> void editorWrite(
      DecisionSubject subject,
      ProposalWork.Operation<PreparedKeep<T>> prepare,
      EditorApproval approval,
      Consumer<EditorCommit<T>> done,
      Consumer<Throwable> failed) {
    inFlight = subject;
    status.clearProblem(PROBLEM);
    work.prepareEditorWrite(prepare, approval, reviewWrite, started, result(done, failed));
  }

  /// A step of an agent turn, or of opening the proposal, whose answer the caller handles whole.
  <T> void siteStep(
      ProposalWork.Operation<T> operation,
      Runnable begun,
      BiConsumer<T, @Nullable Throwable> completed) {
    work.step(operation, siteWrite, begun, completed);
  }

  /// An agent turn's checkpoint, prepared on the worker and written once the editor admits it.
  <T> void siteWrite(
      ProposalWork.Operation<ProposalWork.Operation<T>> prepare,
      Runnable begun,
      BiConsumer<T, @Nullable Throwable> completed) {
    work.prepareWrite(prepare, siteWrite, begun, completed);
  }

  /// Reads the review again; a read that finds invalidations writes them under the site's files.
  <T> void refresh(
      ProposalWork.Operation<T> read,
      Function<T, Optional<ProposalWork.Operation<T>>> write,
      BiConsumer<T, @Nullable Throwable> completed) {
    work.refresh(
        read,
        write,
        siteWrite,
        (value, problem) -> completed.accept(value, problem == null ? null : explained(problem)));
  }

  /// A refresh still on its way describes a review that is no longer shown.
  void retireRefresh() {
    work.retireRefresh();
  }

  private <T> BiConsumer<T, @Nullable Throwable> result(
      Consumer<T> done, Consumer<Throwable> failed) {
    return (value, problem) -> {
      inFlight = null;
      if (closed.getAsBoolean()) return;
      try {
        if (problem != null) failed.accept(explained(problem));
        else done.accept(value);
      } finally {
        if (!closed.getAsBoolean()) settled.run();
      }
    };
  }

  private Throwable explained(Throwable problem) {
    return UnreadableFiles.explain(problem, site.get());
  }

  /// Says on the status bar that a Review action could not finish.
  void failed(Throwable failure) {
    problem("Studio couldn’t finish this Review action.", failure, null, null, null);
  }

  void problem(
      String headline,
      @Nullable String detail,
      @Nullable String label,
      @Nullable String actionId,
      @Nullable Runnable action) {
    problem(headline, null, detail, label, actionId, action);
  }

  void problem(
      String headline,
      Throwable failure,
      @Nullable String label,
      @Nullable String actionId,
      @Nullable Runnable action) {
    problem(headline, null, failure, label, actionId, action);
  }

  void problem(
      String headline,
      @Nullable String guidance,
      Throwable failure,
      @Nullable String label,
      @Nullable String actionId,
      @Nullable Runnable action) {
    var said = NewerWorld.words(failure, headline, guidance);
    problem(said, failure.toString(), label, actionId, action);
  }

  void problem(
      String headline,
      @Nullable String guidance,
      @Nullable String detail,
      @Nullable String label,
      @Nullable String actionId,
      @Nullable Runnable action) {
    problem(NewerWorld.words(headline, guidance), detail, label, actionId, action);
  }

  /// Shows a problem in the status bar whose Details open a dialog, with one next action when
  /// `action` is given and trying again can help.
  void problem(
      NewerWorld.Words said,
      @Nullable String detail,
      @Nullable String label,
      @Nullable String actionId,
      @Nullable Runnable action) {
    status.message(null);
    // What cannot be read and what to do about it belong in the message, not only under Details.
    var unreadable =
        said.again()
            && detail != null
            && UnreadableFiles.says(detail)
            && !said.headline().contains(detail);
    var step = said.again() ? action : null;
    status.problem(
        PROBLEM,
        unreadable ? said.headline() + " " + detail : said.line(),
        "status.details",
        "Details",
        () -> {
          if (GraphicsEnvironment.isHeadless()) return;
          var dialog =
              new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY);
          dialog.heading(said.headline());
          if (said.reason() != null) dialog.intro(said.reason());
          dialog.body(
              ProblemDetails.disclosure(
                  "reviewProblemDetails", Objects.requireNonNullElse(detail, "")));
          if (step != null) {
            // Every caller that gives a next action names it.
            var next = dialog.primary(Objects.requireNonNull(label));
            next.setActionCommand(actionId);
            next.addActionListener(event -> {
              dialog.dismiss();
              SwingUtilities.invokeLater(step);
            });
          }
          dialog.showModal(SwingUtilities.getWindowAncestor(dialogParent), "Review");
        });
  }

  void clearProblem() {
    status.clearProblem(PROBLEM);
  }

  /// Holds the worker until `release` completes.
  void holdWorkerForTest(CompletableFuture<Void> release) {
    work.enqueueForTest(release::join);
  }

  void afterWorkerForTest(Runnable task) {
    work.enqueueForTest(task);
  }

  void afterKeepCommitForTest(Runnable task) {
    work.afterEditorCommitForTest(task);
  }

  @Override
  public void close() {
    work.close();
  }
}
