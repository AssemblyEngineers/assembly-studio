package org.assemblyengine.studio.workspace.inspector;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.WorkspaceClient.PrintResult;
import org.assemblyengine.studio.ui.EditSaveProgress;
import org.assemblyengine.studio.workspace.inspector.ElementInspector.EditSource;
import org.assemblyengine.studio.workspace.inspector.ElementInspector.NamedEdit;
import org.assemblyengine.studio.workspace.site.SaveClock;

/// Owns the Inspector's one save on the event thread, from printing through editor completion. The
/// request belongs to its original source and input until it is handed to the editor. After that
/// point only the editor decides the outcome, even if the Inspector moves.
///
/// Every started save is answered exactly once. Closing answers a save still in progress with a
/// closed outcome, and an editor outcome that arrives after that is dropped.
final class InspectorEdits {
  private static final int SHOW_SAVING_MILLIS = 1_000;
  private static final int SLOW_SAVE_MILLIS = 10_000;
  static final Failure BUSY = new Failure("Another edit is still saving.");

  record Request(
      EditSource source,
      BooleanSupplier inputCurrent,
      String readOnly,
      String label,
      String historyName,
      String success,
      Supplier<CompletableFuture<PrintResult>> print) {}

  record Failure(String message, String details, Retry retry) {
    Failure(String message) {
      this(message, "", null);
    }
  }

  private enum Phase {
    PRINTING,
    WRITING,
    FINISHING
  }

  private final Predicate<EditSource> editable;
  private NamedEdit editor;
  private Attempt active;
  private boolean closed;
  private SaveClock clock = SaveClock.WALL;
  private SaveClock.Alarm feedback = clock.alarm(this::showProgress);

  InspectorEdits(Predicate<EditSource> editable) {
    this.editable = editable;
  }

  void writeWith(NamedEdit editor) {
    this.editor = editor;
  }

  boolean busy() {
    return active != null;
  }

  boolean canCancel() {
    return !closed && active != null && active.phase == Phase.PRINTING;
  }

  void cancel() {
    if (!canCancel()) return;
    var attempt = active;
    finish(
        attempt,
        new Failure(
            attempt.request.label() + " wasn’t saved. You cancelled the edit.",
            "",
            new Retry(attempt)));
  }

  void close() {
    if (closed) return;
    closed = true;
    if (active != null) finish(active, closedFailure(active));
  }

  /// A print that has not reached the editor wrote nothing. A handed-off write may still land, so
  /// that answer leaves the result to the design file.
  private static Failure closedFailure(Attempt attempt) {
    var label = attempt.request.label();
    return new Failure(
        attempt.phase == Phase.PRINTING
            ? "The Inspector closed before " + label + " was saved."
            : "The Inspector closed while " + label + " was being saved. Check the design file.");
  }

  void useClock(SaveClock clock) {
    feedback.stop();
    this.clock = clock;
    feedback = clock.alarm(this::showProgress);
  }

  void start(Request request, Consumer<EditSaveProgress> progress, Consumer<Failure> done) {
    var refusal = refusal(request);
    if (refusal != null) {
      done.accept(refusal);
      return;
    }
    var attempt = new Attempt(request, progress, done);
    active = attempt;
    feedback.restart(SHOW_SAVING_MILLIS);
    progress.accept(EditSaveProgress.PREPARING);
    if (validatePrint(attempt)) send(attempt);
  }

  private Failure refusal(Request request) {
    if (request.readOnly() != null) return new Failure(request.readOnly());
    if (busy()) return BUSY;
    return changedTarget(request);
  }

  private Failure changedTarget(Request request) {
    if (closed || !editable.test(request.source())) return changedDesign(request.label());
    if (!request.inputCurrent().getAsBoolean())
      return new Failure(
          request.label() + " wasn’t updated because the value changed during the edit.");
    return null;
  }

  private boolean validatePrint(Attempt attempt) {
    if (active != attempt || attempt.phase != Phase.PRINTING) return false;
    var failure = changedTarget(attempt.request);
    if (failure != null) finish(attempt, failure);
    return failure == null && active == attempt && attempt.phase == Phase.PRINTING;
  }

  private void send(Attempt attempt) {
    CompletableFuture<PrintResult> reply;
    try {
      reply = attempt.request.print().get();
    } catch (RuntimeException failure) {
      finish(attempt, printFailure(attempt, failure));
      return;
    }
    // Starting a request can itself reenter Studio. Retire a reply obtained after cancellation.
    if (active != attempt) {
      reply.cancel(false);
      return;
    }
    attempt.reply = reply;
    reply.whenComplete(
        (result, failure) -> SwingUtilities.invokeLater(() -> printed(attempt, result, failure)));
  }

  private void printed(Attempt attempt, PrintResult result, Throwable failure) {
    if (!validatePrint(attempt)) return;
    if (failure != null) {
      finish(attempt, printFailure(attempt, failure));
      return;
    }
    if (age(attempt) < SHOW_SAVING_MILLIS) attempt.progress.accept(EditSaveProgress.DONE);
    else showProgress(attempt, true);
    // Progress can synchronously cancel, close or change the target. Only cross the boundary
    // once it returns, so no view callback can intervene between the last check and the handoff.
    if (!validatePrint(attempt)) return;
    attempt.phase = Phase.WRITING;
    editor.apply(
        result.edit(), attempt.request.historyName(), outcome -> written(attempt, outcome));
  }

  private void written(Attempt attempt, WorkspaceEditApplier.Outcome outcome) {
    var failure =
        outcome instanceof WorkspaceEditApplier.Refused refused
            ? new Failure(refused.message(), Objects.toString(refused.details(), ""), null)
            : null;
    finish(attempt, failure);
  }

  private long age(Attempt attempt) {
    return TimeUnit.NANOSECONDS.toMillis(clock.nanoTime() - attempt.started);
  }

  private void showProgress() {
    var attempt = active;
    if (attempt != null && attempt.phase != Phase.FINISHING)
      showProgress(attempt, attempt.phase == Phase.WRITING);
  }

  private void showProgress(Attempt attempt, boolean writing) {
    long age = age(attempt);
    boolean slow = age >= SLOW_SAVE_MILLIS;
    // Arm before showing progress so a reentrant cancellation can stop this alarm.
    if (!slow) feedback.restart((int) (SLOW_SAVE_MILLIS - age));
    attempt.progress.accept(
        writing
            ? slow ? EditSaveProgress.SLOW_WRITER : EditSaveProgress.WRITING
            : slow ? EditSaveProgress.SLOW_ENGINE : EditSaveProgress.WAITING);
  }

  private void finish(Attempt attempt, Failure failure) {
    if (active != attempt || attempt.phase == Phase.FINISHING) return;
    var reply = attempt.phase == Phase.PRINTING ? attempt.reply : null;
    attempt.reply = null;
    // Keep the slot during the last progress update so it cannot clear a successor's feedback.
    attempt.phase = Phase.FINISHING;
    feedback.stop();
    if (reply != null) reply.cancel(false);
    attempt.progress.accept(EditSaveProgress.DONE);
    active = null;
    attempt.done.accept(failure);
  }

  private final class Attempt {
    final Request request;
    final Consumer<EditSaveProgress> progress;
    final Consumer<Failure> done;
    final long started = clock.nanoTime();
    Phase phase = Phase.PRINTING;
    CompletableFuture<PrintResult> reply;

    Attempt(Request request, Consumer<EditSaveProgress> progress, Consumer<Failure> done) {
      this.request = request;
      this.progress = progress;
      this.done = done;
    }
  }

  /// Each failure can offer one retry of the same request. Another failure gets its own offer.
  final class Retry {
    private final Attempt failed;
    private boolean used;

    private Retry(Attempt failed) {
      this.failed = failed;
    }

    boolean current() {
      return !used && changedTarget(failed.request) == null;
    }

    void run(Runnable beforeRetry) {
      if (busy() || !current()) return;
      used = true;
      beforeRetry.run();
      start(failed.request, failed.progress, failed.done);
    }
  }

  private static Failure changedDesign(String label) {
    return new Failure(label + " wasn’t updated because the design changed.");
  }

  private Failure printFailure(Attempt attempt, Throwable failure) {
    var label = attempt.request.label();
    var cause = unwrap(failure);
    return cause instanceof ServeError.ContentModified
        ? changedDesign(label)
        : new Failure(
            label + " wasn’t saved." + knownReason(cause),
            diagnostic(cause),
            retryable(cause) ? new Retry(attempt) : null);
  }

  static Throwable unwrap(Throwable failure) {
    while (failure instanceof CompletionException && failure.getCause() != null)
      failure = failure.getCause();
    return failure;
  }

  static String diagnostic(Throwable cause) {
    if (!(cause instanceof ServeError error)) return cause.toString();
    return "{\"code\":"
        + error.code()
        + ",\n\"message\":"
        + Json.encode(error.getMessage())
        + ",\n\"data\":"
        + Json.encode(error.data())
        + "}";
  }

  static String knownReason(Throwable cause) {
    return switch (cause) {
      case TimeoutException ignored -> " The engine didn’t answer in time.";
      case ServeError.CompileStopped ignored -> " The design check stopped.";
      case ServeError.WorkerStopped ignored -> " The engine stopped while Studio was waiting.";
      case ServeError.LockedLibrary ignored -> " The design file is in a locked library.";
      case ServeError.ResponseTooLarge ignored ->
          " The engine sent more data than Studio could load.";
      case ServeError.Rejected error ->
          switch (error.getMessage()) {
            case "Invalid value" -> " The engine couldn’t use that value.";
            case "Required member" -> " This setting needs a value.";
            default -> "";
          };
      default -> "";
    };
  }

  private static boolean retryable(Throwable cause) {
    return switch (cause) {
      case ServeError.CompileStopped stopped -> !stopped.needsChange();
      case ServeError.LockedLibrary ignored -> false;
      case ServeError.ResponseTooLarge ignored -> false;
      case ServeError.Rejected ignored -> false;
      case ServeError.Unknown ignored -> false;
      default -> true;
    };
  }
}
