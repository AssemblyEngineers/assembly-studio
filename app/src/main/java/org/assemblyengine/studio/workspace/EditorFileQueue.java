package org.assemblyengine.studio.workspace;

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
    enqueue(
        operations.beginRead(),
        deliver -> {
          T result = work.get();
          deliver.accept(SwingUtilities::invokeLater, () -> done.accept(result));
        });
  }

  void submit(Consumer<Delivery> task) {
    enqueue(operations.begin(), task);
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
        delivered.set(true);
        dispatcher.accept(() -> {
          try {
            callback.run();
          } finally {
            token.published();
          }
        });
      });
    } finally {
      SwingUtilities.invokeLater(() -> {
        token.workerExited();
        if (!delivered.get()) token.published();
      });
    }
  }

  /// Accepted work drains normally even when its editor has closed.
  void shutdown() {
    worker.shutdown();
  }
}
