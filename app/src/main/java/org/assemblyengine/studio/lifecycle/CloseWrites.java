package org.assemblyengine.studio.lifecycle;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;

/// A snapshot of accepted settings writes. Closing does not cancel them or wait on the EDT.
public final class CloseWrites {
  private final Map<String, CompletableFuture<Void>> writes;
  private final CompletableFuture<Void> flushed;

  public CloseWrites(Map<String, CompletableFuture<Void>> writes) {
    this.writes = Map.copyOf(writes);
    this.flushed =
        CompletableFuture.allOf(this.writes.values().toArray(CompletableFuture<?>[]::new));
  }

  /// Completes when the writes captured by this close have settled. Await only off the EDT.
  public CompletableFuture<Void> completion() {
    return flushed.copy();
  }

  public void finishQuit(Runnable done) {
    reportSlow("Quit");
    flushed.whenComplete((ignored, failed) -> done.run());
  }

  public void keepAliveForWindowClose() {
    if (flushed.isDone()) return;
    reportSlow("Window close");
    // Finishing the last window can otherwise let AWT go idle and exit before daemon writes finish.
    Thread.ofPlatform()
        .name("studio-flush-closed-window")
        .start(() ->
            await(
                Duration.ofMillis(QuitCoordinator.CLEANUP_TIMEOUT_MILLIS),
                StudioDiagnostics::record));
  }

  private void reportSlow(String operation) {
    if (flushed.isDone()) return;
    CompletableFuture.delayedExecutor(1, TimeUnit.SECONDS)
        .execute(() -> {
          var pending = pending();
          if (!pending.isEmpty())
            StudioDiagnostics.record(operation + " waiting for writes: " + pending);
        });
  }

  void await(Duration limit, Consumer<String> report) {
    try {
      flushed.get(limit.toNanos(), TimeUnit.NANOSECONDS);
    } catch (TimeoutException timeout) {
      report.accept("Window close reached its save deadline; pending writes: " + pending());
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    } catch (ExecutionException failed) {
      // The write's owner already reported the failure.
    }
  }

  private String pending() {
    return String.join(
        ", ",
        writes.entrySet().stream()
            .filter(entry -> !entry.getValue().isDone())
            .map(Map.Entry::getKey)
            .sorted()
            .toList());
  }
}
