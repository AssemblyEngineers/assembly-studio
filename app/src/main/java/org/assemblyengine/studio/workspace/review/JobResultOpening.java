package org.assemblyengine.studio.workspace.review;

import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Messages;
import org.assemblyengine.studio.ui.StatusBar;

/// Opens a job's result in Review: one query at a time, and a result that finished while Review was
/// busy, once Review is free.
///
/// The query's answer comes back on the event thread after the worker has fetched the result; a
/// newer query, a replaced offer or a closed window retires it. A result that waits is never opened
/// unseen: [#scheduleWaiting] reads the live offer each time it runs.
final class JobResultOpening {
  static final Pattern JOB_ID = Pattern.compile("[0-9a-f]{64}");

  /// Asks which job's result to preview.
  @FunctionalInterface
  interface Choice {
    /// @param suggested the job Studio last saw progress of, or the empty string
    /// @return the job's id, or empty when the person cancelled
    Optional<String> job(String suggested);
  }

  /// What of Review the opening reads and changes.
  interface Review {
    /// Why Review cannot preview a job's result now, or null when it can.
    String unavailable();

    /// Whether a review is open.
    boolean decisionOpen();

    /// Brings Review forward with keyboard focus.
    void showOpen();

    /// Rejects the open solve, which can no longer be accepted, saying `outcome`.
    void replaceOutOfDate(String outcome);

    /// Shows a fetched result in Review.
    void show(SolveResults.PreviewResult prepared, JobPreviews.Data data);

    /// The proposal the result is checked against.
    Proposal proposal();

    /// Tells the window that what the commands can do may have changed.
    void changed();
  }

  private final SolveResults results;
  private final JobPreviews previews;
  private final SolveReviews solves;
  private final LanguageServer lsp;
  private final StatusBar status;
  private final ReviewSteps steps;
  private final Component dialogParent;
  private final Review review;
  private SolveResults.JobQuery opening;
  private boolean waitingQueued;
  private Choice choice = this::ask;
  private boolean closed;

  JobResultOpening(
      SolveResults results,
      SolveReviews solves,
      LanguageServer lsp,
      StatusBar status,
      ReviewSteps steps,
      Component dialogParent,
      Review review) {
    this.results = results;
    this.previews = results.previews();
    this.solves = solves;
    this.lsp = lsp;
    this.status = status;
    this.steps = steps;
    this.dialogParent = dialogParent;
    this.review = review;
  }

  /// Opens the review of a completed, module-owned job right away, through the same steps as
  /// Preview job result but without asking for its id. Nothing is applied until the reviewer
  /// accepts. When a review cannot open now, the result waits and opens as soon as Review is free:
  /// a module holds Solve until its result is decided, so a result must never wait unseen.
  void offer(String jobId) {
    if (!SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Job results must be offered on the event thread.");
    if (closed) return;
    if (jobId == null || !JOB_ID.matcher(jobId).matches())
      throw new IllegalArgumentException("A job’s id is 64 lowercase hexadecimal digits.");
    results.suggest(jobId);
    var why = preview(jobId);
    if (why == null) return;
    var source = previews.origin(jobId, lsp.connectionGeneration());
    String title = source == null ? "The job result" : source.source().title();
    // A solve Review can no longer accept says "Solve again", so the new result takes its place.
    var open = solves.single();
    if (open != null && (solves.needsRerun() || !results.owns(open)) && !steps.busy()) {
      review.replaceOutOfDate(title + " replaced the out-of-date solve. No files changed.");
      return;
    }
    status.message(title + " is ready and opens in Review next. " + why);
    review.changed();
  }

  /// Opens a result that finished while Review was busy, once nothing holds Review. Reads the live
  /// offer each time, so a result that was decided or replaced meanwhile is never opened.
  void scheduleWaiting() {
    if (closed || waitingQueued) return;
    waitingQueued = true;
    SwingUtilities.invokeLater(() -> {
      waitingQueued = false;
      if (closed) return;
      var waiting = previews.waiting(lsp.connectionGeneration());
      if (waiting != null) preview(waiting);
    });
  }

  /// Asks for the id of an earlier job, suggesting the latest one, and previews its result.
  void choose() {
    long connection = lsp.connectionGeneration();
    var chosen = choice.job(results.lastJob());
    if (closed || chosen.isEmpty()) return;
    if (connection != lsp.connectionGeneration()) {
      status.message("The engine connection changed. Choose a job from the current connection.");
      return;
    }
    var id = chosen.get().strip();
    if (!JOB_ID.matcher(id).matches()) {
      status.message("A job’s id is 64 lowercase hexadecimal digits.");
      return;
    }
    var refusal = preview(id);
    if (refusal != null) status.message(refusal);
  }

  /// The chooser runs a nested event loop. A module can offer the same result, or another proposal
  /// can take Review, before the builder confirms the job id.
  private String preview(String id) {
    if (opening != null
        && opening.id().equals(id)
        && results.current(opening)
        && (opening.data() == null || opening.data().pending())) return null;
    var reason = review.unavailable();
    if (reason != null) return reason;
    var open = solves.single();
    if (open != null) {
      if (!open.offer().job().equals(id) || !results.owns(open))
        return "Accept or discard the open job result first.";
      review.showOpen();
      return null;
    }
    var query = results.query(id);
    opening = query;
    steps.background(
        () -> results.prepare(review.proposal(), query),
        prepared -> {
          if (finishOpening(query)) show(prepared, query);
        },
        problem -> {
          if (finishOpening(query)) showFailure(query, problem);
        });
    return null;
  }

  private boolean finishOpening(SolveResults.JobQuery query) {
    if (opening != query) return false;
    opening = null;
    return !retired(query);
  }

  private boolean retired(SolveResults.JobQuery query) {
    if (results.current(query)) {
      // An extension can replace its offer while the engine binding stays current.
      return query.data() != null && !query.data().pending();
    }
    previews.revokeData(query.id(), query.origin(), "discarded");
    if (!closed && previews.waiting(lsp.connectionGeneration()) == null)
      status.message("This solve was replaced or disconnected. Solve again.");
    return true;
  }

  private void showFailure(SolveResults.JobQuery query, Throwable problem) {
    previews.decide(query.id(), query.origin(), "discarded");
    if (closed || opening != null || review.decisionOpen()) return;
    var shortId = query.id().substring(0, SolveResults.SHORT_JOB);
    if (problem instanceof ServeError.Unknown) {
      steps.problem(
          "The engine doesn’t have a result for job " + shortId + ".",
          problem.toString(),
          "Review job result…",
          ProposalController.PREVIEW_JOB,
          this::choose);
    } else if (query.origin() != null) {
      steps.problem(
          "Studio couldn’t open this solve result. Solve again.",
          problem.toString(),
          null,
          null,
          null);
    } else {
      steps.problem(
          "Studio couldn’t open the result for job " + shortId + ".",
          problem.toString(),
          "Review job result…",
          ProposalController.PREVIEW_JOB,
          this::choose);
    }
  }

  private void show(SolveResults.PreviewResult prepared, SolveResults.JobQuery query) {
    var fetched = prepared.fetched();
    var report = fetched.report();
    previews.received(report.job(), query.connection(), report.received());
    if (fetched.store() != null && fetched.store().changesNothing()) {
      steps.background(
          () -> results.discard(fetched.store()).join(),
          ignored -> finishUnchanged(query, null),
          failure -> finishUnchanged(query, failure));
      return;
    }
    var offered =
        query.data() == null ? previews.offered(report.job(), query.origin()) : query.data();
    var data = previews.reviewing(offered, fetched.edit());
    if (closed || !results.current(query)) return;
    if (data == null && previews.offered(report.job(), query.origin()) != null) return;
    if (fetched.store() != null) {
      review.show(prepared, data);
      return;
    }
    status.message(report.reason());
    if (!report.lines().isEmpty()) {
      status.problem(
          ReviewSteps.PROBLEM,
          report.reason(),
          "status.details",
          "Details",
          () -> {
            if (GraphicsEnvironment.isHeadless()) return;
            var dialog =
                new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY);
            dialog.heading("Review the job report");
            dialog.body(new JobReportPanel(report));
            dialog.showModal(SwingUtilities.getWindowAncestor(dialogParent), "Job result");
          });
    }
  }

  private void finishUnchanged(SolveResults.JobQuery query, Throwable failure) {
    if (retired(query)) return;
    previews.decide(query.id(), query.origin(), "discarded");
    if (closed || opening != null || review.decisionOpen()) return;
    String outcome = "Solved. Same result as before.";
    if (failure == null) status.message(outcome);
    else
      steps.problem(
          outcome + " The engine couldn’t discard the job.", failure.toString(), null, null, null);
  }

  private Optional<String> ask(String suggested) {
    var accepted = new AtomicReference<String>();
    Messages.askValidated(
        SwingUtilities.getWindowAncestor(dialogParent),
        "Review job result",
        "Job ID",
        suggested,
        "Use the 64 lowercase hexadecimal digits from the engine.",
        "Review result",
        entered -> {
          var id = entered.strip();
          if (!JOB_ID.matcher(id).matches()) return "Enter 64 lowercase hexadecimal digits.";
          accepted.set(id);
          return null;
        });
    return Optional.ofNullable(accepted.get());
  }

  /// Replaces the question that names the job to preview, for a test with no window.
  void choiceForTest(Choice next) {
    choice = next;
  }

  /// The window closed: the query in flight is forgotten and a waiting result stays unopened.
  void close() {
    closed = true;
    opening = null;
  }
}
