package org.assemblyengine.studio.view3d;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.serve.SceneTile;
import org.jspecify.annotations.Nullable;

/// Writes every frame's time to a file named by the `studio.frameLog` system property, so a running
/// window can be measured the way the tile budget bench measures a headless one. Off unless the
/// property is set; it is a measuring aid, not a feature.
final class FrameLog implements RenderThread.Timing, AutoCloseable {
  private static final ThreadPoolExecutor WRITERS =
      new ThreadPoolExecutor(
          0,
          4,
          30,
          TimeUnit.SECONDS,
          new SynchronousQueue<>(),
          Thread.ofPlatform().daemon().name("studio-frame-log-", 0).factory());

  private final ArrayBlockingQueue<String> lines = new ArrayBlockingQueue<>(128);
  private volatile boolean closed;

  static @Nullable FrameLog fromProperty() {
    var path = System.getProperty("studio.frameLog");
    if (path == null || path.isBlank()) return null;
    var log = new FrameLog();
    try {
      WRITERS.execute(() -> log.write(path));
      return log;
    } catch (RejectedExecutionException busy) {
      return null;
    }
  }

  private void write(String name) {
    try {
      Path path = Path.of(name);
      if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) SceneTile.requireRegularFile(path);
      try (var out =
          Files.newBufferedWriter(
              path,
              StandardCharsets.UTF_8,
              StandardOpenOption.CREATE,
              StandardOpenOption.APPEND,
              LinkOption.NOFOLLOW_LINKS)) {
        while (!closed || !lines.isEmpty()) {
          var line = lines.poll(250, TimeUnit.MILLISECONDS);
          if (line == null) continue;
          out.write(line);
          out.newLine();
          out.flush();
        }
      }
    } catch (IOException | InvalidPathException | SecurityException unavailable) {
      // Optional diagnostics must not affect drawing.
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    } finally {
      closed = true;
      lines.clear();
    }
  }

  // The parts of the frame the next call to frame reports, which come first on the same thread.
  private RenderThread.@Nullable Parts parts;

  @Override
  public void parts(RenderThread.Parts next) {
    parts = next;
  }

  /// One line a frame: the time in milliseconds since the epoch, the nanoseconds the upload took
  /// and the whole frame, and then where it went: atlas, tiles, deletes, water sort, draw calls,
  /// readback, the GPU's opaque and translucent time, tiles and bytes sent, deletes, sorts, tiles
  /// drawn and the quads drawn, opaque then translucent.
  @Override
  public void frame(long syncNanos, long totalNanos) {
    if (closed || lines.remainingCapacity() == 0) return;
    var line = new StringBuilder();
    line.append(System.currentTimeMillis()).append(' ').append(syncNanos).append(' ');
    line.append(totalNanos);
    var p = parts;
    if (p != null) {
      for (long value :
          new long[] {
            p.atlas(),
            p.upload(),
            p.free(),
            p.sort(),
            p.draw(),
            p.read(),
            p.gpuOpaque(),
            p.gpuTranslucent(),
            p.uploads(),
            p.uploadBytes(),
            p.frees(),
            p.sorts(),
            p.tilesDrawn(),
            p.opaqueQuads(),
            p.translucentQuads()
          }) {
        line.append(' ').append(value);
      }
    }
    lines.offer(line.toString());
  }

  @Override
  public void close() {
    closed = true;
  }
}
