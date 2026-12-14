package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.schematic.SchematicView.Mode;
import org.assemblyengine.studio.serve.SceneClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PreviewHeartbeatTest {
  @TempDir Path site;

  @Test
  void closingTwoRenderersDoesNotWaitForTheirSceneReaders() throws Exception {
    var entered = new CountDownLatch(2);
    var release = new CountDownLatch(1);
    var startupFailure = new AtomicReference<Throwable>();
    var source =
        source(() -> {
          entered.countDown();
          try {
            release.await();
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          }
          return null;
        });
    var sink =
        new RenderThread.Sink() {
          @Override
          public void frame(RenderThread.Frame frame) {}

          @Override
          public void failed(Throwable cause) {
            startupFailure.set(cause);
          }
        };
    var params =
        new RenderThread.Params(
            Camera.initial(), RenderThread.NO_CUT, 32, 32, 1, 0, 0, 0, 0, List.of());
    var before = new RenderThread(source, params, sink);
    var after = new RenderThread(source, params, sink);
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS), () -> "Headless CGL: " + startupFailure.get());
      edt(() -> {
        assertFalse(before.requestStop().isDone());
        assertFalse(after.requestStop().isDone());
      });
      edt(() -> assertTrue(SwingUtilities.isEventDispatchThread()));
    } finally {
      release.countDown();
      before.requestStop().get(5, TimeUnit.SECONDS);
      after.requestStop().get(5, TimeUnit.SECONDS);
    }
  }

  @Test
  void openingDiagnosticLogOrDesignCellsOnAFifoDoesNotBlockTheEdt() throws Exception {
    var fifo = makeFifo("frame-log");
    String previous = System.getProperty("studio.frameLog");
    System.setProperty("studio.frameLog", fifo.toString());
    try {
      edt(() -> {
        var log = FrameLog.fromProperty();
        assertNotNull(log);
        log.frame(1, 2);
        log.close();
      });
      String path = ".ae/scene/cells/" + "a".repeat(64) + ".json";
      makeFifo(path);
      var cells = new SceneClient.DesignCells(false, "compile", path, 0, false, java.util.Map.of());
      var read = new AtomicReference<CompletableFuture<?>>();
      edt(() -> read.set(cells.load(site)));
      edt(() -> assertTrue(SwingUtilities.isEventDispatchThread()));
      var failure =
          assertThrows(ExecutionException.class, () -> read.get().get(2, TimeUnit.SECONDS));
      assertTrue(failure.getCause().getMessage().contains("Not a regular file"));
    } finally {
      if (previous == null) System.clearProperty("studio.frameLog");
      else System.setProperty("studio.frameLog", previous);
    }
  }

  @Test
  void aGatedSliceFailurePublishesToTheEdtWithoutBlockingIt() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var failure = new CompletableFuture<Throwable>();
    var source =
        source(() -> {
          entered.countDown();
          try {
            if (!release.await(5, TimeUnit.SECONDS))
              throw new AssertionError("Projection not released");
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          }
          throw new IllegalStateException("The atlas was unavailable.");
        });
    try (var slices =
        new WorldSlices(
            source,
            patches -> {},
            cause -> {
              if (SwingUtilities.isEventDispatchThread()) failure.complete(cause);
            })) {
      edt(() -> slices.show(new WorldSlices.Cut(Mode.PLAN, 1, 0)));
      assertTrue(entered.await(2, TimeUnit.SECONDS));
      try {
        edt(() -> assertFalse(failure.isDone()));
      } finally {
        release.countDown();
      }
      assertInstanceOf(IllegalStateException.class, failure.get(2, TimeUnit.SECONDS));
      edt(() -> assertTrue(SwingUtilities.isEventDispatchThread()));
    } finally {
      release.countDown();
    }
  }

  private Path makeFifo(String path) throws Exception {
    Path fifo = site.resolve(path);
    Files.createDirectories(fifo.getParent());
    var process = new ProcessBuilder("mkfifo", fifo.toString()).start();
    assertTrue(process.waitFor(2, TimeUnit.SECONDS));
    assertEquals(0, process.exitValue());
    return fifo;
  }

  private static SceneSource source(Supplier<TextureAtlas> atlas) {
    return new SceneSource() {
      private final List<TileMesh> terrain = List.of(WorldSlicesTest.terrain());

      @Override
      public TextureAtlas atlas() {
        return atlas.get();
      }

      @Override
      public List<TileMesh> meshes() {
        return terrain;
      }

      @Override
      public void onChange(Runnable listener) {}
    };
  }

  private static void edt(Runnable action) throws Exception {
    var pulse = new FutureTask<>(action, null);
    SwingUtilities.invokeLater(pulse);
    pulse.get(2, TimeUnit.SECONDS);
  }
}
