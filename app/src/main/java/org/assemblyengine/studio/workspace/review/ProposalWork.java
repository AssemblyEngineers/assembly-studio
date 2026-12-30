package org.assemblyengine.studio.workspace.review;

import java.io.IOException;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import org.assemblyengine.studio.proposal.Proposal.KeepApproval;
import org.assemblyengine.studio.workspace.editor.DesignHistory;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.jspecify.annotations.Nullable;

/// Serializes disk work for one proposal. The publishing executor owns admission and delivery. A
/// refresh can propose a write, but only its current revision can reserve it. An admitted write
/// goes to completion even if its answer is retired.
final class ProposalWork implements AutoCloseable {
  @FunctionalInterface
  interface Operation<T> {
    T run() throws IOException, InterruptedException;
  }

  @FunctionalInterface
  interface Reservation {
    void acquire(Consumer<SessionOperations.Token> admitted);
  }

  /// An editor approval can wait for the event thread, so commit takes it before any proposal lock.
  @FunctionalInterface
  interface PreparedKeep<T extends @Nullable Object> {
    T commit(KeepApproval approval) throws IOException, InterruptedException;
  }

  @FunctionalInterface
  interface EditorApproval {
    DesignHistory.KeepAdmission reserve() throws IOException;
  }

  record EditorCommit<T extends @Nullable Object>(
      T value, DesignHistory.@Nullable KeepAdmission admission) {}

  @FunctionalInterface
  private interface WriteSubmission<P, T> {
    void submit(P write, BiConsumer<T, @Nullable Throwable> completed);
  }

  private record Refresh<T>(
      Operation<T> read,
      Function<T, Optional<Operation<T>>> write,
      @Nullable Reservation reservation,
      BiConsumer<T, @Nullable Throwable> completed) {}

  private final ExecutorService worker;
  private final Executor publish;

  private @Nullable Future<?> preparation;
  private @Nullable Runnable afterNextEditorCommit;
  private boolean refreshing;
  private @Nullable Runnable pendingRefresh;
  private long revision;
  private boolean busy;
  private boolean closed;

  ProposalWork(Executor publish) {
    worker =
        Executors.newSingleThreadExecutor(task -> {
          var thread = new Thread(task, "studio-proposal");
          thread.setDaemon(true);
          return thread;
        });
    this.publish = publish;
  }

  boolean busy() {
    return busy;
  }

  void retireRefresh() {
    pendingRefresh = null;
    revision++;
  }

  /// The event thread keeps just the latest request behind an active read. A decision can discard
  /// that request before it reaches the worker, even if the active read has already returned.
  <T> void refresh(Operation<T> read, BiConsumer<T, @Nullable Throwable> completed) {
    refresh(read, ignored -> Optional.empty(), null, completed);
  }

  <T> void refresh(
      Operation<T> read,
      Function<T, Optional<Operation<T>>> write,
      @Nullable Reservation reservation,
      BiConsumer<T, @Nullable Throwable> completed) {
    if (closed) return;
    long current = ++revision;
    var refresh = new Refresh<>(read, write, reservation, completed);
    pendingRefresh =
        () ->
            submit(
                refresh.read(),
                null,
                (result, problem) -> refreshRead(current, refresh, result, problem));
    refreshNext();
  }

  private <T> void refreshRead(
      long current, Refresh<T> refresh, T result, @Nullable Throwable problem) {
    if (revision == current && problem == null) {
      var write = refresh.write().apply(result);
      if (write.isPresent()) {
        // Only a refresh with a reservation gets a write.
        Objects.requireNonNull(refresh.reservation())
            .acquire(token -> admitRefreshWrite(current, refresh, write.orElseThrow(), token));
        return;
      }
    }
    finishRefresh(current, refresh, result, problem);
  }

  private <T> void admitRefreshWrite(
      long current,
      Refresh<T> refresh,
      Operation<T> write,
      SessionOperations.@Nullable Token token) {
    if (closed || revision != current) {
      release(token);
      if (!closed) finishRefresh(current, refresh, null, null);
      return;
    }
    submit(write, token, (result, problem) -> finishRefresh(current, refresh, result, problem));
  }

  private <T> void finishRefresh(
      long current, Refresh<T> refresh, @Nullable T result, @Nullable Throwable problem) {
    refreshing = false;
    try {
      if (revision == current) refresh.completed().accept(result, problem);
    } finally {
      refreshNext();
    }
  }

  private void refreshNext() {
    if (busy || refreshing || pendingRefresh == null) return;
    var next = pendingRefresh;
    pendingRefresh = null;
    refreshing = true;
    next.run();
  }

  <T> void step(
      Operation<T> operation, Runnable started, BiConsumer<T, @Nullable Throwable> completed) {
    step(operation, null, started, completed);
  }

  /// Discard a pending read on close. Only the publishing thread can accept its continuation as a
  /// site write, and disposal cannot interrupt a write once accepted.
  <T> void prepareWrite(
      Operation<Operation<T>> prepare,
      Reservation reservation,
      Runnable started,
      BiConsumer<T, @Nullable Throwable> completed) {
    prepareWrite(
        prepare,
        (Operation<T> write, BiConsumer<T, @Nullable Throwable> done) ->
            reservation.acquire(token -> runStep(write, token, done)),
        started,
        completed);
  }

  /// A prepared Keep takes its editor approval at the front of the file queue. The proposal owns
  /// the step through delivery, so an intervening refresh cannot observe an incomplete decision.
  <T extends @Nullable Object> void prepareEditorWrite(
      Operation<PreparedKeep<T>> prepare,
      EditorApproval approval,
      Executor editorWrites,
      Runnable started,
      BiConsumer<EditorCommit<T>, @Nullable Throwable> completed) {
    var afterCommit = afterNextEditorCommit;
    afterNextEditorCommit = null;
    prepareWrite(
        prepare,
        (PreparedKeep<T> write, BiConsumer<EditorCommit<T>, @Nullable Throwable> done) ->
            editorWrites.execute(() -> {
              Operation<EditorCommit<T>> commit =
                  () -> {
                    var result = commitEditorWrite(write, approval);
                    if (afterCommit != null) afterCommit.run();
                    return result;
                  };
              run(commit, null, (value, problem) -> finishStep(done, value, problem));
            }),
        started,
        completed);
  }

  private static <T extends @Nullable Object> EditorCommit<T> commitEditorWrite(
      PreparedKeep<T> write, EditorApproval approval) throws IOException, InterruptedException {
    // The commit chooses when to ask for approval. Carry the history marks from that same
    // admission with its successful result rather than recapturing them on publication.
    class Admission implements KeepApproval {
      private DesignHistory.@Nullable KeepAdmission history;

      @Override
      public void reserve() throws IOException {
        history = approval.reserve();
      }
    }
    var admission = new Admission();
    var value = write.commit(admission);
    return new EditorCommit<>(value, admission.history);
  }

  private <P, T> void prepareWrite(
      Operation<P> prepare,
      WriteSubmission<P, T> submitWrite,
      Runnable started,
      BiConsumer<T, @Nullable Throwable> completed) {
    if (!startStep(started)) return;
    try {
      BiConsumer<P, @Nullable Throwable> prepared =
          (write, failure) -> admitPreparedWrite(submitWrite, completed, write, failure);
      preparation = worker.submit(() -> run(prepare, null, prepared));
    } catch (RejectedExecutionException refused) {
      finishStep(completed, null, refused);
    }
  }

  private <P, T> void admitPreparedWrite(
      WriteSubmission<P, T> submitWrite,
      BiConsumer<T, @Nullable Throwable> completed,
      P write,
      @Nullable Throwable failure) {
    preparation = null;
    if (failure != null) {
      finishStep(completed, null, failure);
      return;
    }
    try {
      submitWrite.submit(write, completed);
    } catch (RuntimeException refused) {
      finishStep(completed, null, refused);
    }
  }

  /// A checkpoint owns its site reservation until the worker returns and the UI has either
  /// reconciled the result or transferred the remaining work to the editor's tracked file queue.
  <T> void step(
      Operation<T> operation,
      @Nullable Reservation reservation,
      Runnable started,
      BiConsumer<T, @Nullable Throwable> completed) {
    if (!startStep(started)) return;
    try {
      if (reservation == null) runStep(operation, null, completed);
      else reservation.acquire(write -> runStep(operation, write, completed));
    } catch (RuntimeException failure) {
      busy = false;
      throw failure;
    }
  }

  private boolean startStep(Runnable started) {
    if (closed) return false;
    busy = true;
    retireRefresh();
    try {
      started.run();
      return !closed;
    } catch (RuntimeException failure) {
      busy = false;
      throw failure;
    }
  }

  private <T> void runStep(
      Operation<T> operation,
      SessionOperations.@Nullable Token write,
      BiConsumer<T, @Nullable Throwable> completed) {
    if (closed) {
      release(write);
      return;
    }
    submit(operation, write, (result, problem) -> finishStep(completed, result, problem));
  }

  private <T> void finishStep(
      BiConsumer<T, @Nullable Throwable> completed,
      @Nullable T result,
      @Nullable Throwable problem) {
    // A successful step may start the next step while it publishes its result.
    busy = false;
    try {
      completed.accept(result, problem);
    } finally {
      refreshNext();
    }
  }

  private <T> void submit(
      Operation<T> operation,
      SessionOperations.@Nullable Token write,
      BiConsumer<T, @Nullable Throwable> completed) {
    try {
      worker.execute(() -> run(operation, write, completed));
    } catch (RejectedExecutionException refused) {
      deliver(write, () -> completed.accept(null, refused));
    }
  }

  private <T> void run(
      Operation<T> read,
      SessionOperations.@Nullable Token write,
      BiConsumer<T, @Nullable Throwable> completed) {
    @Nullable T value = null;
    @Nullable Throwable failure = null;
    try {
      value = read.run();
    } catch (IOException | RuntimeException problem) {
      failure = problem;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      failure = interrupted;
    }
    var result = value;
    var problem = failure;
    publish.execute(() -> deliver(write, () -> completed.accept(result, problem)));
  }

  private void deliver(SessionOperations.@Nullable Token write, Runnable completed) {
    try {
      if (!closed) completed.run();
    } finally {
      release(write);
    }
  }

  private static void release(SessionOperations.@Nullable Token write) {
    if (write == null) return;
    write.workerExited();
    write.published();
  }

  void enqueueForTest(Runnable task) {
    worker.execute(task);
  }

  /// Pauses the next successful editor commit before its result is posted to the event thread.
  void afterEditorCommitForTest(Runnable task) {
    afterNextEditorCommit = task;
  }

  @Override
  public void close() {
    closed = true;
    busy = false;
    retireRefresh();
    if (preparation != null) preparation.cancel(true);
    preparation = null;
    // The job may already have moved some of the checkpoint files. Let it finish and retire only
    // its presentation, so even a forced disposal cannot interrupt an accepted restore.
    worker.shutdown();
  }
}
