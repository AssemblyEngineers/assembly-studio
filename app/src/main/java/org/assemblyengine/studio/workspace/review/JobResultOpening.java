package org.assemblyengine.studio.workspace.review;

import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.SolverAcceptance;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Messages;
import org.assemblyengine.studio.ui.StatusBar;
import org.jspecify.annotations.Nullable;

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

  private final SolveResults results;
  private final JobPreviews previews;
  private final SolveReviews solves;
  private final LanguageServer lsp;
  private final StatusBar status;
  private final ReviewSteps steps;
  private final Component dialogParent;
  private final SolvePresentation solveView;
  private final OpenReview review;
  private final ReviewReturn tabs;
  private final Supplier<String> unavailable;
  private final BiConsumer<SolveResults.PreviewResult, JobPreviews.Data> show;
  private SolveResults.@Nullable JobQuery opening;
  private boolean waitingQueued;
  private Choice choice = this::ask;

  /// @param tabs brings Review forward to an open result, and ends a reject the engine refused
  /// @param unavailable why Review cannot preview a job's result now, or null when it can
  /// @param show shows a fetched result in Review
  JobResultOpening(
      SolveResults results,
      SolveReviews solves,
      LanguageServer lsp,
      StatusBar status,
      ReviewSteps steps,
      Component dialogParent,
      SolvePresentation solveView,
      OpenReview review,
      ReviewReturn tabs,
      Supplier<String> unavailable,
      BiConsumer<SolveResults.PreviewResult, JobPreviews.Data> show) {
    this.results = results;
    this.previews = results.previews();
    this.solves = solves;
    this.lsp = lsp;
    this.status = status;
    this.steps = steps;
    this.dialogParent = dialogParent;
    this.solveView = solveView;
    this.review = review;
    this.tabs = tabs;
    this.unavailable = unavailable;
    this.show = show;
  }

  /// Opens the review of a completed, module-owned job right away, through the same steps as
  /// Preview job result but without asking for its id. Nothing is applied until the reviewer
  /// accepts. When a review cannot open now, the result waits and opens as soon as Review is free:
  /// a module holds Solve until its result is decided, so a result must never wait unseen.
  void offer(String jobId) {
    if (!SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Job results must be offered on the event thread.");
    if (review.closed()) return;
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
      decline(title + " replaced the out-of-date solve. No files changed.");
      return;
    }
    status.message(title + " is ready and opens in Review next. " + why);
    review.changed();
  }

  /// Opens a result that finished while Review was busy, once nothing holds Review. Reads the live
  /// offer each time, so a result that was decided or replaced meanwhile is never opened.
  void scheduleWaiting() {
    if (review.closed() || waitingQueued) return;
    waitingQueued = true;
    SwingUtilities.invokeLater(() -> {
      waitingQueued = false;
      if (review.closed()) return;
      var waiting = previews.waiting(lsp.connectionGeneration());
      if (waiting != null) preview(waiting);
    });
  }

  /// Asks for the id of an earlier job, suggesting the latest one, and previews its result.
  void choose() {
    long connection = lsp.connectionGeneration();
    var chosen = choice.job(results.lastJob());
    if (review.closed() || chosen.isEmpty()) return;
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
  private @Nullable String preview(String id) {
    if (opening != null
        && opening.id().equals(id)
        && results.current(opening)
        && (opening.data() == null || opening.data().pending())) return null;
    var reason = unavailable.get();
    if (reason != null) return reason;
    var open = solves.single();
    if (open != null) {
      if (!open.offer().job().equals(id) || !results.owns(open))
        return "Accept or discard the open job result first.";
      tabs.showReview(true);
      return null;
    }
    var query = results.query(id);
    opening = query;
    steps.background(
        // Preview is refused until the site's proposal is open.
        () -> results.prepare(Objects.requireNonNull(review.proposal()), query),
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
    if (!review.closed() && previews.waiting(lsp.connectionGeneration()) == null) {
      var origin = query.origin();
      status.message(
          origin == null
              ? "This solve was replaced or disconnected. Solve again."
              : "This " + origin.kind() + " was replaced or disconnected. " + origin.again());
    }
    return true;
  }

  private void showFailure(SolveResults.JobQuery query, Throwable problem) {
    previews.decide(query.id(), query.origin(), "discarded");
    if (review.closed() || opening != null || review.isOpen()) return;
    var shortId = query.id().substring(0, SolveResults.SHORT_JOB);
    var unsupported = SolverAcceptance.unsupportedMessage(problem);
    if (unsupported.isPresent()) {
      steps.problem(unsupported.get(), problem, null, null, null);
    } else if (problem instanceof ServeError.Unknown) {
      steps.problem(
          "The engine doesn’t have a result for job " + shortId + ".",
          problem,
          "Review job result…",
          ProposalController.PREVIEW_JOB,
          this::choose);
    } else if (query.origin() != null) {
      var origin = query.origin();
      steps.problem(
          "Studio couldn’t open this " + origin.kind() + " result. " + origin.again(),
          problem,
          null,
          null,
          null);
    } else {
      steps.problem(
          "Studio couldn’t open the result for job " + shortId + ".",
          problem,
          "Review job result…",
          ProposalController.PREVIEW_JOB,
          this::choose);
    }
  }

  private void show(SolveResults.PreviewResult prepared, SolveResults.JobQuery query) {
    var fetched = prepared.fetched();
    var report = fetched.report();
    previews.received(report.job(), query.connection(), report.received());
    var store = fetched.store();
    if (store != null && store.changesNothing()) {
      steps.background(
          () -> results.discard(store).join(),
          ignored -> finishUnchanged(query, null),
          failure -> finishUnchanged(query, failure));
      return;
    }
    var offered =
        query.data() == null ? previews.offered(report.job(), query.origin()) : query.data();
    var data = previews.reviewing(offered, fetched.edit());
    if (review.closed() || !results.current(query)) return;
    if (data == null && previews.offered(report.job(), query.origin()) != null) return;
    if (fetched.store() != null) {
      show.accept(prepared, data);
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

  private void finishUnchanged(SolveResults.JobQuery query, @Nullable Throwable failure) {
    if (retired(query)) return;
    previews.decide(query.id(), query.origin(), "discarded");
    if (review.closed() || opening != null || review.isOpen()) return;
    String outcome = "Solved. Same result as before.";
    if (failure == null) status.message(outcome);
    else
      steps.problem(outcome + " The engine couldn’t discard the job.", failure, null, null, null);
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

  /// Rejects the open job result, saying `outcome` once the engine has discarded its job. A press
  /// of Accept that waits for the editor is cancelled first.
  void decline(String outcome) {
    if (solves.deferred()) solveView.cancelWaiting();
    // Reject is offered only while a job result is open.
    var open = Objects.requireNonNull(solves.single());
    if (retiredOffer(open)) return;
    steps.background(
        () -> results.discard(open).join(),
        discarded -> {
          if (retiredOffer(open)) return;
          previews.decide(open.offer().job(), open.origin(), "rejected");
          if (review.closed() || solves.single() != open) return;
          solves.clear();
          review.end();
          status.message(outcome);
        },
        failure -> {
          if (!retiredOffer(open)) {
            tabs.endDecision();
            steps.problem(
                "The engine couldn’t discard this job. Try Reject again.",
                failure,
                null,
                null,
                null);
          }
        });
  }

  /// Whether `open` is no longer the result Review can decide. One the engine no longer owns is
  /// closed here, without a word from the engine.
  private boolean retiredOffer(SolveReviews.Single open) {
    if (solves.single() != open) return true;
    if (results.owns(open)) return false;
    previews.revokeData(open.offer().job(), open.origin(), "discarded");
    if (review.closed() || solves.single() != open) return true;
    solves.clear();
    review.end();
    steps.clearProblem();
    status.message(
        "This " + open.origin().kind() + " was replaced or disconnected. No files changed.");
    return true;
  }

  /// Replaces the question that names the job to preview, for a test with no window.
  void choiceForTest(Choice next) {
    choice = next;
  }

  /// The window closed, which [OpenReview#close] has already recorded: the query in flight is
  /// forgotten and a waiting result stays unopened.
  void close() {
    opening = null;
  }
}
