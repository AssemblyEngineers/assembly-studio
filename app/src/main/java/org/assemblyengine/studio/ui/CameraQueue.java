package org.assemblyengine.studio.ui;

import java.util.Objects;
import java.util.function.BiConsumer;
import org.assemblyengine.studio.artifacts.RenderInspection.Camera;
import org.jspecify.annotations.Nullable;

/// Keeps rapid camera moves (key repeat, a drag) down to one render running and one waiting.
///
/// Every render is a whole `ae render` run, so a move that arrives while one is running does not
/// start another. It replaces what is waiting. When the running render ends, the waiting camera
/// starts only if it differs from what was just drawn. Each start carries a ticket, and [#finished]
/// says whether that ticket is still the current one, so a result that arrives after the selection
/// changed is dropped instead of replacing a newer picture.
///
/// All methods run on the event thread.
final class CameraQueue {
  private final BiConsumer<Camera, Long> starter;
  private long ticket;
  private @Nullable Camera running;
  private @Nullable Camera pending;

  /// @param starter begins one render of the camera under the given ticket
  CameraQueue(BiConsumer<Camera, Long> starter) {
    this.starter = Objects.requireNonNull(starter);
  }

  boolean busy() {
    return running != null;
  }

  /// The newest camera asked for, whether it is waiting, running or drawn, or null when none is.
  @Nullable Camera newest() {
    return pending != null ? pending : running;
  }

  /// Asks for a render of `camera`: starts it when nothing runs, otherwise makes it the one that
  /// waits.
  void request(Camera camera) {
    Objects.requireNonNull(camera);
    if (running == null) start(camera);
    else pending = camera;
  }

  /// Reports that the render started under `ticket` ended.
  ///
  /// @param succeeded whether it drew its camera. After a failure the waiting camera is dropped,
  ///   because the same run would most likely fail again.
  /// @return whether its result is current. A stale ticket changes nothing and is not current.
  boolean finished(long ticket, boolean succeeded) {
    if (ticket != this.ticket || running == null) return false;
    var drawn = running;
    running = null;
    var next = pending;
    pending = null;
    if (succeeded && next != null && !next.equals(drawn)) start(next);
    return true;
  }

  /// Drops what waits and retires the running render, whose result is then stale.
  void cancel() {
    ++ticket;
    running = null;
    pending = null;
  }

  private void start(Camera camera) {
    running = camera;
    starter.accept(camera, ++ticket);
  }
}
