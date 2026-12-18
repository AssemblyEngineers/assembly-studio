package org.assemblyengine.studio.workspace.editor;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;

/// Serializes one editor's filesystem work. Session admission stays reserved until both the worker
/// has exited and its result has been delivered or abandoned on the event thread.
final class EditorFileQueue {
  @FunctionalInterface
  interface Delivery {
    void accept(Consumer<Runnable> dispatcher, Runnable callback);
  }

  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private final SessionOperations operations;
  private final SessionOperations.Activity writes = new SessionOperations.Activity();

  SessionOperations.Activity writes() {
    return writes;
  }

  EditorFileQueue(SessionOperations operations) {
    this.operations = operations;
  }

  <T> void submit(Supplier<T> work, Consumer<T> done) {
    submit(work, SwingUtilities::invokeLater, done);
  }

  <T> void submit(Supplier<T> work, Consumer<Runnable> dispatcher, Consumer<T> done) {
    submit(deliver -> {
      T result = work.get();
      deliver.accept(dispatcher, () -> done.accept(result));
    });
  }

  <T> void read(Supplier<T> work, Consumer<T> done) {
    read(work, SwingUtilities::invokeLater, done);
  }

  <T> void read(Supplier<T> work, Consumer<Runnable> dispatcher, Consumer<T> done) {
    enqueue(
        operations.beginRead(),
        deliver -> {
          T result = work.get();
          deliver.accept(dispatcher, () -> done.accept(result));
        });
  }

  void submit(Consumer<Delivery> task) {
    enqueue(operations.beginWrite(writes), task);
  }

  /// A history lease protects queued replays. Release it in their queue without taking a site
  /// reservation, since releasing the lease changes no files and has no result to publish.
  void releaseHistoryLease(Runnable release) {
    worker.execute(release);
  }

  private void enqueue(SessionOperations.Token token, Consumer<Delivery> task) {
    try {
      worker.execute(() -> run(token, task));
    } catch (RuntimeException failure) {
      token.workerExited();
      token.published();
      throw failure;
    }
  }

  private void run(SessionOperations.Token token, Consumer<Delivery> task) {
    var delivered = new AtomicBoolean();
    try {
      task.accept((dispatcher, callback) -> {
        dispatcher.accept(() -> {
          try {
            callback.run();
          } finally {
            token.published();
          }
        });
        // A rejected dispatch has no callback to release the publication half of the token.
        delivered.set(true);
      });
    } finally {
      SwingUtilities.invokeLater(() -> {
        token.workerExited();
        if (!delivered.get()) token.published();
      });
    }
  }

  /// Holds the worker, for a test, until the returned release runs: work queued meanwhile waits
  /// behind the hold. The hold takes no session reservation, so it does not keep the editor busy.
  Runnable hold() {
    var released = new CountDownLatch(1);
    worker.execute(() -> {
      try {
        released.await();
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
      }
    });
    return released::countDown;
  }

  /// Accepted work drains normally even when its editor has closed.
  void shutdown() {
    worker.shutdown();
  }
}
