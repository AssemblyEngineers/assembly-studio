package org.assemblyengine.studio.workspace.review;

import java.util.ArrayList;
import java.util.Locale;
import java.util.Objects;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics.Interaction;
import org.assemblyengine.studio.proposal.SolverAcceptance;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.editor.DesignDocuments;
import org.assemblyengine.studio.workspace.run.JobReport;
import org.jspecify.annotations.Nullable;

/// Solve everything out of date: the running `ae solve --stale` and the review set it opens.
///
/// The run's answer comes back on the event thread through the Review lane; Cancel solve, or the
/// window closing, stops the command, and a cancelled run opens nothing. Once a set is open, a
/// design edit makes it out of date at once, so Review offers to solve again.
final class StaleSolveRun {
  private static final String SHOW_STOP = "solve.show-in-view";

  private final SolveResults results;
  private final SolveReviews solves;
  private final DesignDocuments editor;
  private final StatusBar status;
  private final ReviewSteps steps;
  private final ReviewPane pane;
  private final ReviewScene scene;
  private final SolvePresentation solveView;
  private final OpenReview review;
  private final ReviewReturn tabs;
  private final RunStopOutline stopOutline;

  /// @param tabs brings Review forward once a set opens
  /// @param stopOutline shows the cells a run stopped at in the view
  StaleSolveRun(
      SolveResults results,
      SolveReviews solves,
      DesignDocuments editor,
      StatusBar status,
      ReviewSteps steps,
      ReviewPane pane,
      ReviewScene scene,
      SolvePresentation solveView,
      OpenReview review,
      ReviewReturn tabs,
      RunStopOutline stopOutline) {
    this.results = results;
    this.solves = solves;
    this.editor = editor;
    this.status = status;
    this.steps = steps;
    this.pane = pane;
    this.scene = scene;
    this.solveView = solveView;
    this.review = review;
    this.tabs = tabs;
    this.stopOutline = stopOutline;
  }

  /// Runs `ae solve --stale` and opens its review set, once Review's commands have said it may
  /// start. A set that can no longer be accepted is replaced; nothing is written until Accept.
  ///
  /// The run's progress is reported off the event thread, while the worker runs the command. It
  /// reads whether the window closed without waiting for the event thread, so a late report may
  /// still reach the status bar of a window that is closing.
  void start(@Nullable Invocation invocation) {
    if (solves.batch() != null) {
      solves.clear();
      review.end();
    }
    stopOutline.remove();
    var run = results.startRun(editor.designEditGeneration());
    solveView.clearAccepted();
    status.message("Checking what is out of date.");
    steps.background(
        () ->
            results.prepareSet(
                // The command is refused until the site's proposal is open.
                Objects.requireNonNull(review.proposal()),
                run,
                invocation,
                progress -> {
                  if (!review.closed() && results.running() == run)
                    status.message(progressText(progress));
                }),
        prepared -> {
          if (results.finishRun(run)) show(prepared.afterCancellation(run), run);
        },
        problem -> {
          if (!results.finishRun(run)) return;
          steps.problem(
              SolverAcceptance.unsupportedMessage(problem)
                  .orElse("Studio couldn’t open these solves. No files changed. Solve again."),
              problem,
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
    if (!review.closed()) status.message("Cancelling the solve.");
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
      case StaleSolveEvents.Cancelled cancelled ->
          status.message(cancelledText(cancelled, results.store()));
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
    var batch =
        new SolveReviews.Batch(prepared.members(), run.designGeneration(), prepared.started());
    solves.show(batch, () -> putOnScreen(prepared, set), this::takeDownUnshown);
  }

  private void takeDownUnshown() {
    review.end();
    status.message(SolveReviews.UNSHOWN);
    review.changed();
  }

  private void putOnScreen(SolveResults.PreparedSet prepared, StaleSolveEvents.ReviewSet set) {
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
              member.files(),
              member.designs()));
    pane.showStoreSet(entries, set.deferred());
    solveView.showProposed(
        prepared.members().stream().flatMap(member -> member.designs().stream()).toList());
    tabs.showReview(true);
    status.message(
        set.jobs().size() == 1
            ? "1 solve is ready for review."
            : set.jobs().size() + " solves are ready for review. Accept or reject them together.");
    noteChanged();
  }

  /// A cancelled run offers nothing. The engine could not tidy up, so the folders of the jobs it
  /// started stay, and the builder is told where.
  static String cancelledText(StaleSolveEvents.Cancelled cancelled) {
    return cancelledText(cancelled, ".ae");
  }

  private static String cancelledText(StaleSolveEvents.Cancelled cancelled, String store) {
    if (cancelled.jobs().isEmpty()) return "Solve cancelled. No files changed.";
    var elements = cancelled.jobs().stream().map(StaleSolveEvents.Job::element).toList();
    return "Solve cancelled. No files changed. The "
        + (cancelled.finished() ? "finished " : "unfinished ")
        + (elements.size() == 1 ? "solve of " : "solves of ")
        + String.join(", ", elements)
        + (elements.size() == 1 ? " stays" : " stay")
        + " in "
        + store
        + "/jobs.";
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
      for (var stop : report.stops()) details.append(JobReport.stopDetail(stop)).append('\n');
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
    var stop =
        ended.flatMap(job -> job.result().orElseThrow().report().stops().stream().findFirst());
    if (stop.isEmpty()) {
      steps.problem(headline, details.toString(), null, null, null);
      return;
    }
    var box = stop.get().box();
    steps.problem(
        headline + JobReport.stopPlace(headline, stop.get()),
        details.toString(),
        Actions.get(SHOW_STOP).name(),
        SHOW_STOP,
        () -> stopOutline.show(box));
  }

  /// Rejects the whole set, saying `outcome`.
  void decline(String outcome) {
    solves.clear();
    review.end();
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

  /// The window closed, which [OpenReview#close] has already recorded: the run's command stops and
  /// its answer opens nothing.
  void close() {
    stopOutline.remove();
    cancel();
  }
}
