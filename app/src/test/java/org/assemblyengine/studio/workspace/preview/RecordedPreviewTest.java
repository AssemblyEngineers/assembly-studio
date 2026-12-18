package org.assemblyengine.studio.workspace.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoScene;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.view3d.RecordedScene;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.TileStreamer.PreviewProgress;
import org.junit.jupiter.api.Test;

/// The recorded demo's scene keeps one load at a time, and an answer reaches the preview only for
/// the scene still on show in an open window.
class RecordedPreviewTest {
  private static final Path SITE =
      Path.of(System.getProperty("studio.root", ".")).resolve("demo/sites/neotrains-east");
  private static final String LOADING = "Loading the recorded preview…";
  private static final String FAILED = "Studio couldn’t load the recorded preview.";
  private static final String CANCELLED = "Recorded preview loading cancelled.";

  /// A channel that answers every request with `answer`, or never when it is null.
  private record Channel(Supplier<CompletableFuture<Object>> answer) implements ServeChannel {
    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      return answer.get();
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
      return false;
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      return () -> {};
    }
  }

  private static final Channel NEVER = new Channel(CompletableFuture::new);
  private static final Channel FAILING =
      new Channel(() -> CompletableFuture.failedFuture(new IllegalStateException("no tiles")));

  /// Opens scenes over `channel`, keeping each one, and the progress the preview was told.
  private static final class Harness {
    final List<RecordedScene> opened = new CopyOnWriteArrayList<>();
    final List<PreviewProgress> told = new CopyOnWriteArrayList<>();
    final SwitchingScene source = new SwitchingScene(null);
    final RecordedPreview preview;

    Harness(Channel channel) {
      preview =
          new RecordedPreview(
              () -> {
                var scene =
                    new RecordedScene(
                        new SceneClient(channel), SITE, DemoScene.requests(), Optional.empty());
                opened.add(scene);
                return scene;
              },
              source,
              told::add);
    }

    PreviewProgress last() {
      return told.getLast();
    }

    /// Waits until the preview has been told `message`.
    void await(String message) throws Exception {
      await(message, 0);
    }

    /// Waits until the preview has been told `message` at or after position `from`.
    void await(String message, int from) throws Exception {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
      // The list's stream reads one snapshot, so the event thread can keep adding to it.
      while (told.stream().skip(from).noneMatch(p -> p != null && message.equals(p.message()))) {
        assertTrue(System.nanoTime() < deadline, () -> "never told " + message + ": " + told);
        SwingUtilities.invokeAndWait(() -> {});
      }
    }

    void close() throws Exception {
      SwingUtilities.invokeAndWait(preview::close);
      for (var scene : opened) scene.close();
    }
  }

  @Test
  void aLoadThatFailsSaysSoAndLoadsAgainOnRetry() throws Exception {
    var harness = new Harness(FAILING);
    try {
      SwingUtilities.invokeAndWait(harness.preview::load);
      assertEquals(LOADING, harness.told.getFirst().message());
      harness.await(FAILED);
      var failed = harness.last();
      assertNotNull(failed.retry());
      assertNull(failed.stop());

      // The retried load fails on a loader thread, and its answer can reach the event thread
      // before this thread reads the progress. Check what the retry itself said first.
      int before = harness.told.size();
      SwingUtilities.invokeAndWait(failed.retry()::run);
      assertEquals(2, harness.opened.size());
      assertEquals(LOADING, harness.told.get(before).message());
      harness.await(FAILED, before + 1);
    } finally {
      harness.close();
    }
  }

  @Test
  void stoppingALoadClosesItsSceneAndOffersToLoadAgain() throws Exception {
    var harness = new Harness(NEVER);
    try {
      SwingUtilities.invokeAndWait(harness.preview::load);
      var loading = harness.last();
      SwingUtilities.invokeAndWait(loading.stop()::run);

      var scene = harness.opened.getFirst();
      assertTrue(scene.loaded().isCancelled(), "stopping closes the scene");
      assertEquals(CANCELLED, harness.last().message());
      assertNotNull(harness.last().retry());
      // The stopped load ends, which the preview is not told about.
      SwingUtilities.invokeAndWait(() -> {});
      assertEquals(CANCELLED, harness.last().message());
    } finally {
      harness.close();
    }
  }

  @Test
  void aNewerLoadIsNotToldWhatBecameOfTheOneBefore() throws Exception {
    var harness = new Harness(NEVER);
    try {
      SwingUtilities.invokeAndWait(harness.preview::load);
      SwingUtilities.invokeAndWait(harness.preview::load);
      assertTrue(harness.opened.getFirst().loaded().isCancelled(), "the first scene is closed");
      SwingUtilities.invokeAndWait(() -> {});

      assertEquals(List.of(LOADING, LOADING), messages(harness));
    } finally {
      harness.close();
    }
  }

  @Test
  void aLoadThatEndsAfterTheWindowClosedChangesNothing() throws Exception {
    var harness = new Harness(NEVER);
    SwingUtilities.invokeAndWait(harness.preview::load);
    harness.close();
    SwingUtilities.invokeAndWait(() -> {});

    assertTrue(harness.opened.getFirst().loaded().isCancelled(), "closing closes the scene");
    assertEquals(List.of(LOADING), messages(harness));
    SwingUtilities.invokeAndWait(harness.preview::load);
    assertEquals(1, harness.opened.size(), "a closed preview loads nothing");
  }

  private static List<String> messages(Harness harness) {
    return harness.told.stream().map(p -> p == null ? null : p.message()).toList();
  }
}
