package org.assemblyengine.studio.workspace.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.workspace.command.ArchiveSelection.Checked;
import org.assemblyengine.studio.workspace.command.ArchiveSelection.Decision;
import org.assemblyengine.studio.workspace.command.ArchiveSelection.Eligibility;
import org.assemblyengine.studio.workspace.command.ArchiveSelection.Surface;
import org.assemblyengine.studio.workspace.command.AssetArchiveStore;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.GameAssets;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SceneAssetsTest {
  private static final String FIRST_REGISTRY = "a".repeat(64);
  private static final String SECOND_REGISTRY = "b".repeat(64);

  @TempDir Path temp;

  private final ThreadPoolExecutor worker =
      new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(16));
  private final List<SceneAssets> owners = new ArrayList<>();

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(() -> owners.forEach(SceneAssets::close));
    worker.shutdownNow();
    assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS));
    AssetArchiveStore.flushWrites().get(5, TimeUnit.SECONDS);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aPublishedReadCannotFinishTheCheckForANewerBlockList(boolean world) throws Exception {
    var site = PreviewTestHooks.textureScope(Files.createDirectory(temp.resolve("site")), world);
    var games = GameAssets.in(temp.resolve("config"));
    install(site, games, FIRST_REGISTRY, "1.20.1");
    var second = install(site, games, SECOND_REGISTRY, "1.21.1");
    if (world) {
      writeRegistry(SiteScope.legacy(site.root()), SECOND_REGISTRY, "1.20.1");
    }
    var published = new ArrayList<Optional<Path>>();

    SwingUtilities.invokeAndWait(() -> {
      var assets =
          new SceneAssets(
              site,
              CommandTestHooks.NO_ARCHIVE_STORE,
              games,
              () -> published.add(owners.getFirst().selected()),
              (setting, problem) -> {},
              worker,
              5000);
      owners.add(assets);
      assets.useRegistry(FIRST_REGISTRY);
      workerBarrier();
      assets.useRegistry(SECOND_REGISTRY.substring(0, 8));
      workerBarrier();
      assertTrue(assets.checking());
      assertTrue(assets.selected().isEmpty());
    });
    SwingUtilities.invokeAndWait(() -> {
      var assets = owners.getFirst();
      assertFalse(assets.checking());
      assertEquals(Optional.of(second), assets.selected());
      assertEquals(List.of(Optional.of(second)), published);
    });
  }

  @Test
  void clearingWinsOverAValidationAlreadyWaitingOnTheEventThreadAndSurvivesReopening()
      throws Exception {
    var site = Files.createDirectory(temp.resolve("site"));
    var games = GameAssets.in(temp.resolve("config"));
    var archive = install(SiteScope.legacy(site), games, FIRST_REGISTRY, "1.20.1");
    var store = new AssetArchiveStore(temp.resolve("config/site.txt"));
    SwingUtilities.invokeAndWait(() -> {
      var assets = open(site, store, games);
      assets.choose(archive);
      workerBarrier();
      assets.clear();
    });
    SwingUtilities.invokeAndWait(() -> {
      var first = owners.getFirst();
      assertTrue(first.selected().isEmpty());
      assertNull(first.validated());
      assertNull(first.checkProblem());
      first.close();
      open(site, store, games);
      workerBarrier();
    });
    SwingUtilities.invokeAndWait(() -> {
      var reopened = owners.getLast();
      reopened.useRegistry(FIRST_REGISTRY);
      assertFalse(reopened.checking());
      assertTrue(reopened.selected().isEmpty());
    });
    assertTrue(store.removed());
  }

  @Test
  void aSecondSiteCanBorrowAnInstalledArchiveAfterTheFirstSiteRemovedIt() throws Exception {
    var first = Files.createDirectory(temp.resolve("first"));
    var second = Files.createDirectory(temp.resolve("second"));
    var games = GameAssets.in(temp.resolve("config"));
    var known = install(SiteScope.legacy(second), games, FIRST_REGISTRY, "1.20.1");
    writeRegistry(SiteScope.legacy(first), FIRST_REGISTRY, "1.20.1");
    var firstStore = new AssetArchiveStore(temp.resolve("config/first.txt"));
    var secondStore = new AssetArchiveStore(temp.resolve("config/second.txt"));
    firstStore.clear();
    SwingUtilities.invokeAndWait(() -> {
      open(first, firstStore, games);
      open(second, secondStore, games);
      workerBarrier();
    });
    SwingUtilities.invokeAndWait(() -> {
      owners.forEach(assets -> assets.useRegistry(FIRST_REGISTRY));
      workerBarrier();
    });
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(owners.getFirst().selected().isEmpty());
      assertEquals(Optional.of(known), owners.getLast().selected());
      assertTrue(owners.getLast().renderArchive().isEmpty());
    });
    assertFalse(Files.exists(secondStore.file()));

    var result = new AtomicReference<Decision>();
    SwingUtilities.invokeAndWait(() -> {
      owners.getLast().pick(known, Surface.RENDER, null, result::set);
      workerBarrier();
    });
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(Eligibility.SHARED, result.get().eligibility());
      assertEquals(Optional.of(known), owners.getLast().renderArchive().map(Checked::path));
    });
    assertEquals(Optional.of(known), secondStore.read());
  }

  @Test
  void aRenderChoiceCanFinishWhileAQueuedPreviewSaveWaitsAndClearIsStillLast() throws Exception {
    var site = Files.createDirectory(temp.resolve("site"));
    var preview = archive("1.20.1");
    var render = archive("1.21.1");
    var store = new AssetArchiveStore(temp.resolve("config/site.txt"));
    SwingUtilities.invokeAndWait(() -> open(site, store, GameAssets.in(null)));
    var release = new CountDownLatch(1);
    var blocked = store.queueWrite(() -> awaitRelease(release));
    var accepted = new AtomicReference<Decision>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        var owner = owners.getFirst();
        owner.choose(preview);
        owner.pick(render, Surface.RENDER, null, accepted::set);
        workerBarrier();
      });
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(Eligibility.SHARED, accepted.get().eligibility());
        var owner = owners.getFirst();
        assertEquals(Optional.of(render), owner.renderArchive().map(Checked::path));
        assertFalse(blocked.isDone());
        owner.clear();
      });
      assertFalse(Files.exists(store.file()));
    } finally {
      release.countDown();
    }
    AssetArchiveStore.flushWrites().get(5, TimeUnit.SECONDS);
    assertTrue(store.removed());
  }

  @Test
  void clearingDiscardsARenderCheckEvenAfterTheWorkerHasPostedApproval() throws Exception {
    var site = Files.createDirectory(temp.resolve("site"));
    var archive = archive("1.20.1");
    var store = new AssetArchiveStore(temp.resolve("config/site.txt"));
    var result = new AtomicReference<Decision>();
    SwingUtilities.invokeAndWait(() -> {
      var owner = open(site, store, GameAssets.in(null));
      owner.pick(archive, Surface.RENDER, null, result::set);
      workerBarrier();
      owner.clear();
    });
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(Eligibility.REFUSED, result.get().eligibility());
      assertTrue(owners.getFirst().selected().isEmpty());
    });
    assertTrue(store.removed());
  }

  @Test
  void previewChecksNativePathsIndependentlyOfRenderArguments() throws Exception {
    var site = Files.createDirectory(temp.resolve("site"));
    var archive = archive("1.20.1");
    var nativeArchive =
        java.io.File.separatorChar == '\\'
            ? archive
            : Files.copy(archive, temp.resolve("Textures\\Blocks.zip"));
    var accepted = new AtomicReference<Decision>();
    SwingUtilities.invokeAndWait(() -> {
      var owner = open(site, CommandTestHooks.NO_ARCHIVE_STORE, GameAssets.in(null));
      owner.pick(nativeArchive, Surface.PREVIEW, null, accepted::set);
      workerBarrier();
    });
    SwingUtilities.invokeAndWait(() -> {
      var owner = owners.getFirst();
      assertEquals(Eligibility.SHARED, accepted.get().eligibility());
      assertEquals(Optional.of(nativeArchive), owner.selected());
      assertTrue(owner.renderArchive().isEmpty());
      owner.pick(nativeArchive, Surface.RENDER, null, accepted::set);
      assertEquals(Eligibility.REFUSED, accepted.get().eligibility());
      assertEquals(Optional.of(nativeArchive), owner.selected());
    });
  }

  @Test
  void closingTheOriginBeforeApprovalDiscardsThePendingChoice() throws Exception {
    var site = Files.createDirectory(temp.resolve("site"));
    var archive = archive("1.20.1");
    var store = new AssetArchiveStore(temp.resolve("config/site.txt"));
    var result = new AtomicReference<Decision>();
    SwingUtilities.invokeAndWait(() -> {
      var owner = open(site, store, GameAssets.in(null));
      var cancel = owner.pick(archive, Surface.RENDER, null, result::set);
      workerBarrier();
      cancel.run();
    });
    SwingUtilities.invokeAndWait(() -> {
      assertNull(result.get());
      assertTrue(owners.getFirst().selected().isEmpty());
    });
    assertFalse(Files.exists(store.file()));
  }

  @Test
  void restoresALegacyRelativeUntaggedChoiceWithoutWritingOrApplyingNewPickRules()
      throws Exception {
    var site = Files.createDirectory(temp.resolve("site"));
    var archive = site.resolve("legacy.zip");
    try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
      zip.putNextEntry(new ZipEntry("pack.mcmeta"));
      zip.write("{}".getBytes(StandardCharsets.UTF_8));
    }
    var store = new AssetArchiveStore(temp.resolve("choice.txt"));
    Files.writeString(store.file(), "legacy.zip\n");
    var savedAt = Files.getLastModifiedTime(store.file());
    SwingUtilities.invokeAndWait(() -> {
      var owner = open(site, store, GameAssets.in(null));
      owner.checkGameWith(() -> {
        throw new AssertionError("Restoring a preference is not a new choice");
      });
      workerBarrier();
    });
    SwingUtilities.invokeAndWait(() -> {
      var owner = owners.getFirst();
      assertEquals(Optional.of(archive), owner.selected());
      assertNull(owner.renderArchive().orElseThrow().game());
    });
    assertEquals(savedAt, Files.getLastModifiedTime(store.file()));
    assertEquals("legacy.zip\n", Files.readString(store.file()));
  }

  @Test
  void rechoosingAFileAtTheSamePathValidatesTheReplacement() throws Exception {
    var site = Files.createDirectory(temp.resolve("site"));
    var archive = archive("1.20.1");
    var replacement = archive("1.21.1");
    var result = new AtomicReference<Decision>();
    SwingUtilities.invokeAndWait(() -> {
      var owner = open(site, CommandTestHooks.NO_ARCHIVE_STORE, GameAssets.in(null));
      owner.pick(archive, Surface.RENDER, null, result::set);
      workerBarrier();
    });
    SwingUtilities.invokeAndWait(
        () -> assertEquals(Eligibility.SHARED, result.get().eligibility()));
    var prior = result.get().archive();
    assertTrue(prior.stillAvailable());
    Files.move(replacement, archive, StandardCopyOption.REPLACE_EXISTING);
    assertFalse(prior.stillAvailable());
    SwingUtilities.invokeAndWait(() -> {
      owners.getFirst().pick(archive, Surface.RENDER, null, result::set);
      workerBarrier();
    });
    SwingUtilities.invokeAndWait(() -> {
      var updated = owners.getFirst().validated();
      assertNotSame(prior, updated);
      assertEquals(archive, updated.path());
      assertEquals("1.21.1", updated.game());
    });
  }

  private static void awaitRelease(CountDownLatch release) throws IOException {
    try {
      if (!release.await(10, TimeUnit.SECONDS)) throw new IOException("Save was not released");
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IOException(interrupted);
    }
  }

  @Test
  void aTimedOutCheckSettlesOnceAndDoesNotTakeTheOldPathIntoTheScene() throws Exception {
    var site = Files.createDirectory(temp.resolve("site"));
    var archive = archive("1.20.1");
    var release = new CountDownLatch(1);
    var settled = new CountDownLatch(1);
    worker.execute(() -> {
      try {
        release.await();
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
      }
    });
    try {
      SwingUtilities.invokeAndWait(() -> {
        var assets =
            new SceneAssets(
                SiteScope.legacy(site),
                CommandTestHooks.NO_ARCHIVE_STORE,
                GameAssets.in(null),
                settled::countDown,
                (setting, problem) -> {},
                worker,
                50);
        owners.add(assets);
        assets.choose(archive);
      });
      assertTrue(settled.await(5, TimeUnit.SECONDS));
    } finally {
      release.countDown();
    }
    workerBarrier();
    SwingUtilities.invokeAndWait(() -> {
      var assets = owners.getFirst();
      assertFalse(assets.checking());
      assertNull(assets.validated());
      assertEquals(Optional.of(archive), assets.selected());
      assertEquals("The archive check timed out.", assets.checkProblem());
    });
  }

  private SceneAssets open(Path site, AssetArchiveStore store, GameAssets games) {
    var owner =
        new SceneAssets(
            SiteScope.legacy(site), store, games, () -> {}, (setting, problem) -> {}, worker, 5000);
    owners.add(owner);
    return owner;
  }

  /// The checks have queued their results, which the EDT cannot process until the current event
  /// returns. This makes the ordering independent of filesystem speed.
  private void workerBarrier() {
    var ran = new CountDownLatch(1);
    worker.execute(ran::countDown);
    try {
      assertTrue(ran.await(5, TimeUnit.SECONDS));
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new AssertionError(interrupted);
    }
  }

  private Path install(SiteScope site, GameAssets games, String registry, String game)
      throws Exception {
    var archive = archive(game);
    games.remember(game, archive);
    writeRegistry(site, registry, game);
    return archive;
  }

  private static void writeRegistry(SiteScope site, String digest, String game) throws Exception {
    var directory = Files.createDirectories(site.registryDirectory());
    Files.writeString(directory.resolve(digest + ".json"), "{\"game\":\"" + game + "\"}");
  }

  private Path archive(String game) throws Exception {
    var path = temp.resolve(game + ".zip");
    try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
      zip.putNextEntry(new ZipEntry("assembly-assets.json"));
      zip.write(("{\"game\":\"" + game + "\"}").getBytes(StandardCharsets.UTF_8));
    }
    return path;
  }
}
