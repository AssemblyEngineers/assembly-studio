package org.assemblyengine.studio.workspace.inspector;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.WorkspaceClient.PrintResult;
import org.assemblyengine.studio.ui.EditSaveProgress;
import org.assemblyengine.studio.workspace.inspector.ElementInspector.NamedEdit;
import org.assemblyengine.studio.workspace.site.SaveClock;
import org.jspecify.annotations.Nullable;

/// Owns the Inspector's one save on the event thread, from printing through editor completion. The
/// request belongs to its original source and input until it is handed to the editor. After that
/// point only the editor decides the outcome, even if the Inspector moves.
///
/// A save that waits for a design check stays the one save, and edits that can wait too queue
/// behind it in the order they were made. A held save belongs to the element it was made on, so the
/// Inspector moving doesn't end it.
///
/// Every started save is answered exactly once. Closing answers a save still in progress with a
/// closed outcome, and an editor outcome that arrives after that is dropped.
final class InspectorEdits {
  private static final int SHOW_SAVING_MILLIS = 1_000;
  private static final int SLOW_SAVE_MILLIS = 10_000;
  static final Failure BUSY = new Failure("Another edit is still saving.");
  private static final Failure REPLACED = new Failure("A newer edit replaced this one.");

  /// What lets a save wait for a design check.
  interface Waiting {
    /// Which setting the save sets.
    Object input();

    /// Whether the save waits for a check, or was overtaken by one. It stays so once it is.
    boolean held();

    void hold();

    /// Whether the reading the save was last printed from is still the design's.
    boolean fresh();
  }

  record Request(
      EditSource source,
      BooleanSupplier inputCurrent,
      @Nullable String readOnly,
      String label,
      String historyName,
      @Nullable String success,
      Supplier<CompletableFuture<PrintResult>> print,
      @Nullable Waiting waiting) {
    /// A save that is refused if the design changes under it.
    Request(
        EditSource source,
        BooleanSupplier inputCurrent,
        @Nullable String readOnly,
        String label,
        String historyName,
        @Nullable String success,
        Supplier<CompletableFuture<PrintResult>> print) {
      this(source, inputCurrent, readOnly, label, historyName, success, print, null);
    }

    boolean held() {
      return waiting != null && waiting.held();
    }
  }

  record Failure(String message, String details, @Nullable Retry retry) {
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
  private @Nullable NamedEdit editor;
  private @Nullable Attempt active;
  private final ArrayDeque<Attempt> queued = new ArrayDeque<>();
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
    return active != null || !queued.isEmpty();
  }

  /// Whether another edit that can wait would be taken on, behind the save already here.
  boolean queues() {
    return active != null && (!queued.isEmpty() || active.request.held());
  }

  /// Whether an edit still waits for the design check.
  boolean waiting() {
    return unwritten().anyMatch(attempt -> attempt.request.held());
  }

  /// The same, for edits made on one selection.
  boolean waiting(long selection) {
    return unwritten()
        .anyMatch(
            attempt -> attempt.request.source().selection() == selection && attempt.request.held());
  }

  private Stream<Attempt> unwritten() {
    return Stream.concat(Stream.ofNullable(active), queued.stream())
        .filter(attempt -> attempt.phase == Phase.PRINTING);
  }

  boolean canCancel() {
    return !closed && active != null && active.phase == Phase.PRINTING;
  }

  void cancel() {
    if (!canCancel()) return;
    var attempt = Objects.requireNonNull(active);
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
    var unstarted = List.copyOf(queued);
    queued.clear();
    if (active != null) finish(active, closedFailure(active));
    for (var attempt : unstarted) attempt.done.accept(closedFailure(attempt));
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

  void start(
      Request request, Consumer<EditSaveProgress> progress, Consumer<@Nullable Failure> done) {
    var refusal = refusal(request);
    if (refusal != null) {
      done.accept(refusal);
      return;
    }
    var attempt = new Attempt(request, progress, done);
    if (busy()) queued.add(attempt);
    else begin(attempt);
  }

  private void begin(Attempt attempt) {
    active = attempt;
    attempt.started = clock.nanoTime();
    feedback.restart(SHOW_SAVING_MILLIS);
    attempt.progress.accept(EditSaveProgress.PREPARING);
    if (validatePrint(attempt)) send(attempt);
  }

  private @Nullable Failure refusal(Request request) {
    if (request.readOnly() != null) return new Failure(request.readOnly());
    if (busy()) {
      var waiting = request.waiting();
      if (waiting == null)
        return queues()
            ? new Failure(
                request.label()
                    + " wasn’t updated because another edit is waiting for the design check.")
            : BUSY;
      if (!queues() && !waiting.held()) return BUSY;
      waiting.hold();
    }
    return changedTarget(request);
  }

  /// A held save is checked against the design when it is printed, not against the form that made
  /// it, which the check retires.
  private @Nullable Failure changedTarget(Request request) {
    if (closed || !request.held() && !editable.test(request.source()))
      return changedDesign(request.label());
    if (!request.inputCurrent().getAsBoolean())
      return new Failure(
          request.label() + " wasn’t updated because the value changed during the edit.");
    return null;
  }

  private boolean validatePrint(Attempt attempt) {
    if (active != attempt || attempt.phase != Phase.PRINTING) return false;
    var failure = changedTarget(attempt.request);
    if (failure != null) finish(attempt, replaced(attempt) ? REPLACED : failure);
    return failure == null && active == attempt && attempt.phase == Phase.PRINTING;
  }

  /// A newer edit of the same setting that waits behind this one says what the person wants now.
  private boolean replaced(Attempt attempt) {
    var waiting = attempt.request.waiting();
    // Only an edit that can wait is queued, so each one behind this has its wait.
    return waiting != null
        && !attempt.request.inputCurrent().getAsBoolean()
        && queued.stream()
            .anyMatch(next ->
                Objects.requireNonNull(next.request.waiting()).input().equals(waiting.input()));
  }

  /// Whether the design moved after this save was printed, so the print says nothing about it.
  private boolean overtaken(Attempt attempt) {
    var waiting = attempt.request.waiting();
    return waiting != null && waiting.held() && !waiting.fresh();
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

  private void printed(Attempt attempt, @Nullable PrintResult result, @Nullable Throwable failure) {
    if (!validatePrint(attempt)) return;
    if (failure != null) {
      if (unwrap(failure) instanceof ServeError.ContentModified && overtaken(attempt))
        send(attempt);
      else finish(attempt, printFailure(attempt, failure));
      return;
    }
    if (overtaken(attempt)) {
      send(attempt);
      return;
    }
    if (age(attempt) < SHOW_SAVING_MILLIS) attempt.progress.accept(EditSaveProgress.DONE);
    else showProgress(attempt, true);
    // Progress can synchronously cancel, close or change the target. Only cross the boundary
    // once it returns, so no view callback can intervene between the last check and the handoff.
    if (!validatePrint(attempt)) return;
    if (overtaken(attempt)) {
      send(attempt);
      return;
    }
    attempt.phase = Phase.WRITING;
    // Every inspector that saves has named its writer.
    Objects.requireNonNull(editor)
        .apply(
            Objects.requireNonNull(result).edit(),
            attempt.request.historyName(),
            outcome -> written(attempt, outcome));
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

  private void finish(Attempt attempt, @Nullable Failure failure) {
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
    if (!closed && active == null && !queued.isEmpty()) begin(queued.poll());
  }

  private final class Attempt {
    final Request request;
    final Consumer<EditSaveProgress> progress;
    final Consumer<@Nullable Failure> done;
    long started;
    Phase phase = Phase.PRINTING;
    @Nullable CompletableFuture<PrintResult> reply;

    Attempt(
        Request request, Consumer<EditSaveProgress> progress, Consumer<@Nullable Failure> done) {
      this.request = request;
      this.progress = progress;
      this.done = done;
    }
  }

  /// Each failure can offer one retry of the same request. Another failure gets its own offer.
  final class Retry {
    private final Attempt failed;
    private final boolean held;
    private boolean used;

    private Retry(Attempt failed) {
      this.failed = failed;
      held = failed.request.held();
    }

    boolean current() {
      return !used
          && (held || editable.test(failed.request.source()))
          && changedTarget(failed.request) == null;
    }

    void run(Runnable beforeRetry) {
      if (busy() || !current()) return;
      used = true;
      beforeRetry.run();
      start(failed.request, failed.progress, failed.done);
    }
  }

  /// Failures nobody needs telling about, because the person sees the edit that stands in the way.
  static boolean silent(Failure failure) {
    return failure == BUSY || failure == REPLACED;
  }

  private static Failure changedDesign(String label) {
    return new Failure(label + " wasn’t updated because the design changed.");
  }

  private Failure printFailure(Attempt attempt, Throwable failure) {
    var label = attempt.request.label();
    var cause = unwrap(failure);
    if (cause instanceof WaitingPrint.Refused)
      return new Failure(Objects.requireNonNull(cause.getMessage()));
    if (cause instanceof MalformedId malformed)
      return new Failure(
          label + " wasn’t saved. " + malformed.sentence(), diagnostic(malformed.refusal()), null);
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
          switch (Objects.requireNonNull(error.getMessage())) {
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
