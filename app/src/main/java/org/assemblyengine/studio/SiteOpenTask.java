package org.assemblyengine.studio;

import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import org.assemblyengine.studio.workspace.editor.SessionOperations;

/// Holds admission through publication, but abandons a read without waiting for native I/O.
final class SiteOpenTask<T> {
  private static final int OPEN_TIMEOUT_MILLIS = 15_000;
  private static final ThreadPoolExecutor READERS =
      new ThreadPoolExecutor(
          0,
          4,
          30,
          TimeUnit.SECONDS,
          new SynchronousQueue<>(),
          Thread.ofPlatform().daemon().name("studio-site-open-", 0).factory());
  private final SessionOperations.Token token;
  private final Consumer<Throwable> failure;
  private final Timer deadline;
  private boolean finishedReading;
  private final SwingWorker<T, Void> worker;

  SiteOpenTask(
      SessionOperations.Token token,
      Callable<T> open,
      BooleanSupplier accepting,
      BiConsumer<T, Runnable> publish,
      Consumer<Throwable> failure) {
    this.token = token;
    this.failure = failure;
    deadline =
        new Timer(
            OPEN_TIMEOUT_MILLIS,
            event -> {
              if (cancel()) failure.accept(new TimeoutException("Site read exceeded its deadline"));
            });
    deadline.setRepeats(false);
    worker =
        new SwingWorker<>() {
          @Override
          protected T doInBackground() throws Exception {
            return open.call();
          }

          @Override
          protected void done() {
            if (finishedReading) return;
            finishedReading = true;
            deadline.stop();
            token.workerExited();
            try {
              if (!accepting.getAsBoolean()) {
                token.published();
                return;
              }
              publish.accept(get(), token::published);
            } catch (CancellationException e) {
              token.published();
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              token.published();
              failure.accept(e);
            } catch (ExecutionException e) {
              token.published();
              failure.accept(e.getCause());
            } catch (RuntimeException | Error e) {
              token.published();
              throw e;
            }
          }
        };
  }

  void execute() {
    deadline.start();
    try {
      READERS.execute(worker);
    } catch (RejectedExecutionException refused) {
      if (cancel()) failure.accept(refused);
    }
  }

  boolean cancel() {
    if (finishedReading) return false;
    finishedReading = true;
    deadline.stop();
    token.abandonRead();
    worker.cancel(true);
    return true;
  }
}
