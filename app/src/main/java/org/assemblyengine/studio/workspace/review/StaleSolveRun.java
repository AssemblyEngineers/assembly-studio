package org.assemblyengine.studio.workspace.review;

import java.util.ArrayList;
import java.util.Locale;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics.Interaction;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.editor.EditorPanel;

/// Solve everything out of date: the running `ae solve --stale` and the review set it opens.
///
/// The run's answer comes back on the event thread through the Review lane; Cancel solve, or the
/// window closing, stops the command, and a cancelled run opens nothing. Once a set is open, a
/// design edit makes it out of date at once, so Review offers to solve again.
final class StaleSolveRun {
  /// What of Review the run reads and changes.
  interface Review {
    /// Why the run cannot start now, or null when it can.
    String reason(boolean engineReady);

    /// A solve started, so an earlier accepted solve's notice ends.
    void solveStarted();

    /// Closes the open review, which shows a set the new run replaces.
    void closeOpenSet();

    /// Brings Review forward with keyboard focus.
    void opened();

    /// Brings Review's commands up to date with the set.
    void refreshActions();

    /// The proposal the set's files are checked against.
    Proposal proposal();

    /// Tells the window that what the commands can do may have changed.
    void changed();
  }

  private final SolveResults results;
  private final SolveReviews solves;
  private final EditorPanel editor;
  private final StatusBar status;
  private final ReviewSteps steps;
  private final ReviewPane pane;
  private final ReviewScene scene;
  private final Review review;
  private boolean closed;

  StaleSolveRun(
      SolveResults results,
      SolveReviews solves,
      EditorPanel editor,
      StatusBar status,
      ReviewSteps steps,
      ReviewPane pane,
      ReviewScene scene,
      Review review) {
    this.results = results;
    this.solves = solves;
    this.editor = editor;
    this.status = status;
    this.steps = steps;
    this.pane = pane;
    this.scene = scene;
    this.review = review;
  }

  /// Runs `ae solve --stale` and opens its review set. A set that can no longer be accepted is
  /// replaced; nothing is written until Accept.
  void start(Invocation invocation) {
    var why = review.reason(invocation != null);
    if (why != null) {
      status.message(why);
      return;
    }
    if (solves.batch() != null) {
      solves.clear();
      review.closeOpenSet();
    }
    var run = results.startRun(editor.designEditGeneration(), System.nanoTime());
    review.solveStarted();
    status.message("Checking what is out of date.");
    steps.background(
        () ->
            results.prepareSet(
                review.proposal(),
                run,
                invocation,
                progress -> {
                  if (!closed && results.running() == run) status.message(progressText(progress));
                }),
        prepared -> {
          if (results.finishRun(run)) show(prepared.afterCancellation(run), run);
        },
        problem -> {
          if (!results.finishRun(run)) return;
          steps.problem(
              "Studio couldn’t open these solves. No files changed. Solve again.",
              problem.toString(),
              null,
              null,
              null);
        });
  }

  /// Whether a solve of everything out of date is running, which Cancel solve stops.
  boolean running() {
    return results.running() != null;
  }

  /// Stops a running solve of everything out of date, from Cancel solve or when the workspace
  /// closes. The run then ends as [StaleSolveEvents.Cancelled] and offers nothing.
  void cancel() {
    var run = results.running();
    if (run == null) return;
    if (!closed) status.message("Cancelling the solve.");
    run.command().cancel();
  }

  /// Where the run is, from its events. The run does not say how many elements it will solve before
  /// it ends, so only the element and its place so far are given.
  static String progressText(StaleSolveEvents.Progress progress) {
    var text = "Solving " + progress.element() + " (element " + progress.job() + ")";
    if (progress.done() >= 0 && progress.total() > 0)
      return text + ". " + progress.done() + " of " + progress.total() + " done.";
    return text + ".";
  }

  private void show(SolveResults.PreparedSet prepared, SolveResults.Run run) {
    switch (prepared.outcome()) {
      case StaleSolveEvents.ReviewSet set when set.jobs().isEmpty() ->
          status.message("Nothing is out of date. No files changed.");
      case StaleSolveEvents.ReviewSet set -> showSet(prepared, run, set);
      case StaleSolveEvents.Refused refused -> showRefused(refused);
      case StaleSolveEvents.Cancelled cancelled -> status.message(cancelledText(cancelled));
      case StaleSolveEvents.Failed failed ->
          steps.problem(
              "The solve failed. No proposal is open for review.",
              failed.message(),
              null,
              null,
              null);
      case StaleSolveEvents.Invalid invalid ->
          steps.problem(
              "Studio couldn’t read the engine’s solve output. No proposal is open for review.",
              invalid.reason(),
              null,
              null,
              null);
    }
    review.changed();
  }

  private void showSet(
      SolveResults.PreparedSet prepared, SolveResults.Run run, StaleSolveEvents.ReviewSet set) {
    StudioDiagnostics.interaction(Interaction.SOLVE_REVIEW);
    solves.show(new SolveReviews.Batch(prepared.members(), run.designGeneration(), run.started()));
    scene.clear();
    steps.retireRefresh();
    var entries = new ArrayList<ReviewPane.SetEntry>();
    for (var member : prepared.members())
      entries.add(
          new ReviewPane.SetEntry(
              member.job().element(),
              new ReviewPane.Source(member.job().element(), member.job().component()),
              member.report(),
              member.offer().store(),
              member.files()));
    pane.showStoreSet(entries);
    review.opened();
    status.message(
        set.jobs().size() == 1
            ? "1 solve is ready for review."
            : set.jobs().size() + " solves are ready for review. Accept or reject them together.");
    noteChanged();
  }

  /// A cancelled run offers nothing. The engine could not tidy up, so the folders of the jobs it
  /// started stay, and the builder is told where.
  static String cancelledText(StaleSolveEvents.Cancelled cancelled) {
    if (cancelled.jobs().isEmpty()) return "Solve cancelled. No files changed.";
    var elements = cancelled.jobs().stream().map(StaleSolveEvents.Job::element).toList();
    return "Solve cancelled. No files changed. The "
        + (cancelled.finished() ? "finished " : "unfinished ")
        + (elements.size() == 1 ? "solve of " : "solves of ")
        + String.join(", ", elements)
        + (elements.size() == 1 ? " stays" : " stay")
        + " in .ae/jobs.";
  }

  /// A run that ended without a review set offers nothing to accept, not even the jobs that were
  /// done before the one that stopped.
  private void showRefused(StaleSolveEvents.Refused refused) {
    var details = new StringBuilder();
    for (var finding : refused.findings())
      details
          .append(finding.code())
          .append(' ')
          .append(finding.cause())
          .append(": ")
          .append(finding.message())
          .append('\n');
    var ended = refused.ended();
    if (ended.isPresent()) {
      var report = ended.get().result().orElseThrow().report();
      details.append('\n').append(report.summary()).append('\n');
      for (var stop : report.stops()) details.append(stop.reason()).append('\n');
    }
    String headline;
    if (!refused.cycles().isEmpty()) {
      headline =
          "Nothing was solved. These elements read each other’s results in a loop, so none can be"
              + " solved first: "
              + String.join("; ", refused.cycles().stream().map(f -> f.name()).toList())
              + ".";
    } else if (ended.isPresent()) {
      headline =
          "Nothing was solved for review. "
              + ended.get().element()
              + " "
              + ended.get().result().orElseThrow().outcome().name().toLowerCase(Locale.ROOT)
              + ", so no solve is offered.";
    } else {
      headline = "Nothing was solved. " + refused.findings().getFirst().message();
    }
    steps.problem(headline, details.toString(), null, null, null);
  }

  /// Rejects the whole set, saying `outcome`.
  void decline(String outcome) {
    solves.clear();
    review.closeOpenSet();
    status.message(outcome);
    review.changed();
  }

  /// A design edit after the run means the set no longer matches the design, so Review says so at
  /// once and offers to solve again, as a single solve's Review does.
  void noteChanged() {
    var set = solves.batch();
    if (set == null || steps.changingFiles()) return;
    if (!solves.outOfDate(set, editor.designEditGeneration())) return;
    solves.requireRerun(set);
    pane.solveOutOfDate(ProposalController.SET_CHANGED);
    review.refreshActions();
    review.changed();
  }

  /// Whether Close stopped the run's command, for a test.
  boolean cancelledForTest() {
    var run = results.running();
    return run != null && run.command().cancelled();
  }

  /// The window closed: the run's command stops and its answer opens nothing.
  void close() {
    closed = true;
    cancel();
  }
}
