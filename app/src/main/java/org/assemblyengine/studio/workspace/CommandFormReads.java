package org.assemblyengine.studio.workspace;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/// Every command window reads the same site. Share a single scan and keep one pending delivery per
/// window. A newer request supersedes only the request for its own destination.
final class CommandFormReads implements AutoCloseable {
  private final Supplier<Callable<CommandDefaults>> snapshot;
  private final BiConsumer<Throwable, Runnable> failed;
  private final LatestRead read = new LatestRead();
  private final EnumMap<CommandForm, Consumer<CommandDefaults>> pending =
      new EnumMap<>(CommandForm.class);
  private long generation;
  private boolean closed;

  CommandFormReads(
      Supplier<Callable<CommandDefaults>> snapshot, BiConsumer<Throwable, Runnable> failed) {
    this.snapshot = snapshot;
    this.failed = failed;
  }

  void request(CommandForm form, Consumer<CommandDefaults> use) {
    if (closed) return;
    pending.put(form, use);
    reload();
  }

  /// A refresh must not replace a pending request to open a particular plan or receipt.
  void refresh(Map<CommandForm, Consumer<CommandDefaults>> updates) {
    if (closed) return;
    updates.forEach(pending::putIfAbsent);
    if (!pending.isEmpty()) reload();
  }

  void cancel(CommandForm form) {
    pending.remove(form);
    if (pending.isEmpty()) {
      generation++;
      read.cancel();
    }
  }

  private void reload() {
    long attempt = ++generation;
    var batch = new EnumMap<>(pending);
    read.start(
        snapshot.get(),
        defaults -> {
          // Showing a dialog can reenter the event loop and replace or close the next dialog.
          for (var entry : batch.entrySet()) {
            if (attempt != generation) return;
            if (pending.remove(entry.getKey(), entry.getValue())) entry.getValue().accept(defaults);
          }
        },
        error -> {
          // A file watcher notification or another command may also trigger a scan. Neither is
          // permission to resume a failed request, which may include Save and plan.
          var retry = new EnumMap<>(pending);
          pending.clear();
          failed.accept(
              error,
              () -> {
                if (attempt != generation) return;
                pending.putAll(retry);
                reload();
              });
        });
  }

  @Override
  public void close() {
    closed = true;
    generation++;
    pending.clear();
    read.close();
  }
}
