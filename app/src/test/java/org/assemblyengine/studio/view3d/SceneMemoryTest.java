package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.assemblyengine.studio.ThreadErrorGuard;
import org.assemblyengine.studio.demo.DemoScene;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.junit.jupiter.api.Test;

/// Direct memory is the one resource the garbage collector does not see coming, so a scene that is
/// finished with must give its meshes back, and a scene that runs out must say so.
class SceneMemoryTest {
  private static final Path SITE =
      Path.of(System.getProperty("studio.root", ".")).resolve("demo/sites/neotrains-east");
  private static final long WAIT_SECONDS = 60;

  private static long direct() {
    return ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class).stream()
        .filter(pool -> pool.getName().equals("direct"))
        .mapToLong(BufferPoolMXBean::getMemoryUsed)
        .sum();
  }

  /// Collects until the direct memory in use is at most `limit`, which the cleaners of freed
  /// buffers bring about after a collection, and returns what is in use.
  private static long settle(long limit) throws InterruptedException {
    long used = direct();
    for (int i = 0; i < 50 && used > limit; i++) {
      System.gc();
      Thread.sleep(100);
      used = direct();
    }
    return used;
  }

  private static RecordedScene scene() {
    var serve = new RecordedServe(DemoScene.recordings(SITE));
    return new RecordedScene(
        new SceneClient(serve), serve.siteRoot(), DemoScene.requests(), Optional.empty());
  }

  @Test
  void directMemoryReturnsAfterScenesAreClosedEvenWhileTheyAreStillReferenced() throws Exception {
    long before = settle(0);
    var scenes = new ArrayList<RecordedScene>();
    long held = 0;
    for (int i = 0; i < 4; i++) {
      var scene = scene();
      scene.loaded().get(WAIT_SECONDS, TimeUnit.SECONDS);
      for (var mesh : scene.meshes()) held += mesh.vertices().capacity();
      scenes.add(scene);
    }
    assertTrue(direct() >= before + held, "the scenes hold their meshes while they are open");
    assertTrue(held > 20_000_000, "four demo scenes are a lot of vertices: " + held);

    // The list still refers to every scene: only close lets the memory go.
    for (var scene : scenes) scene.close();
    for (var scene : scenes) assertTrue(scene.meshes().isEmpty());
    long after = settle(before + 4_000_000);
    assertTrue(
        after <= before + 4_000_000,
        "direct memory was " + before + " before, " + after + " after closing, " + held + " held");
    assertEquals(4, scenes.size());
  }

  @Test
  void aSceneClosedWhileLoadingEndsAndKeepsNothing() throws Exception {
    var scene = scene();
    scene.close();
    // It ends one way or the other, and holds nothing either way.
    try {
      scene.loaded().get(WAIT_SECONDS, TimeUnit.SECONDS);
    } catch (CancellationException cancelled) {
      assertTrue(scene.loaded().isCancelled());
    } catch (ExecutionException interrupted) {
      assertInstanceOf(InterruptedException.class, interrupted.getCause());
    }
    assertTrue(scene.meshes().isEmpty());
    scene.close();
  }

  /// A channel whose first request runs out of memory, as a tile of a big region does.
  private static final class Exhausted implements ServeChannel {
    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      throw new OutOfMemoryError("simulated exhaustion (test of the failure path)");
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

  @Test
  void aSceneThatExhaustsMemoryFailsLoudlyInsteadOfNeverFinishing() throws Exception {
    ThreadErrorGuard.forgive("test of the failure path");
    var told = new CopyOnWriteArrayList<Throwable>();
    var scene =
        new RecordedScene(
            new SceneClient(new Exhausted()), SITE, DemoScene.requests(), Optional.empty());
    scene.onFailure(told::add);

    var failure =
        assertThrows(
            ExecutionException.class, () -> scene.loaded().get(WAIT_SECONDS, TimeUnit.SECONDS));
    assertInstanceOf(OutOfMemoryError.class, failure.getCause());
    var replayed = new CompletableFuture<Throwable>();
    scene.onFailure(replayed::complete);
    assertInstanceOf(OutOfMemoryError.class, replayed.get(WAIT_SECONDS, TimeUnit.SECONDS));
    for (var cause : told) assertInstanceOf(OutOfMemoryError.class, cause);
  }
}
