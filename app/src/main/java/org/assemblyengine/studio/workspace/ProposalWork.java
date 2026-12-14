package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BiConsumer;

/// Serializes disk work for one proposal. The publishing executor owns admission and delivery. A
/// refresh is observational. A newer refresh, a decision, or closing Review can retire its answer
/// without interrupting the disk work that is already in progress.
final class ProposalWork implements AutoCloseable {
  @FunctionalInterface
  interface Operation<T> {
    T run() throws IOException, InterruptedException;
  }

  private final ExecutorService worker;
  private final Executor publish;

  private static final class RefreshRequest {}

  private RefreshRequest refresh;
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
    refresh = null;
  }

  <T> void refresh(Operation<T> read, BiConsumer<T, Throwable> completed) {
    if (closed) return;
    var request = new RefreshRequest();
    refresh = request;
    inspect(
        read,
        (result, problem) -> {
          if (refresh == request) completed.accept(result, problem);
        });
  }

  <T> void step(Operation<T> operation, Runnable started, BiConsumer<T, Throwable> completed) {
    if (closed) return;
    busy = true;
    retireRefresh();
    started.run();
    inspect(
        operation,
        (result, problem) -> {
          // A successful step may start the next step while it publishes its result.
          busy = false;
          completed.accept(result, problem);
        });
  }

  <T> void inspect(Operation<T> read, BiConsumer<T, Throwable> completed) {
    if (closed) return;
    try {
      worker.execute(() -> run(read, completed));
    } catch (RejectedExecutionException refused) {
      if (!closed) completed.accept(null, refused);
    }
  }

  private <T> void run(Operation<T> read, BiConsumer<T, Throwable> completed) {
    T value = null;
    Throwable failure = null;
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
    publish.execute(() -> {
      if (!closed) completed.accept(result, problem);
    });
  }

  void holdForTest(Runnable release) {
    worker.execute(release);
  }

  @Override
  public void close() {
    closed = true;
    busy = false;
    retireRefresh();
    worker.shutdownNow();
  }
}
