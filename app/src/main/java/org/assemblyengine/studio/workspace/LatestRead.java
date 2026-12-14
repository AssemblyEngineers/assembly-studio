package org.assemblyengine.studio.workspace;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import javax.swing.SwingWorker;

/// One replaceable read, owned by the event thread. Each instance corresponds to one destination in
/// the UI. A plan and a receipt share a destination, for example.
///
/// Cancellation alone cannot protect that destination. A finished task can already have queued its
/// callback, and an interrupted filesystem read may still return successfully.
final class LatestRead implements AutoCloseable {
  private SwingWorker<?, ?> current;
  private boolean closed;

  boolean pending() {
    return current != null;
  }

  <T> void start(Callable<T> read, Consumer<T> publish, Consumer<Throwable> failed) {
    if (closed) return;
    cancel();
    current =
        new SwingWorker<T, Void>() {
          @Override
          protected T doInBackground() throws Exception {
            return read.call();
          }

          @Override
          protected void done() {
            if (this != current) return;
            current = null;
            try {
              publish.accept(get());
            } catch (ExecutionException failure) {
              failed.accept(failure.getCause());
            } catch (InterruptedException interrupted) {
              Thread.currentThread().interrupt();
              failed.accept(interrupted);
            }
          }
        };
    current.execute();
  }

  void cancel() {
    var previous = current;
    current = null;
    // On the event thread cancel can call done synchronously. Retire the identity first.
    if (previous != null) previous.cancel(true);
  }

  @Override
  public void close() {
    closed = true;
    cancel();
  }
}
