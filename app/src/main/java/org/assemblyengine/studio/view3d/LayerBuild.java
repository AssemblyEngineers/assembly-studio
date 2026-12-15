package org.assemblyengine.studio.view3d;

import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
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
  private final Executor publishOn;
  private final Object lock = new Object();
  // Written under lock, read with none: the render thread asks for the meshes every frame.
  private volatile State state = State.EMPTY;
  // Generation is guarded by lock. Only close writes closed.
  private long generation;
  private volatile boolean closed;

  private record State(List<TileMesh> meshes, boolean building) {
    static final State EMPTY = new State(List.of(), false);
    static final State BUILDING = new State(List.of(), true);
  }

  /// @param name the builder thread's name
  /// @param changed called, on no particular thread, when the meshes change
  LayerBuild(String name, Runnable changed) {
    this(name, changed, Runnable::run);
  }

  /// A pickable layer publishes on the event thread so no click can run between installation and
  /// the scene-change notification. If the renderer reads the new meshes early, that draw still
  /// carries the preceding scene revision and cannot authorize a click.
  LayerBuild(String name, Runnable changed, Executor publishOn) {
    this.changed = changed;
    this.publishOn = publishOn;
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
      state = State.BUILDING;
    }
    changed.run();
    try {
      builder.execute(() -> build(mine, work));
    } catch (RejectedExecutionException closedBuilder) {
      // Close has already retired the request.
    }
  }

  private void build(long mine, Supplier<List<TileMesh>> work) {
    synchronized (lock) {
      if (closed || mine != generation) return;
    }
    var result = new State(buildMeshes(work), false);
    publishOn.execute(() -> publish(mine, result));
  }

  private static List<TileMesh> buildMeshes(Supplier<List<TileMesh>> work) {
    try {
      return work.get();
    } catch (RuntimeException failed) {
      // A failed build leaves the layer empty and lets clicks use the rest of the next frame.
      return List.of();
    }
  }

  private void publish(long mine, State result) {
    synchronized (lock) {
      if (closed || mine != generation) return;
      state = result;
    }
    changed.run();
  }

  /// Drops the meshes and any build still running.
  void clear() {
    synchronized (lock) {
      if (closed) return;
      generation++;
      state = State.EMPTY;
    }
    changed.run();
  }

  List<TileMesh> meshes() {
    return state.meshes();
  }

  boolean isBuilding() {
    return state.building();
  }

  boolean isClosed() {
    return closed;
  }

  @Override
  public void close() {
    synchronized (lock) {
      closed = true;
      state = State.EMPTY;
    }
    builder.shutdownNow();
  }
}
