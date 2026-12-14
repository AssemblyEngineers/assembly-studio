package org.assemblyengine.studio.view3d;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/// Builds one layer's meshes on a thread of its own and holds the newest result.
///
/// Reading cells and building boxes is CPU and disk work that a plan can make long, so neither runs
/// on the event thread or the render thread. Each call to [#replace] or [#clear] supersedes the one
/// before it: a result for a superseded call, or one that arrives after [#close], is dropped, so a
/// layer never shows boxes for a plan or findings it has moved on from.
final class LayerBuild implements AutoCloseable {
  private final Runnable changed;
  private final ExecutorService builder;
  private final Object lock = new Object();
  // Written under lock, read with none: the render thread asks for the meshes every frame.
  private volatile List<TileMesh> meshes = List.of();
  // Guarded by lock.
  private long generation;
  private boolean closed;

  /// @param name the builder thread's name
  /// @param changed called, on no particular thread, when the meshes change
  LayerBuild(String name, Runnable changed) {
    this.changed = changed;
    this.builder =
        Executors.newSingleThreadExecutor(task -> {
          var thread = new Thread(task, name);
          thread.setDaemon(true);
          return thread;
        });
  }

  /// Drops the meshes now and builds new ones with `work`, which runs off the calling thread and
  /// may block.
  void replace(Supplier<List<TileMesh>> work) {
    long mine;
    synchronized (lock) {
      if (closed) return;
      mine = ++generation;
      meshes = List.of();
    }
    changed.run();
    try {
      builder.execute(() -> {
        List<TileMesh> built;
        try {
          built = work.get();
        } catch (RuntimeException failed) {
          built = List.of();
        }
        synchronized (lock) {
          if (closed || mine != generation) return;
          meshes = built;
        }
        changed.run();
      });
    } catch (RuntimeException closedBuilder) {
      // The layer is closed.
    }
  }

  /// Drops the meshes and any build still running.
  void clear() {
    synchronized (lock) {
      if (closed) return;
      generation++;
      meshes = List.of();
    }
    changed.run();
  }

  List<TileMesh> meshes() {
    return meshes;
  }

  @Override
  public void close() {
    synchronized (lock) {
      closed = true;
      meshes = List.of();
    }
    builder.shutdownNow();
  }
}
