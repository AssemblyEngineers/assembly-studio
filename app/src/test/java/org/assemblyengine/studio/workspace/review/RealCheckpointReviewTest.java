package org.assemblyengine.studio.workspace.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.review.DesignChanges;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A checkpoint of a site with a block list and no world snapshot, read and restored with the
/// pinned Engine, before and after a world snapshot is chosen.
class RealCheckpointReviewTest {
  private static final Path ENGINE = TestEngine.runtime().resolve("ae");
  private static final String REGISTRY =
      "0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0";
  private static final String SNAPSHOT =
      "bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7";
  private static final Path DESIGN = Path.of("bay/floor.ae");
  private static final Path FIXTURE =
      TestEngine.projectRoot().resolve("app/src/test/resources/contracts/plan-directory/one-box");

  @TempDir Path temporary;

  @Test
  void aBlockListAloneLeavesAReviewableFileChange() throws Exception {
    assumeTrue(Files.isExecutable(ENGINE), "The pinned Engine runtime is required");
    var root = registryOnlySite();
    var site = DemoSite.openWorld(WorldServeFixture.scope(ENGINE, root).inspection());
    var engine = (LanguageServerSession) site.lsp();
    try (engine) {
      var before = Files.readString(root.resolve(DESIGN));
      chooseBlockList(engine, site, before);
      var checkpoints =
          new CheckpointReview(
              site,
              engine,
              inputs -> {
                throw new AssertionError("A block list alone cannot rebuild checkpoint cells");
              },
              () -> {});
      var store = temporary.resolve("checkpoints");
      var proposal = checkpoints.open(store).proposal();
      long saved = checkpoints.save(proposal);
      var after = before.replace("minecraft:stone", "minecraft:dirt");
      saveEdit(engine, root, after);
      proposal.compareCheckpoint();

      var review = checkpoints.read(proposal).review();
      assertEquals(saved, review.checkpoint());
      assertEquals(1, review.files().size());
      assertEquals(before, review.files().getFirst().before());
      assertEquals(after, review.files().getFirst().after());
      assertTrue(review.before().isEmpty());
      assertTrue(review.after().isEmpty());
      assertTrue(review.design().isEmpty());
      var unread = review.afterUnread().orElseThrow();
      assertTrue(unread.detail().contains("no_design"), unread::detail);
      assertFalse(review.designNote().contains("couldn’t read"), review::designNote);
      assertTrue(review.designNote().contains("world snapshot"), review::designNote);
      assertTrue(review.beforeUnread().orElseThrow().reason().contains("world snapshot"));

      var restored = checkpoints.reject(proposal, proposal.pendingReject());
      assertEquals(saved, restored.applied().source().id());
      assertEquals(before, Files.readString(root.resolve(DESIGN)));
      var reopened = checkpoints.open(store).proposal();
      var backup = reopened.pendingRecovery(restored.backup());
      checkpoints.recover(reopened, backup);
      assertEquals(after, Files.readString(root.resolve(DESIGN)));
    }
  }

  @Test
  void choosingASnapshotRebuildsBeforeFromTheCheckpointRevision() throws Exception {
    assumeTrue(Files.isExecutable(ENGINE), "The pinned Engine runtime is required");
    var root = registryOnlySite();
    var site = DemoSite.openWorld(WorldServeFixture.scope(ENGINE, root).inspection());
    var engine = (LanguageServerSession) site.lsp();
    var changed = new Semaphore(0);
    var held = new HeldSceneRequest(engine);
    var checkpoints =
        new CheckpointReview(
            site,
            held.server(),
            inputs -> {
              var second = new LanguageServerSession();
              new SiteScope(site).connect(second, Engine.of(ENGINE));
              return second;
            },
            changed::release);
    try (engine) {
      var before = Files.readString(root.resolve(DESIGN));
      chooseBlockList(engine, site, before);
      var proposal = checkpoints.open(temporary.resolve("checkpoints")).proposal();
      long saved = checkpoints.save(proposal);
      var after = before.replace("minecraft:stone", "minecraft:dirt");
      saveEdit(engine, root, after);
      proposal.compareCheckpoint();
      var fileOnly = checkpoints.read(proposal).review();
      assertTrue(fileOnly.afterUnread().orElseThrow().detail().contains("no_design"));
      assertEquals(after, fileOnly.files().getFirst().after());

      var unsubscribe = engine.onChange(changed::release);
      try {
        var selected = selectSnapshotDuringRead(root, engine, held, checkpoints, proposal);
        var ready = awaitCompared(checkpoints, proposal, changed);
        assertEquals(selected, ready.compile().orElseThrow().snapshot());
        assertRebuiltComparison(saved, fileOnly, ready.review());
      } finally {
        unsubscribe.run();
      }
      assertEquals(after, Files.readString(root.resolve(DESIGN)));
    } finally {
      checkpoints.closeCells();
    }
  }

  private static String selectSnapshotDuringRead(
      Path root,
      LanguageServerSession engine,
      HeldSceneRequest held,
      CheckpointReview checkpoints,
      Proposal proposal)
      throws Exception {
    try (var worker = Executors.newSingleThreadExecutor()) {
      held.enabled().set(true);
      var inFlight = worker.submit(() -> checkpoints.read(proposal));
      try {
        var previous = held.requested.get(30, TimeUnit.SECONDS);
        var snapshotFile = Path.of("snapshots", SNAPSHOT + ".json");
        Files.createDirectories(root.resolve(".ae-world/snapshots"));
        Files.copy(
            FIXTURE.resolve(".ae").resolve(snapshotFile),
            root.resolve(".ae-world").resolve(snapshotFile));
        engine
            .setContext(LanguageContext.Change.select(SNAPSHOT), LanguageContext.Change.KEEP)
            .get(30, TimeUnit.SECONDS);
        EngineWaits.await(
            engine,
            () ->
                engine.designCurrent()
                    && engine.checkedWithChosenInputs()
                    && engine
                        .elementsSnapshot()
                        .filter(snapshot -> !snapshot.equals(previous))
                        .isPresent(),
            "the saved edit to bind with the new world snapshot");
        var selected = engine.elementsSnapshot().orElseThrow();
        assertNotEquals(previous, selected);
        held.release.complete(null);

        var replaced = inFlight.get(30, TimeUnit.SECONDS);
        assertTrue(replaced.compile().isPresent(), replaced.review()::designNote);
        assertEquals(selected, replaced.compile().orElseThrow().snapshot());
        assertTrue(replaced.review().afterUnread().isEmpty());
        return selected;
      } finally {
        held.release.complete(null);
      }
    }
  }

  private static CheckpointReview.Read awaitCompared(
      CheckpointReview checkpoints, Proposal proposal, Semaphore changed) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (true) {
      changed.drainPermits();
      var read = checkpoints.read(proposal);
      var review = read.review();
      if (review.beforeReadAgain() && read.compile().isPresent()) return read;
      assertTrue(review.afterUnread().isEmpty(), () -> review.afterUnread().toString());
      assertTrue(
          review.beforeAgain().stream().noneMatch(Review.Again::retry),
          () -> review.beforeAgain().toString());
      assertTrue(
          changed.tryAcquire(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS),
          () -> review.designNote() + " " + review.beforeAgain());
    }
  }

  private static void assertRebuiltComparison(long saved, Review fileOnly, Review compared) {
    assertEquals(saved, compared.checkpoint());
    assertEquals(fileOnly.compared(), compared.compared());
    assertEquals("minecraft:stone", compared.before().orElseThrow().runs().getFirst().block());
    assertEquals("minecraft:dirt", compared.after().orElseThrow().runs().getFirst().block());
    assertEquals(DesignChanges.Outcome.COMPARED, compared.design().orElseThrow().outcome());
  }

  /// Holds the request before it reaches ae serve so the Engine sees it after the next binding.
  private record HeldSceneRequest(
      LanguageServer engine,
      CompletableFuture<String> requested,
      CompletableFuture<Void> release,
      AtomicBoolean enabled) {
    HeldSceneRequest(LanguageServer engine) {
      this(engine, new CompletableFuture<>(), new CompletableFuture<>(), new AtomicBoolean());
    }

    LanguageServer server() {
      return (LanguageServer)
          Proxy.newProxyInstance(
              LanguageServer.class.getClassLoader(),
              new Class<?>[] {LanguageServer.class},
              this::invoke);
    }

    private Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
      if (method.getName().equals("request")
          && "ae/scene/designCells".equals(args[0])
          && args[1] instanceof Map<?, ?> params
          && params.get("compile") instanceof String compile
          && enabled.compareAndSet(true, false)) {
        requested.complete(compile);
        return release.thenCompose(ignored -> {
          try {
            return (CompletableFuture<?>) call(method, args);
          } catch (Throwable failure) {
            throw new CompletionException(failure);
          }
        });
      }
      return call(method, args);
    }

    private Object call(Method method, Object[] args) throws Throwable {
      try {
        return method.invoke(engine, args);
      } catch (InvocationTargetException failure) {
        throw failure.getCause();
      }
    }
  }

  private static void chooseBlockList(LanguageServerSession engine, DemoSite site, String text)
      throws Exception {
    new SiteScope(site).connect(engine, Engine.of(ENGINE));
    EngineWaits.awaitResponsive(engine, 30);
    selectBlockList(engine);
    engine.openDocument(DESIGN, text);
    EngineWaits.await(
        engine,
        () -> engine.designCurrent() && engine.checkedWithChosenInputs(),
        "the check with the block list and no world snapshot");
  }

  private static void selectBlockList(LanguageServerSession engine) throws Exception {
    engine
        .setContext(LanguageContext.Change.KEEP, LanguageContext.Change.select(REGISTRY))
        .get(30, TimeUnit.SECONDS);
  }

  private static void saveEdit(LanguageServerSession engine, Path root, String after)
      throws Exception {
    if (!after.contains("minecraft:dirt")) fail("The fixture did not contain the expected block");
    Files.writeString(root.resolve(DESIGN), after);
    engine.changeDocument(DESIGN, after);
    engine.watchedFileChanged(DESIGN, LanguageServer.FileEvent.CHANGED);
    EngineWaits.await(engine, engine::designCurrent, "the check of the saved edit");
  }

  private Path registryOnlySite() throws Exception {
    var root = Files.createDirectory(temporary.resolve("site"));
    Files.copy(FIXTURE.resolve("site.ae"), root.resolve("site.ae"));
    Files.copy(FIXTURE.resolve(DESIGN.getFileName()), root.resolve(DESIGN.getFileName()));
    Files.writeString(root.resolve("ae.lock"), "{\"components\":{},\"libraries\":{}}\n");
    copyInput(root, Path.of(".ae", "registry", REGISTRY + ".json"));
    return WorldServeFixture.convert(ENGINE, root);
  }

  private static void copyInput(Path root, Path input) throws Exception {
    Files.createDirectories(root.resolve(input).getParent());
    Files.copy(FIXTURE.resolve(input), root.resolve(input));
  }
}
