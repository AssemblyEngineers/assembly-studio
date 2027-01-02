package org.assemblyengine.studio.workspace.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.beans.PropertyChangeEvent;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.view3d.Bounds;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.Coordinates;
import org.assemblyengine.studio.view3d.DesignLayer;
import org.assemblyengine.studio.view3d.Ray;
import org.assemblyengine.studio.view3d.SceneSource;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.TestScene;
import org.assemblyengine.studio.view3d.TextureAtlas;
import org.assemblyengine.studio.view3d.TileMesh;
import org.assemblyengine.studio.view3d.TileStreamer;
import org.assemblyengine.studio.view3d.VertexLayout;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.View3dPaneTest;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.view3d.WorldCellPick;
import org.assemblyengine.studio.workspace.WorkspaceModesTest;
import org.assemblyengine.studio.workspace.command.AssetArchiveStore;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.GameAssets;
import org.assemblyengine.studio.workspace.site.SnapshotExtent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/// The local 3D scene: the reasons it gives for an empty view, the streamer it makes and replaces,
/// and the camera it frames, against a stand-in for `ae serve` that answers tile requests with one
/// real tile file.
class LocalSceneTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final String TILE_KEY =
      "b427550bfcd0b3c0509d147bd023af44f7434766b8bd85a63de3e4c6528ac2cb";
  private static final String UNTEXTURED_KEY = "0".repeat(64);
  private static final String CONFORMANCE_ASSETS =
      "sha256:5bfeac6b3091e878888dc76a9d6ba78ac96998845f80141e872b24f561524db5";
  private static final Path ARCHIVE =
      ROOT.resolve(
          "app/src/test/resources/org/assemblyengine/studio/view3d/scene-tiles/assets.zip");
  // Chunks 640 to 647 and 320 to 327, so blocks 10240 to 10367 and 5120 to 5247: far from where the
  // camera starts, so a request made before framing would be seen.
  private static final String SNAPSHOT = "aa11";
  private static final String SNAPSHOT_HEAD =
      "{\"box\":{\"count_x\":8,\"count_z\":8,\"cx\":640,\"cz\":320},\"chunks\":[]}";
  private static final double CENTER_X = 10304;
  private static final double CENTER_Z = 5184;
  // The engine has world tiles only where the snapshot has chunks, so the streamer asks for none
  // beyond them. The stand-in serves ground anywhere, and a test whose camera goes beyond the
  // snapshot above is given this one instead: the same middle, with blocks from 0 to 20,607 and
  // from -5,120 to 15,487, so the places it goes are ones the snapshot holds.
  private static final String WIDE_HEAD =
      "{\"box\":{\"count_x\":1288,\"count_z\":1288,\"cx\":0,\"cz\":-320},\"chunks\":[]}";
  // Chunks 0 to 7 each way, which hold the one tile at the origin some tests draw.
  private static final String ORIGIN_HEAD =
      "{\"box\":{\"count_x\":8,\"count_z\":8,\"cx\":0,\"cz\":0},\"chunks\":[]}";
  private String snapshotHead = SNAPSHOT_HEAD;

  @TempDir Path temp;

  private final AtomicReference<LanguageServer.State> state =
      new AtomicReference<>(LanguageServer.State.READY);
  private final AtomicReference<LanguageContext> context = new AtomicReference<>();
  private final AtomicReference<List<LanguageServer.Element>> elements =
      new AtomicReference<>(List.of());
  private final AtomicBoolean elementsStale = new AtomicBoolean();
  private final AtomicBoolean restartCanHelp = new AtomicBoolean(true);
  private final LanguageServer lsp =
      server(state, context, elements, elementsStale, restartCanHelp);
  private final SceneChannel channel = new SceneChannel();
  private final List<TileStreamer> made = new CopyOnWriteArrayList<>();
  // The bytes of the cache of the streamers made, or 0 for the usual.
  private long budget;
  // How long the camera must be still before the scene tells the streamer where it is.
  private int pauseMillis = 20;
  private final List<Optional<Path>> openedArchives = new CopyOnWriteArrayList<>();
  private GameAssets games = GameAssets.in(null);
  private final List<LocalScene> scenes = new ArrayList<>();
  private Path site;
  private View3dPane pane;
  private LocalScene scene;

  @AfterEach
  void closeEverything() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      for (var open : scenes) open.close();
      if (pane != null) pane.close();
    });
    for (var streamer : made) streamer.close();
  }

  // ---- the reasons, in order ----

  @Test
  void theFirstMissingThingIsTheReasonAndNamesTheActionThatSuppliesIt() throws Exception {
    Files.writeString(temp.resolve("assets.zip"), "not read here");
    var archive = Optional.of(temp.resolve("assets.zip"));

    state.set(LanguageServer.State.UNAVAILABLE);
    var none = LocalScene.Gate.of(lsp, Optional.empty());
    assertEquals(LocalScene.Kind.NO_SERVICE, none.kind());
    // No engine was ever started, so the sentence names the button beside it, Choose engine….
    assertEquals("Choose an engine to draw this site.", none.text());

    // A stopped service is as missing as one never connected, even with the rest chosen.
    state.set(LanguageServer.State.STOPPED);
    context.set(selected(SNAPSHOT));
    assertEquals(LocalScene.Kind.NO_SERVICE, LocalScene.Gate.of(lsp, archive).kind());

    state.set(LanguageServer.State.READY);
    context.set(null);
    var noSnapshot = LocalScene.Gate.of(lsp, archive);
    assertEquals(LocalScene.Kind.NO_SNAPSHOT, noSnapshot.kind());
    assertTrue(noSnapshot.text().contains("Fetch a world snapshot"), noSnapshot.text());

    // A registry alone does not draw a world.
    context.set(new LanguageContext(1, null, new LanguageContext.Input("ff", "client")));
    assertEquals(LocalScene.Kind.NO_SNAPSHOT, LocalScene.Gate.of(lsp, archive).kind());

    context.set(selected(SNAPSHOT));
    var noArchive = LocalScene.Gate.of(lsp, Optional.empty());
    assertEquals(LocalScene.Kind.READY, noArchive.kind());
    assertEquals(Optional.empty(), noArchive.archive());

    // Gate receives only the archive snapshot that background validation accepted.

    var ready = LocalScene.Gate.of(lsp, archive);
    assertEquals(LocalScene.Kind.READY, ready.kind());
    assertEquals(SNAPSHOT, ready.snapshot());
    assertEquals(archive, ready.archive());
  }

  @Test
  void theEmptyStateShowsTheReasonAndNoStreamerIsMade() throws Exception {
    state.set(LanguageServer.State.UNAVAILABLE);
    start(Optional.empty());
    assertTrue(paneTexts().contains("No engine chosen"), paneTexts().toString());

    state.set(LanguageServer.State.READY);
    SwingUtilities.invokeAndWait(scene::reconcile);
    assertTrue(paneTexts().contains("No world snapshot yet"), paneTexts().toString());

    assertTrue(made.isEmpty(), "no streamer until the engine accepts a snapshot");
    context.set(selected(SNAPSHOT));
    SwingUtilities.invokeAndWait(scene::reconcile);
    assertEquals(1, made.size(), "an archive is not required to create the scene");
    await(() -> paneTexts().contains("Untextured preview"));
  }

  /// While Studio is still finding out which world snapshot the engine uses, the view does not
  /// claim there is none.
  @Test
  void theViewSaysItIsReadingTheSnapshotWhileOneIsBeingChosen() throws Exception {
    state.set(LanguageServer.State.UNAVAILABLE);
    start(Optional.empty());
    var choosing = new AtomicBoolean(true);
    state.set(LanguageServer.State.READY);
    SwingUtilities.invokeAndWait(
        () -> scene.bindSetup(() -> true, choosing::get, () -> {}, () -> {}, () -> {}));
    assertTrue(paneTexts().contains(LocalScene.READING_SNAPSHOT), paneTexts().toString());
    assertFalse(paneTexts().contains("No world snapshot yet"), paneTexts().toString());
    assertFalse(paneTexts().contains("Fetch world…"), paneTexts().toString());

    choosing.set(false);
    SwingUtilities.invokeAndWait(scene::reconcile);
    assertTrue(paneTexts().contains("No world snapshot yet"), paneTexts().toString());
  }

  @Test
  void eachSetupGateRunsItsImmediateCommand() throws Exception {
    state.set(LanguageServer.State.UNAVAILABLE);
    start(Optional.empty());
    var trusted = new AtomicBoolean(false);
    var trustCalls = new AtomicInteger();
    var engineCalls = new AtomicInteger();
    var snapshotCalls = new AtomicInteger();
    SwingUtilities.invokeAndWait(() ->
        scene.bindSetup(
            trusted::get,
            trustCalls::incrementAndGet,
            engineCalls::incrementAndGet,
            snapshotCalls::incrementAndGet));
    click("Trust this site…");
    assertEquals(1, trustCalls.get());
    trusted.set(true);
    SwingUtilities.invokeAndWait(scene::reconcile);
    click("Choose engine…");
    assertEquals(1, engineCalls.get());
    state.set(LanguageServer.State.READY);
    SwingUtilities.invokeAndWait(scene::reconcile);
    click("Fetch world…");
    assertEquals(1, snapshotCalls.get());
    context.set(selected(SNAPSHOT));
    SwingUtilities.invokeAndWait(() -> {
      scene.chooseWith(() -> Optional.of(ARCHIVE));
      scene.reconcile();
    });
    await(() -> paneTexts().contains("Untextured preview"));
    click("Choose asset archive…");
    assertEquals(Optional.of(ARCHIVE.toAbsolutePath().normalize()), scene.selectedArchive());
  }

  @Test
  void showingWorldFromTheEmptyLayerStateUpdatesRememberedLayers() throws Exception {
    context.set(selected(SNAPSHOT));
    start(Optional.empty());
    SwingUtilities.invokeAndWait(() -> {
      scene.toggleWorld();
      scene.toggleDesign();
    });
    click("Show world");
    assertTrue(scene.worldShown());
    assertFalse(scene.designShown());
  }

  @Test
  void startingTheEngineShowsLoadingInsteadOfAskingForASnapshot() throws Exception {
    state.set(LanguageServer.State.RELOADING);
    start(Optional.empty());
    assertTrue(paneTexts().contains("Waiting for the engine"));
    assertTrue(made.isEmpty());
    SwingUtilities.invokeAndWait(() -> assertNull(button(pane, "Choose snapshot")));
  }

  @Test
  void aTemporaryMissingContextDuringRecompileDoesNotClearTheActiveScene() throws Exception {
    context.set(selected(SNAPSHOT));
    start(Optional.empty());
    var original = made.getFirst();
    state.set(LanguageServer.State.RELOADING);
    context.set(null);
    SwingUtilities.invokeAndWait(scene::reconcile);
    assertSame(original, scene.streamer().orElseThrow());
    state.set(LanguageServer.State.STOPPED);
    SwingUtilities.invokeAndWait(scene::reconcile);
    assertTrue(scene.streamer().isEmpty());
    assertTrue(paneTexts().contains("Engine stopped"));
    // The sentence names the step of its button, Restart engine, not a Start there is none of.
    assertTrue(
        paneTexts().contains("Restart the engine to draw this site."), paneTexts().toString());
    SwingUtilities.invokeAndWait(() -> assertNotNull(button(pane, "Restart engine")));
  }

  // Plant: a pane that offers a restart where the engine would refuse again.
  @Test
  void aRefusalThatRestartingCannotChangeLeavesNoRestartButton() throws Exception {
    context.set(selected(SNAPSHOT));
    start(Optional.empty());
    restartCanHelp.set(false);
    state.set(LanguageServer.State.STOPPED);
    SwingUtilities.invokeAndWait(scene::reconcile);
    assertTrue(
        paneTexts().contains("The engine didn’t start, so this site can’t be drawn."),
        paneTexts().toString());
    SwingUtilities.invokeAndWait(() -> assertNull(button(pane, "Restart engine")));
  }

  @Test
  void worldTileProgressHandsOffToDrawingDesignUntilTheCheckEnds() throws Exception {
    context.set(selected(SNAPSHOT));
    elementsStale.set(true);
    channel.hold = true;
    start(Optional.empty());
    var stage = new AtomicReference<String>();
    var count = new AtomicInteger();
    SwingUtilities.invokeAndWait(() ->
        scene.onOpening((name, completed, total) -> {
          stage.set(name);
          count.set(total);
        }));
    await(() ->
        stage.get() != null && stage.get().startsWith("Loading the world") && count.get() > 0);
    assertTrue(paneTexts().contains("Loading the world: 0%"));
    onEdt(() -> assertEquals(count.get(), scene.previewProgress().total()));
    channel.release();
    await(() -> "Drawing the design".equals(stage.get()));
    assertEquals(0, count.get(), "drawing design does not invent a file count");
    elementsStale.set(false);
    SwingUtilities.invokeAndWait(scene::reconcile);
    assertEquals(null, stage.get());
  }

  @Test
  void readingTheWorldsTilesIsSaidApartFromWaitingForTheEngine() {
    assertEquals("Loading the world: 50%", LocalScene.worldMessage(false, 10, 5, false));
    assertEquals("Reading the world’s tiles: 50%", LocalScene.worldMessage(true, 10, 5, false));
    assertEquals(
        "Still reading the world’s tiles after 20 s: 50%",
        LocalScene.worldMessage(true, 10, 5, true));
  }

  @Test
  void anUnansweredEngineRequestExplainsTheWaitAndCancellationDiscardsItsReply() throws Exception {
    context.set(selected(SNAPSHOT));
    channel.hold = true;
    start(Optional.empty());
    var clock = new AtomicLong();
    await(() -> made.getFirst().worldProgress().loading());
    onEdt(() -> {
      scene.useProgressClock(clock::get);
      clock.set(TimeUnit.SECONDS.toNanos(20) - 1);
      scene.renderProgress();
      assertEquals("Loading the world: 0%", scene.previewProgress().message());
      clock.set(TimeUnit.SECONDS.toNanos(20));
      scene.renderProgress();
      var progress = scene.previewProgress();
      assertEquals("Still loading the world after 20 s: 0%", progress.message());
      assertTrue(progress.total() > 0);
      progress.stop().run();
      assertEquals("World not loaded. Design cells still show.", scene.previewProgress().message());
      assertEquals(null, scene.previewProgress().details());
    });
    channel.release();
    onEdt(() -> {
      assertTrue(made.getFirst().meshes().isEmpty(), "late reply was cancelled");
      assertFalse(made.getFirst().worldProgress().loading());
      assertTrue(button(pane, "Retry").isVisible());
    });
  }

  @Test
  void cancellingWithPartOfTheTerrainDrawnSaysTheWorldIsPartlyLoaded() throws Exception {
    snapshotHead = WIDE_HEAD;
    context.set(selected(SNAPSHOT));
    channel.answerFirst = 1;
    start(Optional.empty());
    await(() -> made.getFirst().worldProgress().loading());
    await(() -> !made.getFirst().meshes().isEmpty());
    onEdt(() -> {
      scene.previewProgress().stop().run();
      assertEquals(
          "World partly loaded. Design cells still show.", scene.previewProgress().message());
      assertTrue(button(pane, "Retry").isVisible());
      assertFalse(made.getFirst().meshes().isEmpty(), "the part that arrived stays drawn");
    });
    channel.release();
  }

  @Test
  void aMissingExtentEndsWithoutAnEngineRequestAndTheEdtAnswers() throws Exception {
    context.set(selected("cc33"));
    start(Optional.empty());
    await(() -> paneTexts().contains("Studio couldn’t prepare the site preview."));
    onEdt(() -> {
      assertTrue(scene.previewProgress().details().contains("No area was available"));
      assertTrue(button(pane, "Retry").isVisible());
      assertTrue(button(pane, "Details").isVisible());
      assertTrue(channel.requests().isEmpty());
    });
  }

  @Test
  void anAssetArchiveFifoDoesNotHangTheEdtOrDelayTheUntexturedPreview() throws Exception {
    var fifo = temp.resolve("assets.zip");
    var process = new ProcessBuilder("mkfifo", fifo.toString()).start();
    assertTrue(process.waitFor(2, TimeUnit.SECONDS));
    assertEquals(0, process.exitValue());
    context.set(selected(SNAPSHOT));
    start(Optional.of(fifo));
    onEdt(() -> assertTrue(scene.hasScene()));
    assertEquals(List.of(Optional.empty()), openedArchives);
    await(() -> !made.getFirst().meshes().isEmpty());
  }

  @Test
  void unavailableFramingWorkersDoNotHoldTheEdtAndTheCameraFramesAfterRelease() throws Exception {
    var field = LocalScene.class.getDeclaredField("FRAMING");
    field.setAccessible(true);
    var workers = (ThreadPoolExecutor) field.get(null);
    var entered = new CountDownLatch(workers.getCorePoolSize());
    var release = new CountDownLatch(1);
    for (int i = 0; i < workers.getCorePoolSize(); i++) {
      workers.execute(() -> {
        entered.countDown();
        try {
          release.await();
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
        }
      });
    }
    try {
      assertTrue(entered.await(2, TimeUnit.SECONDS));
      context.set(selected(SNAPSHOT));
      start(Optional.empty());
      await(() -> !made.getFirst().meshes().isEmpty());
      onEdt(() -> assertTrue(pane.camera().x() != CENTER_X));
    } finally {
      release.countDown();
    }
    await(() -> camera().x() == CENTER_X);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void openingPreviewAndMissingWorldInEveryTheme(Theme theme) throws Exception {
    start(Optional.empty(), CommandTestHooks.NO_ARCHIVE_STORE, view -> {}, theme);
    var root = new JPanel(new BorderLayout());
    var stage = new AtomicReference<String>();
    var count = new AtomicInteger();
    SwingUtilities.invokeAndWait(() -> {
      var status = new StatusBar();
      scene.onOpening((name, completed, total) -> {
        stage.set(name);
        count.set(total);
        status.siteOpening(name, completed, total);
      });
      root.add(pane, BorderLayout.CENTER);
      root.add(status, BorderLayout.SOUTH);
      root.setSize(460, 480);
    });
    capturePreview(root, "preview-no-world-" + theme.id());
    context.set(selected(SNAPSHOT));
    elementsStale.set(true);
    channel.hold = true;
    SwingUtilities.invokeAndWait(scene::reconcile);
    await(() ->
        stage.get() != null && stage.get().startsWith("Loading the world") && count.get() > 0);
    capturePreview(root, "preview-loading-world-" + theme.id());
    var clock = new AtomicLong();
    onEdt(() -> {
      scene.useProgressClock(clock::get);
      clock.set(TimeUnit.SECONDS.toNanos(20));
      scene.renderProgress();
    });
    capturePreview(root, "preview-waiting-world-" + theme.id());
    channel.release();
    await(() -> "Still drawing the design".equals(stage.get()));
    capturePreview(root, "preview-drawing-design-" + theme.id());
    onEdt(() -> {
      clock.addAndGet(TimeUnit.SECONDS.toNanos(61));
      scene.renderProgress();
      assertTrue(button(pane, "Retry").isVisible());
      assertTrue(button(pane, "Details").isVisible());
    });
    capturePreview(root, "preview-loading-failed-" + theme.id());
  }

  private static void capturePreview(JPanel root, String name) throws Exception {
    var image = new BufferedImage(root.getWidth(), root.getHeight(), BufferedImage.TYPE_INT_RGB);
    SwingUtilities.invokeAndWait(() -> {
      WorkspaceModesTest.layoutAll(root);
      var g = image.createGraphics();
      try {
        root.printAll(g);
      } finally {
        g.dispose();
      }
    });
    var out = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(out);
    ImageIO.write(image, "png", out.resolve(name + ".png").toFile());
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void choosingAnArchiveReplacesTheUntexturedSceneAndLoadsItsTextures(Theme theme)
      throws Exception {
    context.set(selected(SNAPSHOT));
    start(Optional.empty(), CommandTestHooks.NO_ARCHIVE_STORE, view -> {}, theme);
    var root = new JPanel(new BorderLayout());
    onEdt(() -> {
      root.add(pane, BorderLayout.CENTER);
      root.setSize(800, 540);
    });
    await(() -> !made.getFirst().meshes().isEmpty());
    assertTrue((firstFaceFlags(made.getFirst()) & VertexLayout.FLAG_UNTEXTURED) != 0);
    await(() -> paneTexts().contains("Untextured preview"));
    capturePreview(root, "preview-before-choosing-archive-" + theme.id());
    channel.hold = true;
    SwingUtilities.invokeAndWait(() -> {
      var action = button(pane, "Choose asset archive…");
      assertTrue(action.isVisible());
      scene.chooseWith(() -> Optional.of(ARCHIVE));
      action.doClick();
      assertTrue(action.isVisible(), "the old state remains until validation finishes");
    });
    await(() -> made.size() == 2);
    onEdt(() -> {
      assertFalse(scene.offeringAssets());
      assertNull(button(pane, "Choose asset archive…"));
    });
    assertTrue(made.getLast().meshes().isEmpty(), "the next preview is still waiting");
    assertEquals(Optional.of(ARCHIVE.toAbsolutePath().normalize()), scene.selectedArchive());
    channel.release();
    await(() -> !made.getLast().meshes().isEmpty());
    var textured = made.getLast();
    assertEquals(0, firstFaceFlags(textured) & VertexLayout.FLAG_UNTEXTURED);
    assertTrue(textured.atlas().lineage().startsWith(CONFORMANCE_ASSETS));
    capturePreview(root, "preview-after-choosing-archive-" + theme.id());
  }

  private static int firstFaceFlags(TileStreamer streamer) {
    return streamer.meshes().getFirst().vertices().getShort(VertexLayout.OFFSET_FLAGS);
  }

  @Test
  void dismissingTheHintIsPerSiteAndKeepsTheArchiveChooser() throws Exception {
    context.set(selected(SNAPSHOT));
    var store = new AssetArchiveStore(temp.resolve("preferences/first.txt"));
    start(Optional.empty(), store);
    await(() -> paneTexts().contains("Untextured preview"));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(scene.offeringAssets());
      var choose = button(pane, "Choose asset archive…");
      button(pane, "Dismiss asset archive hint").doClick();
      scene.reconcile();
      assertFalse(scene.offeringAssets());
      assertFalse(choose.isVisible());
      scene.chooseWith(() -> Optional.of(ARCHIVE));
      scene.chooseArchive();
      assertEquals(Optional.of(ARCHIVE.toAbsolutePath().normalize()), scene.selectedArchive());
    });
    await(() -> new AssetArchiveStore(store.file()).hintDismissed());
    assertFalse(new AssetArchiveStore(temp.resolve("preferences/second.txt")).hintDismissed());
  }

  @Test
  void noArchiveLoadsRealUntexturedMeshesAndKeepsNavigationAvailable() throws Exception {
    context.set(selected(SNAPSHOT));
    start(Optional.empty());
    assertEquals(List.of(Optional.empty()), openedArchives);
    await(() -> !made.getFirst().meshes().isEmpty());
    await(() -> camera().x() == CENTER_X);
    assertTrue(scene.hasScene());
    await(() -> paneTexts().contains("Untextured preview"));
    onEdt(() -> {
      pane.setMode(ViewMode.PLAN);
      assertNull(button(pane, "Choose asset archive…"), "Top does not use textures");
      pane.setMode(ViewMode.ELEVATION);
      assertNull(button(pane, "Choose asset archive…"), "Side does not use textures");
      pane.setMode(ViewMode.RENDER);
      assertTrue(button(pane, "Choose asset archive…").isVisible());
    });
  }

  @Test
  void anUnusableArchiveFallsBackAndClearingItsChoiceNotifiesSubscribers() throws Exception {
    var broken = temp.resolve("broken.zip");
    Files.writeString(broken, "not a zip archive");
    context.set(selected(SNAPSHOT));
    var store = new AssetArchiveStore(temp.resolve("config/archive.txt"));
    store.save(broken);
    start(Optional.of(broken), store);
    assertEquals(List.of(Optional.empty()), openedArchives);
    await(() -> !made.getFirst().meshes().isEmpty());
    onEdt(() -> {
      assertFalse(scene.offeringAssets());
      assertTrue(button(pane, "Choose asset archive…").isVisible());
    });
    var changes = new AtomicInteger();
    SwingUtilities.invokeAndWait(() -> {
      scene.onArchiveChange(changes::incrementAndGet);
      scene.clearArchive();
    });
    assertEquals(Optional.empty(), scene.selectedArchive());
    await(() -> store.read().isEmpty());
    assertEquals(1, changes.get());
    assertTrue(scene.hasScene());
    onEdt(() -> assertTrue(scene.offeringAssets()));
  }

  // ---- the streamer's life ----

  private Optional<String> drawnWorld() {
    var read = new AtomicReference<Optional<String>>();
    try {
      SwingUtilities.invokeAndWait(() -> read.set(scene.drawnWorld()));
    } catch (InterruptedException | InvocationTargetException failure) {
      throw new AssertionError(failure);
    }
    return read.get();
  }

  @Test
  void theSceneSaysWhichWorldItDrewOnlyOnceItHasOpenedIt() throws Exception {
    var first = "1".repeat(64);
    var second = "2".repeat(64);
    var heads = Files.createDirectories(temp.resolve("site/.ae/snapshots"));
    Files.writeString(heads.resolve(first + ".json"), snapshotHead);
    Files.writeString(heads.resolve(second + ".json"), snapshotHead);
    context.set(selected(first));
    start(Optional.of(ARCHIVE));
    await(() -> drawnWorld().equals(Optional.of(first)));

    var drawn = new CopyOnWriteArrayList<Optional<String>>();
    context.set(selected(second));
    SwingUtilities.invokeAndWait(() -> {
      scene.onWorldDrawn(() -> drawn.add(scene.drawnWorld()));
      scene.reconcile();
      assertEquals(Optional.empty(), scene.drawnWorld(), "the new world is still opening");
    });
    await(() -> drawn.contains(Optional.of(second)));
    assertFalse(drawn.contains(Optional.of(first)));
  }

  @Test
  void theStreamerIsReplacedWhenTheSnapshotOrTheArchiveChangesAndClosedWithTheScene()
      throws Exception {
    context.set(selected(SNAPSHOT));
    start(Optional.of(ARCHIVE));
    assertEquals(1, made.size());
    var first = made.get(0);
    assertFalse(first.isClosed());

    // Nothing the streamer was made for has changed, so the service's other news keeps it.
    SwingUtilities.invokeAndWait(scene::reconcile);
    assertEquals(1, made.size());

    context.set(selected("bb22"));
    SwingUtilities.invokeAndWait(scene::reconcile);
    assertEquals(2, made.size());
    assertTrue(first.isClosed(), "the streamer of the old snapshot is closed");
    var second = made.get(1);
    assertFalse(second.isClosed());

    var other = temp.resolve("other.zip");
    Files.copy(ARCHIVE, other);
    SwingUtilities.invokeAndWait(() -> {
      scene.chooseWith(() -> Optional.of(other));
      scene.chooseArchive();
    });
    await(() -> made.size() == 3);
    assertTrue(second.isClosed(), "the streamer of the old archive is closed");

    state.set(LanguageServer.State.STOPPED);
    SwingUtilities.invokeAndWait(scene::reconcile);
    assertTrue(made.get(2).isClosed(), "a stopped service leaves no streamer");
    assertTrue(scene.streamer().isEmpty());

    state.set(LanguageServer.State.READY);
    SwingUtilities.invokeAndWait(scene::reconcile);
    assertEquals(4, made.size());
    var last = made.get(3);
    assertFalse(last.isClosed());

    SwingUtilities.invokeAndWait(scene::close);
    assertTrue(last.isClosed(), "closing the scene closes its streamer");
    SwingUtilities.invokeAndWait(scene::reconcile);
    assertEquals(4, made.size(), "a closed scene makes no more");
  }

  @Test
  void changingSnapshotDuringAnArchiveCheckDoesNotOpenItWithTheOldArchive() throws Exception {
    context.set(selected(SNAPSHOT));
    start(Optional.of(ARCHIVE));
    var replacement = Files.copy(ARCHIVE, temp.resolve("replacement.zip"));
    onEdt(() -> {
      scene.chooseWith(() -> Optional.of(replacement));
      scene.chooseArchive();
      context.set(selected("bb22"));
      scene.reconcile();
      assertEquals(1, made.size(), "the new snapshot must wait for the selected archive");
    });
    await(() -> made.size() == 2);
    assertEquals(List.of(Optional.of(ARCHIVE), Optional.of(replacement)), openedArchives);
  }

  @Test
  void aSavedRelativeArchiveIsResolvedFromTheSiteLikeAnEngineAssetPath() throws Exception {
    context.set(selected(SNAPSHOT));
    var root = Files.createDirectories(temp.resolve("site"));
    var archive = Files.copy(ARCHIVE, root.resolve("local assets.zip"));
    var settings = Files.createDirectories(temp.resolve("config")).resolve("site.txt");
    Files.writeString(settings, archive.getFileName() + "\n");
    start(Optional.empty(), new AssetArchiveStore(settings));
    assertEquals(List.of(Optional.of(archive)), openedArchives);
  }

  @Test
  void cancellingTheFilePickerKeepsTheCurrentSceneAndSavedChoice() throws Exception {
    context.set(selected(SNAPSHOT));
    var store = new AssetArchiveStore(temp.resolve("config/site.txt"));
    store.save(ARCHIVE);
    start(Optional.empty(), store);
    onEdt(() -> {
      scene.chooseWith(Optional::empty);
      scene.chooseArchive();
      assertSame(made.getFirst(), scene.streamer().orElseThrow());
    });
    assertEquals(Optional.of(ARCHIVE), store.read());
    assertEquals(1, made.size());
  }

  @Test
  void cancellingAnOpeningArchiveCheckLeavesTheSavedChoiceForRetry() throws Exception {
    var store = new AssetArchiveStore(temp.resolve("config/site.txt"));
    var release = new CountDownLatch(1);
    var saved =
        store.queueWrite(() -> {
          try {
            if (!release.await(10, TimeUnit.SECONDS))
              throw new IOException("The test did not release the write");
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
          }
          store.save(ARCHIVE);
        });
    try {
      start(Optional.empty(), store);
      context.set(selected(SNAPSHOT));
      onEdt(() -> {
        scene.reconcile();
        assertEquals("Reading asset settings", scene.previewProgress().message());
        scene.previewProgress().stop().run();
        assertTrue(button(pane, "Retry").isVisible());
      });
    } finally {
      release.countDown();
    }
    saved.get(5, TimeUnit.SECONDS);
    onEdt(() -> {
      assertTrue(made.isEmpty());
      assertTrue(scene.selectedArchive().isEmpty());
      button(pane, "Retry").doClick();
    });
    await(() -> made.size() == 1);
    assertEquals(List.of(Optional.of(ARCHIVE)), openedArchives);
  }

  @Test
  void choosingTheSamePathAgainBuildsANewAtlas() throws Exception {
    context.set(selected(SNAPSHOT));
    var archive = Files.copy(ARCHIVE, temp.resolve("textures.zip"));
    start(Optional.of(archive));
    var first = made.getFirst();
    await(() -> !first.meshes().isEmpty());
    onEdt(() -> {
      scene.chooseWith(() -> Optional.of(archive));
      scene.chooseArchive();
    });
    await(() -> made.size() == 2 && !made.getLast().meshes().isEmpty());
    assertTrue(first.isClosed());
  }

  @Test
  void theChosenArchiveIsRememberedForTheSiteAndNotInIt() throws Exception {
    var earlier = new AssetArchiveStore(temp.resolve("config/asset-archives/earlier.txt"));
    assertEquals(Optional.empty(), earlier.read());
    earlier.save(ARCHIVE);
    assertEquals(Optional.of(ARCHIVE.toAbsolutePath().normalize()), earlier.read());

    var store = new AssetArchiveStore(temp.resolve("config/asset-archives/site-1.txt"));
    context.set(selected(SNAPSHOT));
    start(Optional.empty(), store);
    assertEquals(1, made.size(), "the preview starts without textures");
    SwingUtilities.invokeAndWait(() -> {
      scene.chooseWith(() -> Optional.of(ARCHIVE));
      scene.chooseArchive();
    });
    await(() -> made.size() == 2);
    await(() -> Optional.of(ARCHIVE.toAbsolutePath().normalize()).equals(store.read()));
    assertFalse(
        Files.exists(site.resolve("asset-archives")), "the choice is not written into the site");
  }

  @Test
  void anArchiveSettingWriteCanBeRetriedWithoutChoosingTheArchiveAgain() throws Exception {
    var parent = temp.resolve("blocked-preferences");
    Files.writeString(parent, "not a directory");
    var store = new AssetArchiveStore(parent.resolve("archive.txt"));
    context.set(selected(SNAPSHOT));
    start(Optional.empty(), store);
    var choices = new AtomicInteger();
    onEdt(() -> {
      scene.chooseWith(() -> {
        choices.incrementAndGet();
        return Optional.of(ARCHIVE);
      });
      scene.chooseArchive();
    });
    // The standing save problem yields to the new scene's loading progress.
    await(() ->
        made.size() == 2
            && paneTexts().contains("Studio couldn’t save the asset archive for this site."));
    assertFalse(paneTexts().contains("FileAlreadyExistsException"));
    Files.delete(parent);
    onEdt(() -> pane.runPreviewProgress("scene.retry-loading"));
    await(() -> store.read().isPresent());
    assertEquals(1, choices.get());
    assertEquals(Optional.of(ARCHIVE.toAbsolutePath().normalize()), store.read());
  }

  @Test
  void closingImmediatelyDoesNotDiscardTheAcceptedArchiveWrite() throws Exception {
    var store = new AssetArchiveStore(temp.resolve("config/asset-archives/accepted.txt"));
    start(Optional.empty(), store);
    var saved = new AtomicReference<CompletableFuture<Void>>();
    onEdt(() -> {
      scene.chooseWith(() -> Optional.of(ARCHIVE));
      saved.set(scene.chooseArchive());
      scene.close();
    });
    saved.get().get(5, TimeUnit.SECONDS);
    assertEquals(Optional.of(ARCHIVE.toAbsolutePath().normalize()), store.read());
  }

  // ---- the camera ----

  @Test
  void theStreamerIsDrivenFromTheSnapshotsAreaAndTheCameraIsFramedOnceOnTheFirstMeshes()
      throws Exception {
    context.set(selected(SNAPSHOT));
    var moves = new AtomicInteger();
    start(
        Optional.of(ARCHIVE),
        CommandTestHooks.NO_ARCHIVE_STORE,
        view -> view.onCameraChange(c -> moves.incrementAndGet()));

    await(() -> camera().x() == CENTER_X);
    var framed = camera();
    assertEquals(CENTER_Z, framed.z());
    assertEquals(0.9 * 128, framed.distance(), 1e-9);
    assertEquals(1, moves.get());
    assertFalse(pane.cameraMoved(), "framing is not a move by the user");

    for (var request : channel.requests()) {
      assertTrue(
          request.minX() > 9000 && request.minZ() > 4000,
          "no tile was asked for at the camera's starting place, the first was " + request);
    }

    // More news from the service and more meshes change nothing about the camera.
    SwingUtilities.invokeAndWait(scene::reconcile);
    SwingUtilities.invokeAndWait(scene::driveView);
    flush();
    assertEquals(1, moves.get());
    assertEquals(framed, camera());
  }

  @Test
  void theDesignUnionIsFramedBeforeTheMuchLargerSnapshot() throws Exception {
    snapshotHead = WIDE_HEAD;
    elements.set(
        List.of(
            new LanguageServer.Element(
                "west",
                "box",
                "core",
                "a.ae",
                0,
                1,
                new LanguageServer.Box(64, 70, 64, 79, 75, 79)),
            new LanguageServer.Element(
                "east",
                "box",
                "core",
                "b.ae",
                0,
                1,
                new LanguageServer.Box(128, 70, 128, 143, 75, 143))));
    context.set(selected(SNAPSHOT));
    start(Optional.of(ARCHIVE));
    await(() -> camera().x() == 104);
    assertEquals(104, camera().z());
    assertEquals(0.9 * 112, camera().distance(), 1e-9);
    for (var request : channel.requests())
      assertTrue(
          request.maxX() < 1000 && request.maxZ() < 1000,
          "design framing never asks for the snapshot's distant center");
  }

  @Test
  void firstTerrainMeshesCannotSettleFramingWhileDesignElementsAreStale() throws Exception {
    snapshotHead = WIDE_HEAD;
    context.set(selected(SNAPSHOT));
    channel.hold = true;
    start(Optional.of(ARCHIVE));
    await(() -> !channel.requests().isEmpty());
    elementsStale.set(true);
    channel.release();
    await(() -> !made.getFirst().meshes().isEmpty());
    flush();
    assertEquals(Camera.initial(), camera());
    elements.set(
        List.of(
            new LanguageServer.Element(
                "design",
                "box",
                "core",
                "a.ae",
                0,
                1,
                new LanguageServer.Box(64, 70, 64, 79, 75, 79))));
    elementsStale.set(false);
    SwingUtilities.invokeAndWait(scene::reconcile);
    await(() -> camera().x() == 72);
    SwingUtilities.invokeAndWait(() -> {
      pane.panSteps(1, 0);
      pane.resetCamera();
    });
    assertEquals(72, camera().x());
    assertEquals(72, camera().z());
  }

  @Test
  void aPausedCompileStillStreamsAndFramesItsCapturedTerrain() throws Exception {
    context.set(selected(SNAPSHOT));
    state.set(LanguageServer.State.PAUSED);
    elementsStale.set(true);
    start(Optional.of(ARCHIVE));
    await(() -> !made.getFirst().meshes().isEmpty());
    await(() -> camera().x() == CENTER_X);
    assertEquals(CENTER_Z, camera().z());
    assertTrue(scene.hasScene());
  }

  @Test
  void framingIgnoresTilesWithNoQuadsAndWaitsWhenThereAreNoOthers() {
    var extent =
        SnapshotExtent.parse("{\"box\":{\"cx\":20,\"cz\":0,\"count_x\":8,\"count_z\":8}}")
            .orElseThrow();
    var empty = mesh("empty", 0, new Bounds(0, 0, 0, 0));
    var terrain = mesh("terrain", 1, new Bounds(0, 0, 60, 100));

    assertTrue(LocalScene.framing(Camera.initial(), extent, List.of(empty)).isEmpty());

    var camera =
        LocalScene.framing(Camera.initial(), extent, List.of(empty, terrain)).orElseThrow();
    assertEquals(384, camera.x());
    assertEquals(64, camera.z());
    assertEquals(100, camera.y(), 1e-9, "aim at the surface, not the underground midpoint");
    assertEquals(0.9 * 128, camera.distance(), 1e-9);
  }

  /// The floor the view draws under a tile looks up and spans the whole tile. Over a hole in the
  /// ground it is the surface nearest the middle of the snapshot, and it is no ground.
  @Test
  void framingNeverAimsAtTheFloorUnderATile() {
    // The middle of the snapshot is at 20, 4: past the ground's eight blocks, over the floor.
    var extent = new SnapshotExtent(16, 0, 24, 8);
    var ground = square(5, 0);
    var floor = wideFloor(-100);

    assertTrue(LocalScene.framing(Camera.initial(), extent, List.of(floor)).isEmpty());
    var camera = LocalScene.framing(Camera.initial(), extent, List.of(floor, ground)).orElseThrow();
    assertEquals(5, camera.y(), 1e-9, "the ground beside the hole, not the floor under it");
  }

  /// A tile at the origin with only the floor under it, the whole tile wide, at `y` blocks.
  private static TileMesh wideFloor(int y) {
    var vertices =
        ByteBuffer.allocateDirect(4 * TileMesh.VERTEX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    int[][] corners = {{0, 0}, {0, 64}, {64, 64}, {64, 0}};
    for (var corner : corners) {
      vertices
          .putShort((short) (corner[0] * 64))
          .putShort((short) (y * 64))
          .putShort((short) (corner[1] * 64));
      vertices.putInt(0).putShort((short) VertexLayout.FLAG_BACKSTOP).putInt(-1);
    }
    vertices.flip();
    return new TileMesh("floor", 0, vertices, 1, new Bounds(0, 0, 5, 5));
  }

  @Test
  void framingUsesNearbySurfaceAndIncludesTheDesignHeight() {
    var extent = new SnapshotExtent(0, 0, 64, 64);
    var underground = mesh("underground", 1, new Bounds(31, 31, -64, 1));
    var surface = mesh("surface", 1, new Bounds(31, 31, -64, 70));
    var distantPeak = mesh("peak", 1, new Bounds(640, 640, 0, 200));
    var elements =
        List.of(
            new LanguageServer.Element(
                "tower",
                "box",
                "core",
                "tower.ae",
                0,
                2,
                new LanguageServer.Box(30, 70, 30, 34, 170, 34)));
    var framed =
        LocalScene.framing(
                Camera.initial(), extent, List.of(underground, surface, distantPeak), elements)
            .orElseThrow();
    assertEquals(120.5, framed.y());
    assertTrue(framed.distance() >= 101 * 1.15);
  }

  @Test
  void aRestoredCameraWinsAndResetUsesTheNewSiteFrame() throws Exception {
    context.set(selected(SNAPSHOT));
    channel.hold = true;
    var saved = new Camera(10300.9, 68, 5180.4, 1, 0.5, 19);
    start(Optional.of(ARCHIVE), CommandTestHooks.NO_ARCHIVE_STORE, view -> view.moveTo(saved));
    await(() -> !channel.requests().isEmpty());
    channel.release();
    await(() -> !made.getFirst().meshes().isEmpty());
    flush();
    assertEquals(saved, camera());
    SwingUtilities.invokeAndWait(pane::resetCamera);
    await(() -> camera().x() == CENTER_X);
    assertEquals(CENTER_X, camera().x());
    assertEquals(CENTER_Z, camera().z());
    assertEquals(Camera.initial().yaw(), camera().yaw());
    assertEquals(Camera.initial().pitch(), camera().pitch());
    assertEquals(0.9 * 128, camera().distance(), 1e-9);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void resetUsesTerrainEvenWhileTheCompileStaysStaleAndLaterTakesTheFreshDesign(
      boolean resetBeforeTiles) throws Exception {
    context.set(selected(SNAPSHOT));
    elementsStale.set(true);
    channel.hold = true;
    var saved = new Camera(10300.9, 68, 5180.4, 1, 0.5, 19);
    start(Optional.of(ARCHIVE), CommandTestHooks.NO_ARCHIVE_STORE, view -> view.moveTo(saved));
    await(() -> !channel.requests().isEmpty());
    if (resetBeforeTiles) SwingUtilities.invokeAndWait(pane::resetCamera);
    channel.release();
    await(() -> !made.getFirst().meshes().isEmpty());
    flush();
    if (!resetBeforeTiles) {
      assertEquals(saved, camera(), "stale terrain must not replace a remembered pose");
      SwingUtilities.invokeAndWait(pane::resetCamera);
    }
    await(() -> camera().x() == CENTER_X);
    assertEquals(CENTER_Z, camera().z());
    assertTrue(elementsStale.get(), "Reset does not need the compile to recover");
    assertEquals(0.9 * 128, camera().distance(), 1e-9);

    elements.set(
        List.of(
            new LanguageServer.Element(
                "design",
                "box",
                "core",
                "a.ae",
                0,
                1,
                new LanguageServer.Box(10250, 70, 5130, 10265, 75, 5145))));
    elementsStale.set(false);
    SwingUtilities.invokeAndWait(scene::reconcile);
    await(() -> camera().x() == 10258);
    assertEquals(5138, camera().z());
    assertTrue(camera().distance() >= 0.9 * 48);
  }

  @Test
  void aDesignArrivingAfterTheSnapshotUpdatesResetHomeButNotARestoredCamera() throws Exception {
    context.set(selected(SNAPSHOT));
    start(Optional.of(ARCHIVE));
    await(() -> camera().x() == CENTER_X);
    var saved = new Camera(10300.9, 68, 5180.4, 1, 0.5, 19);
    SwingUtilities.invokeAndWait(() -> pane.moveTo(saved));
    elements.set(
        List.of(
            new LanguageServer.Element(
                "design",
                "box",
                "core",
                "a.ae",
                0,
                1,
                new LanguageServer.Box(64, 70, 64, 79, 75, 79))));
    SwingUtilities.invokeAndWait(scene::reconcile);
    assertEquals(saved, camera());
    SwingUtilities.invokeAndWait(pane::resetCamera);
    await(() -> camera().x() == 72);
    assertEquals(72, camera().x());
    assertEquals(72, camera().z());
    assertTrue(camera().distance() >= 0.9 * 48);
  }

  /// Fit to site must still account for the viewport shape when the engine refreshes an empty
  /// design.
  @Test
  void fitToSiteShowsTheWholeRegionAfterALaterFrameOfASiteWithNoDesign() throws Exception {
    context.set(selected(SNAPSHOT));
    start(Optional.of(ARCHIVE), CommandTestHooks.NO_ARCHIVE_STORE, view -> view.setSize(440, 760));
    await(() -> onEdt(pane::cameraFramed));
    // The engine gives this element no cells, so the site still has no design to frame, but its
    // report has changed and the site is framed again.
    elements.set(List.of(new LanguageServer.Element("refused", "box", "core", "a.ae", 0, 1, null)));
    var far = new Camera(CENTER_X, 68, CENTER_Z, 1, 0.5, 19);
    SwingUtilities.invokeAndWait(() -> {
      layout(pane);
      scene.reconcile();
      pane.moveTo(far);
      // Fit to site waits for the frame the report asked for.
      pane.resetCamera();
      assertFalse(pane.cameraFramed(), "the later frame was not asked for");
    });
    await(() -> onEdt(pane::cameraFramed));
    SwingUtilities.invokeAndWait(() -> {
      int w = pane.getWidth(), h = pane.getHeight();
      var shown = pane.editBounds();
      int margin = StudioTheme.px("space-8");
      shown.grow(-margin, -margin);
      var camera = pane.camera();
      var m = camera.viewProjection((double) w / h, false);
      // The snapshot's blocks, at the ground the frame looks at.
      double y = Math.floor(camera.y());
      for (int corner = 0; corner < 4; corner++) {
        double x = (corner & 1) == 0 ? 10240 : 10368;
        double z = (corner & 2) == 0 ? 5120 : 5248;
        double depth = m[3] * x + m[7] * y + m[11] * z + m[15];
        double px = (1 + (m[0] * x + m[4] * y + m[8] * z + m[12]) / depth) * w / 2;
        double py = (1 - (m[1] * x + m[5] * y + m[9] * z + m[13]) / depth) * h / 2;
        assertTrue(
            depth > 0 && shown.contains(px, py),
            "Corner "
                + x
                + ", "
                + z
                + " is at "
                + px
                + ", "
                + py
                + ", outside "
                + shown
                + " at "
                + camera);
      }
    });
  }

  private static void layout(Component component) {
    if (component instanceof Container container) {
      container.doLayout();
      for (var child : container.getComponents()) layout(child);
    }
  }

  private static TileMesh mesh(String key, int quads, Bounds bounds) {
    var buffer =
        ByteBuffer.allocateDirect(quads * 4 * TileMesh.VERTEX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    for (int quad = 0; quad < quads; quad++) {
      for (int vertex = 0; vertex < 4; vertex++) {
        int x = vertex >= 2 ? 64 : 0;
        int z = vertex == 1 || vertex == 2 ? 64 : 0;
        buffer.putShort((short) x).putShort((short) (bounds.maxY() * 64)).putShort((short) z);
        buffer.putLong(0).putShort((short) 0);
      }
    }
    buffer.flip();
    return new TileMesh(key, 0, buffer, quads, bounds);
  }

  @Test
  void aCameraTheUserMovedBeforeTheMeshesArrivedIsNeverMoved() throws Exception {
    // The camera is not framed until the meshes arrive, so the move leaves the snapshot's area.
    // Once the pause after it ends, the streamer is told of the moved camera and drops the tiles
    // still on their way, which then never arrive. The pause here outlasts the test, so that it is
    // the meshes asked for before the move that arrive after it, whatever the machine's load.
    pauseMillis = 3_600_000;
    context.set(selected(SNAPSHOT));
    channel.hold = true;
    start(Optional.of(ARCHIVE));
    await(() -> !channel.requests().isEmpty());

    SwingUtilities.invokeAndWait(() -> pane.panSteps(1, 0));
    var theirs = camera();
    assertTrue(pane.cameraMoved());

    channel.release();
    await(() -> !made.get(0).meshes().isEmpty());
    flush();
    assertEquals(theirs, camera(), "the framing does not fight the user");
  }

  @Test
  void movingTheCameraAsksForTheTilesAroundItAfterAPause() throws Exception {
    snapshotHead = WIDE_HEAD;
    context.set(selected(SNAPSHOT));
    start(Optional.of(ARCHIVE));
    await(() -> camera().x() == CENTER_X);

    SwingUtilities.invokeAndWait(() -> pane.goTo(Coordinates.parse("64 64")));
    await(() ->
        channel.requests().stream()
            .anyMatch(r -> r.minX() <= 64 && r.minZ() <= 64 && r.maxX() >= 64));
  }

  @Test
  void tilesForAMovedCameraAreSaidToBeLoadingOnlyWhenTheyTakeLongerThanAGlance() throws Exception {
    snapshotHead = WIDE_HEAD;
    context.set(selected(SNAPSHOT));
    start(Optional.of(ARCHIVE));
    await(() -> camera().x() == CENTER_X);
    await(() -> made.getFirst().idle() && progress() == null);
    assertEquals(300, LocalScene.LOADING_NOTICE_MILLIS);
    // The timer is not to fire by itself here: the test says when the time is up.
    onEdt(() -> scene.loadingNoticeDelay(3_600_000));

    // A move whose tiles arrive before the time is up says nothing.
    channel.hold = true;
    SwingUtilities.invokeAndWait(() -> pane.goTo(Coordinates.parse("64 64")));
    await(() -> made.getFirst().worldProgress().loading() && noticePending());
    assertEquals(null, progress());
    assertFalse(paneTexts().stream().anyMatch(text -> text.startsWith("Loading the world")));
    channel.release();
    await(() -> !made.getFirst().worldProgress().loading() && !noticePending());
    assertEquals(null, progress());

    // One whose tiles are still on their way when it is up says so, until they are in.
    channel.hold = true;
    SwingUtilities.invokeAndWait(() -> pane.goTo(Coordinates.parse("4000 4000")));
    await(() -> made.getFirst().worldProgress().loading() && noticePending());
    assertEquals(null, progress());
    onEdt(scene::loadingNoticeDue);
    assertTrue(progress().message().startsWith("Loading the world"), progress().message());
    assertTrue(paneTexts().stream().anyMatch(text -> text.startsWith("Loading the world")));
    channel.release();
    await(() -> progress() == null);
  }

  private TileStreamer.PreviewProgress progress() throws Exception {
    var progress = new AtomicReference<TileStreamer.PreviewProgress>();
    SwingUtilities.invokeAndWait(() -> progress.set(scene.previewProgress()));
    return progress.get();
  }

  private boolean noticePending() throws Exception {
    var pending = new AtomicReference<Boolean>();
    SwingUtilities.invokeAndWait(() -> pending.set(scene.loadingNoticePending()));
    return pending.get();
  }

  @Test
  void theStreamerIsToldHowLargeABlockIsInThePaneSoAFarCameraIsGivenSkins() throws Exception {
    context.set(selected(SNAPSHOT));
    start(Optional.of(ARCHIVE), CommandTestHooks.NO_ARCHIVE_STORE, view -> view.setSize(800, 600));
    await(() -> camera().x() == CENTER_X);
    var streamer = made.getFirst();
    // The camera that frames the snapshot is about 115 blocks off, and a block is four pixels.
    await(streamer::idle);
    assertFalse(streamer.allSkins());

    // From 3,000 blocks a block is a sixth of a pixel of a pane 600 pixels high.
    var near = camera();
    SwingUtilities.invokeAndWait(() ->
        pane.moveTo(new Camera(near.x(), near.y(), near.z(), near.yaw(), near.pitch(), 3000)));
    await(streamer::allSkins);

    SwingUtilities.invokeAndWait(() -> pane.moveTo(near));
    await(() -> !streamer.allSkins());
  }

  @Test
  void aPaneMadeShorterOrTallerIsGivenSkinsOrWholeTilesWithNoMoveOfTheCamera() throws Exception {
    context.set(selected(SNAPSHOT));
    start(Optional.of(ARCHIVE), CommandTestHooks.NO_ARCHIVE_STORE, view -> view.setSize(800, 600));
    await(() -> camera().x() == CENTER_X);
    var streamer = made.getFirst();
    // From 700 blocks a block is three quarters of a pixel of a pane 600 pixels high.
    var near = camera();
    SwingUtilities.invokeAndWait(
        () -> pane.moveTo(new Camera(near.x(), near.y(), near.z(), near.yaw(), near.pitch(), 700)));
    await(() -> !scene.drivePending() && streamer.idle());
    assertFalse(streamer.allSkins());

    // Half as high, a block is three eighths of a pixel, and the camera has not moved.
    SwingUtilities.invokeAndWait(() -> pane.setSize(800, 300));
    await(streamer::allSkins);

    SwingUtilities.invokeAndWait(() -> pane.setSize(800, 600));
    await(() -> !streamer.allSkins());
  }

  @Test
  void theStreamerIsGivenTheWalkingEyeWhileWalkingAndNoneWhileOrbiting() throws Exception {
    context.set(selected(SNAPSHOT));
    start(Optional.of(ARCHIVE), CommandTestHooks.NO_ARCHIVE_STORE, view -> view.setSize(800, 600));
    await(() -> camera().x() == CENTER_X);
    var streamer = made.getFirst();
    await(() -> !scene.drivePending());
    assertTrue(streamer.walkingEye().isEmpty(), "orbiting");

    SwingUtilities.invokeAndWait(pane::walkFromHere);
    var eye = new double[1][];
    SwingUtilities.invokeAndWait(() -> eye[0] = pane.walkingEye());
    await(() -> !scene.drivePending() && streamer.walkingEye().isPresent());
    assertEquals(eye[0][0], streamer.walkingEye().get().x(), 1e-9);
    assertEquals(eye[0][2], streamer.walkingEye().get().z(), 1e-9);

    // Flying moves the eye, and the streamer is told of the new place.
    SwingUtilities.invokeAndWait(() -> pane.flySteps(5, 0, 0));
    SwingUtilities.invokeAndWait(() -> eye[0] = pane.walkingEye());
    await(() -> !scene.drivePending() && streamer.walkingEye().get().z() == eye[0][2]);
    assertEquals(eye[0][0], streamer.walkingEye().get().x(), 1e-9);

    SwingUtilities.invokeAndWait(pane::leaveWalk);
    await(() -> !scene.drivePending() && streamer.walkingEye().isEmpty());
  }

  @Test
  void aPaneMovedToADisplayOfAnotherScaleHasItsViewAskedAboutAgain() throws Exception {
    context.set(selected(SNAPSHOT));
    start(Optional.of(ARCHIVE), CommandTestHooks.NO_ARCHIVE_STORE, view -> view.setSize(800, 600));
    await(() -> camera().x() == CENTER_X);
    await(() -> !scene.drivePending());

    // What a component tells its listeners when the display it is on changes. No test display
    // has another scale, so what is checked is that the view is driven again.
    SwingUtilities.invokeAndWait(() -> {
      var change = new PropertyChangeEvent(pane, "graphicsConfiguration", null, null);
      for (var listener : pane.getPropertyChangeListeners("graphicsConfiguration"))
        listener.propertyChange(change);
      assertTrue(scene.drivePending());
    });
    await(() -> !scene.drivePending());
  }

  @Test
  void aTileTheStreamerHasNoRoomForIsSaidToBeLeftOutAndNotLeftAsAGap() throws Exception {
    // A cache of one byte holds neither the tile nor its skin.
    budget = 1;
    context.set(selected(SNAPSHOT));
    start(Optional.of(ARCHIVE));
    await(() -> !made.isEmpty() && made.getFirst().worldProgress().leftOut() > 0);
    var streamer = made.getFirst();

    await(() -> paneTexts().contains(LocalScene.LEFT_OUT_MESSAGE));
    assertTrue(streamer.meshes().isEmpty());
    assertFalse(streamer.worldProgress().loading());
    assertFalse(paneTexts().contains("No terrain at this position"), paneTexts().toString());

    // Another scene has its own tiles, and the note of this one goes with it.
    context.set(null);
    SwingUtilities.invokeAndWait(scene::reconcile);
    assertFalse(paneTexts().contains(LocalScene.LEFT_OUT_MESSAGE), paneTexts().toString());
  }

  /// The note's details say how much of the view is not drawn as a share of the world snapshot in
  /// it, in the builder's words, and the share follows the view: as many squares left out of a
  /// wider view are a smaller part of it.
  @Test
  void theShareOfTheViewLeftOutIsSaidPlainlyAndFollowsHowMuchTheViewTakesIn() throws Exception {
    assertEquals(
        "About 33% of the world snapshot in this view is not drawn.",
        LocalScene.leftOutDetail(3, 9));
    assertEquals(
        "About 1% of the world snapshot in this view is not drawn.",
        LocalScene.leftOutDetail(1, 1000), "a little is never said as nothing");
    assertEquals(
        "About 99% of the world snapshot in this view is not drawn.",
        LocalScene.leftOutDetail(999, 1000), "nearly all is never said as all");
    assertEquals(
        "None of the world snapshot in this view is drawn.", LocalScene.leftOutDetail(1, 1));
    assertEquals(
        "None of the world snapshot in this view is drawn.", LocalScene.leftOutDetail(9, 9));
    for (int leftOut = 1; leftOut <= 12; leftOut++) {
      String said = LocalScene.leftOutDetail(leftOut, 12);
      assertFalse(said.contains("tile"), said);
      assertTrue(said.contains("world snapshot"), said);
    }
    assertTrue(LocalScene.LEFT_OUT_MESSAGE.startsWith("Part of the world snapshot is not drawn"));

    // No snapshot is chosen, so no streamer of the scene's own speaks over what is said here.
    start(Optional.of(ARCHIVE));
    SwingUtilities.invokeAndWait(() -> {
      scene.showLeftOut(new TileStreamer.WorldProgress(6, 9, false, 3));
      assertEquals(LocalScene.leftOutDetail(3, 9), pane.previewNoticeDetails());
      // The view takes in twice as much, and the same three are left out.
      scene.showLeftOut(new TileStreamer.WorldProgress(15, 18, false, 3));
      assertEquals(
          "About 17% of the world snapshot in this view is not drawn.",
          pane.previewNoticeDetails());
      // While more is on its way the loading notice speaks, and this one waits.
      scene.showLeftOut(new TileStreamer.WorldProgress(10, 18, true, 3));
      assertEquals(null, pane.previewNoticeDetails());
      scene.showLeftOut(new TileStreamer.WorldProgress(18, 18, false, 0));
      assertEquals(null, pane.previewNoticeDetails());
    });
  }

  @Test
  void aPaneWithNoSizeYetIsGivenWholeTilesHoweverFarItsCameraIs() throws Exception {
    snapshotHead = WIDE_HEAD;
    context.set(selected(SNAPSHOT));
    start(Optional.of(ARCHIVE));
    await(() -> camera().x() == CENTER_X);
    var streamer = made.getFirst();
    int asked = channel.requests().size();
    var near = camera();
    SwingUtilities.invokeAndWait(() ->
        pane.moveTo(
            new Camera(near.x() + 3000, near.y(), near.z(), near.yaw(), near.pitch(), 3000)));
    // The move has driven the streamer once it has asked for the tiles of the wider view.
    await(() -> channel.requests().size() > asked);

    assertFalse(streamer.allSkins());
  }

  // ---- failures ----

  @Test
  void aRefusalFromTheServiceReachesTheReadoutAsOneLine() throws Exception {
    context.set(selected(SNAPSHOT));
    channel.failure = ServeError.of(-32801, "Content modified", Map.of());
    start(Optional.of(ARCHIVE));
    await(() -> paneTexts().contains("The world snapshot did not load."));
    onEdt(() -> assertTrue(scene.previewProgress().details().contains("Content modified")));
    assertTrue(made.get(0).meshes().isEmpty());
    SwingUtilities.invokeAndWait(scene::reconcile);
    assertTrue(
        paneTexts().contains("The world snapshot did not load."),
        "engine updates keep the tile error");
    var actions = new ArrayList<String>();
    SwingUtilities.invokeAndWait(() ->
        scene.attachActions(
            new ActionContext() {
              public void run(String id) {
                actions.add(id);
                if (id.equals("scene.retry-preview")) scene.retry();
              }

              public String commandLine(String id) {
                return null;
              }

              public void status(String text) {}
            }));
    channel.failure = null;
    click("Retry");
    assertEquals(List.of("scene.retry-preview"), actions);
    await(() -> made.size() == 2 && !made.getLast().meshes().isEmpty());
  }

  @Test
  void aLongOrMultilineFailureIsCutToOneShortLine() {
    var line = LocalScene.brief(new IOException("first line\nsecond line"));
    assertEquals("first line", line);
    var cut = LocalScene.brief(new IOException("x".repeat(500)));
    assertEquals(120, cut.length());
    assertTrue(cut.endsWith("…"));
    assertEquals("IllegalStateException", LocalScene.brief(new IllegalStateException()));
  }

  @Test
  void aSwitchingSceneShowsTheLastSourceAndIgnoresOneItReplaced() {
    var first = new Fixed();
    var second = new Fixed();
    var changes = new AtomicInteger();
    var scene = new SwitchingScene(first);
    scene.onChange(changes::incrementAndGet);
    first.fire();
    assertEquals(1, changes.get());

    scene.use(second);
    assertEquals(2, changes.get(), "replacing the source is a change");
    first.fire();
    assertEquals(2, changes.get(), "a replaced source no longer redraws the view");
    second.fire();
    assertEquals(3, changes.get());
    assertSame(second.atlas(), scene.atlas());

    scene.use(null);
    assertEquals(List.of(), scene.meshes());
    assertEquals(null, scene.atlas());
    assertNotSame(first.atlas(), scene.atlas());
  }

  // ---- fixtures ----

  private static final class Fixed implements SceneSource {
    private final List<Runnable> listeners = new ArrayList<>();
    private final TextureAtlas atlas = new TestScene().atlas();

    void fire() {
      listeners.forEach(Runnable::run);
    }

    @Override
    public TextureAtlas atlas() {
      return atlas;
    }

    @Override
    public List<TileMesh> meshes() {
      return List.of();
    }

    @Override
    public void onChange(Runnable listener) {
      listeners.add(listener);
    }
  }

  private void start(Optional<Path> archive) throws Exception {
    start(archive, CommandTestHooks.NO_ARCHIVE_STORE);
  }

  private void start(Optional<Path> archive, AssetArchiveStore store) throws Exception {
    start(archive, store, view -> {});
  }

  /// Builds the pane and the scene on the event thread, in a site that holds the tile and the head
  /// of a snapshot.
  private void start(Optional<Path> archive, AssetArchiveStore store, Consumer<View3dPane> before)
      throws Exception {
    start(archive, store, before, Theme.DARK);
  }

  private void start(
      Optional<Path> archive, AssetArchiveStore store, Consumer<View3dPane> before, Theme theme)
      throws Exception {
    site = temp.resolve("site");
    Files.createDirectories(site.resolve(".ae/scene/tiles"));
    Files.createDirectories(site.resolve(".ae/snapshots"));
    Files.copy(
        ROOT.resolve("demo/serve/scene/.ae/scene/tiles/" + TILE_KEY + ".json"),
        site.resolve(".ae/scene/tiles/" + TILE_KEY + ".json"));
    Files.writeString(site.resolve(".ae/snapshots/" + SNAPSHOT + ".json"), snapshotHead);
    var untextured =
        Files.readString(site.resolve(".ae/scene/tiles/" + TILE_KEY + ".json"))
            .replace("\"assets\":\"" + CONFORMANCE_ASSETS + "\"", "\"assets\":null")
            .replace("\"textures\":[\"minecraft:block/stone\"]", "\"textures\":[]")
            .replace("\"textures\":[0,0,0,0,0,0]", "\"textures\":[-1,-1,-1,-1,-1,-1]")
            .replace(
                "\"tints\":[-1,-1,-1,-1,-1,-1]",
                "\"tints\":[16711935,16711935,16711935,16711935,16711935,16711935]");
    Files.writeString(site.resolve(".ae/scene/tiles/" + UNTEXTURED_KEY + ".json"), untextured);
    var archiveStore = store;
    if (archive.isPresent() && store == CommandTestHooks.NO_ARCHIVE_STORE) {
      archiveStore = new AssetArchiveStore(temp.resolve("config/archive.txt"));
      archiveStore.save(archive.get());
    }
    var chosen = archiveStore;
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var switching = new SwitchingScene(null);
      pane = new View3dPane(switching, text -> {});
      before.accept(pane);
      scene =
          new LocalScene(
              site,
              lsp,
              chosen,
              games,
              pane,
              switching,
              (root, file, snapshot) -> {
                openedArchives.add(file);
                var world = TileStreamer.Config.world(root, file.map(Path::toString), snapshot);
                var streamer =
                    new TileStreamer(
                        new SceneClient(channel),
                        new TileStreamer.Config(
                            world.site(),
                            world.assets(),
                            world.compile(),
                            world.registry(),
                            world.snapshot(),
                            world.layers(),
                            world.near(),
                            world.maxTiles(),
                            budget > 0 ? budget : world.budgetBytes(),
                            world.workers(),
                            world.maxRequests()));
                made.add(streamer);
                return streamer;
              },
              pauseMillis);
      scenes.add(scene);
    });
    if (chosen.file() != null
        && context.get() != null
        && (state.get() == LanguageServer.State.READY
            || state.get() == LanguageServer.State.PAUSED)) await(() -> !made.isEmpty());
  }

  /// Journey runs 1 and 2: the 3D view named no cell. The scene finds the cell under the pointer
  /// from the tiles it already drew.
  @Test
  void pointingAtADrawnTileNamesACellOfIt() throws Exception {
    // The fixture tile is at the origin. A close view requests it from that snapshot area.
    snapshotHead = ORIGIN_HEAD;
    channel.originOnly = true;
    context.set(selected(SNAPSHOT));
    start(Optional.of(ARCHIVE));
    await(() -> !made.getFirst().meshes().isEmpty());
    flush();

    var face = highestFaceUp();
    String cell =
        (long) Math.floor(face[0])
            + ","
            + (long) Math.floor(face[1] - 0.25)
            + ","
            + (long) Math.floor(face[2]);

    SwingUtilities.invokeAndWait(() -> {
      pane.setSize(800, 520);
      layout(pane);
      // Looking down at the middle of that face, the middle of the view is over it.
      pane.moveTo(new Camera(face[0], face[1], face[2], 0.6, 0.8, 12));
    });
    View3dPaneTest.awaitCurrentSceneFrame(pane);
    SwingUtilities.invokeAndWait(() -> {
      movePointer(400, 260);
      assertTrue(pane.pointedCell().isEmpty(), "nothing is found before the pointer rests");
      pane.restPointerForTest();
      var pointed = pane.pointedCell().orElseThrow();
      assertEquals(cell, pointed.x() + "," + pointed.y() + "," + pointed.z());
      assertTrue(pane.readoutText().startsWith("Pointer X "), pane.readoutText());
    });

    // With the world hidden there is no face to point at.
    SwingUtilities.invokeAndWait(() -> {
      scene.showLayers(false, true);
      pane.restPointerForTest();
      assertTrue(pane.readoutText().startsWith("3D X "), pane.readoutText());
      assertTrue(pane.pointedCell().isEmpty(), "the hidden world's cell cannot be copied");
    });
  }

  /// The middle of the highest face of the drawn tiles that looks up.
  private double[] highestFaceUp() {
    double[] top = null;
    for (var mesh : made.getFirst().meshes()) {
      var vertices = mesh.vertices();
      for (int quad = 0; quad < mesh.quadCount(); quad++) {
        var corner = new double[4][3];
        for (int k = 0; k < 4; k++) {
          int at = vertices.position() + (quad * 4 + k) * 16;
          corner[k][0] = mesh.bounds().ox() + vertices.getShort(at) / 64.0;
          corner[k][1] = vertices.getShort(at + 2) / 64.0;
          corner[k][2] = mesh.bounds().oz() + vertices.getShort(at + 4) / 64.0;
        }
        boolean level = corner[0][1] == corner[1][1] && corner[1][1] == corner[2][1];
        double up =
            (corner[1][2] - corner[0][2]) * (corner[2][0] - corner[0][0])
                - (corner[1][0] - corner[0][0]) * (corner[2][2] - corner[0][2]);
        if (!level || up <= 0 || (top != null && top[1] >= corner[0][1])) continue;
        top =
            new double[] {
              (corner[0][0] + corner[2][0]) / 2, corner[0][1], (corner[0][2] + corner[2][2]) / 2
            };
      }
    }
    assertTrue(top != null, "the tile has a face that looks up");
    return top;
  }

  private void pointAt(int x, int y) {
    movePointer(x, y);
    pane.restPointerForTest();
  }

  private void movePointer(int x, int y) {
    assertTrue(pane.editBounds().contains(x, y), pane.editBounds().toString());
    pane.dispatchEvent(
        new MouseEvent(
            pane, MouseEvent.MOUSE_MOVED, System.currentTimeMillis(), 0, x, y, 0, false));
  }

  /// Once a block is under half a pixel every tile is a skin, so the ground under the pointer has
  /// no level to name anywhere in the view: the row gives X and Z, and Copy position says why it
  /// has nothing to copy. The tile is the one the camera looks at, which is whole from any distance
  /// until then, so it is the size of a block that takes its level away and not how far the tile
  /// is.
  @Test
  void onceEveryTileIsASkinThePointerGivesXAndZAndNoPositionToCopy() throws Exception {
    snapshotHead = ORIGIN_HEAD;
    // One tile of terrain, where the file says it is, and none anywhere else.
    channel.originOnly = true;
    context.set(selected(SNAPSHOT));
    // A pane of odd width and height has a middle pixel whose ray is the camera's own line of
    // sight, so the pointer there is over the point the camera looks at, at any distance.
    start(
        Optional.of(ARCHIVE),
        CommandTestHooks.NO_ARCHIVE_STORE,
        view -> {
          view.setSize(801, 601);
          layout(view);
        });
    var streamer = made.getFirst();
    double pixelsAtOneBlock = Camera.blockPixels(601, 1);
    // The middle of the top of the tile's one block, at 1, 1, 1.
    double[] face = {1.5, 2, 1.5};
    var cell = new Point(1, 1, 1);

    // A block is 0.55 pixels: over the half pixel, so the tile the camera looks at is whole.
    SwingUtilities.invokeAndWait(() ->
        pane.moveTo(new Camera(face[0], face[1], face[2], 0.6, 0.8, pixelsAtOneBlock / 0.55)));
    await(() -> !scene.drivePending() && streamer.idle() && streamer.meshes().size() == 1);
    assertFalse(streamer.allSkins());
    View3dPaneTest.awaitCurrentSceneFrame(pane);
    SwingUtilities.invokeAndWait(() -> {
      pointAt(400, 300);
      var text = pane.readoutText();
      assertTrue(text.startsWith("Pointer X 1 Y 1 Z 1"), text);
      assertEquals(Optional.of(cell), pane.pointedCell());
      Assertions.assertNull(pane.copyPositionUnavailable());
    });

    // A little farther a block is 0.45 pixels, and the same tile is a skin.
    SwingUtilities.invokeAndWait(() ->
        pane.moveTo(new Camera(face[0], face[1], face[2], 0.6, 0.8, pixelsAtOneBlock / 0.45)));
    await(() -> streamer.allSkins() && !scene.drivePending() && streamer.idle());
    await(() -> streamer.meshes().size() == 1);
    View3dPaneTest.awaitCurrentSceneFrame(pane);
    SwingUtilities.invokeAndWait(() -> {
      pointAt(400, 300);
      var text = pane.readoutText();
      assertTrue(text.startsWith("Pointer X 1 Z 1 "), text);
      assertFalse(text.contains(" Y "), text);
      assertTrue(text.contains("Height shows on nearer ground"), text);
      assertTrue(pane.pointedCell().isEmpty(), "the cell copied near is not kept");
      assertEquals(
          "Point at nearer ground to copy a position. Far ground is drawn without its height.",
          pane.copyPositionUnavailable());
    });

    // Back over the size at which the near tiles are whole again, the level is named again.
    SwingUtilities.invokeAndWait(
        () -> pane.moveTo(new Camera(face[0], face[1], face[2], 0.6, 0.8, pixelsAtOneBlock / 0.7)));
    await(() ->
        !streamer.allSkins()
            && !scene.drivePending()
            && streamer.idle()
            && streamer.meshes().size() == 1);
    View3dPaneTest.awaitCurrentSceneFrame(pane);
    SwingUtilities.invokeAndWait(() -> {
      pointAt(400, 300);
      assertEquals(Optional.of(cell), pane.pointedCell());
    });
  }

  /// The demo's recorded scene and a local site's scene answer the pointer with one search, so the
  /// floor under a tile is no cell in either.
  @Test
  void theSearchEveryScenesPointerUsesNamesNoCellOnTheFloorUnderATile() {
    var down = new Ray(new double[] {4.5, 20, 4.5}, new double[] {0, -1, 0});
    var ground = square(5, 0);
    var floor = square(5, VertexLayout.FLAG_BACKSTOP);

    var named =
        LocalScene.pointerPick(down, null, List.of(ground), distance -> false, Optional.empty());
    assertEquals(new Point(4, 4, 4), named.find(() -> false).orElseThrow().cell());
    var none =
        LocalScene.pointerPick(down, null, List.of(floor), distance -> false, Optional.empty());
    assertEquals(Optional.empty(), none.find(() -> false));
  }

  /// A tile at the origin with one face that looks up, eight blocks square at `y` blocks, with
  /// `flags` in its vertices.
  private static TileMesh square(int y, int flags) {
    var vertices =
        ByteBuffer.allocateDirect(4 * TileMesh.VERTEX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    int[][] corners = {{0, 0}, {0, 8}, {8, 8}, {8, 0}};
    for (var corner : corners) {
      vertices
          .putShort((short) (corner[0] * 64))
          .putShort((short) (y * 64))
          .putShort((short) (corner[1] * 64));
      vertices.putInt(0).putShort((short) flags).putInt(-1);
    }
    vertices.flip();
    return new TileMesh("square", 0, vertices, 1, new Bounds(0, 0, y, y));
  }

  @Test
  void aCellOfTheDesignIsNamedOnlyWhenItIsInFrontOfTheWorldsFace() {
    var ray = new Ray(new double[] {5.5, 20, 7.5}, new double[] {0, -1, 0});
    var ground = new WorldCellPick.Hit(new Point(5, 3, 7), 16, true);
    IntFunction<Optional<DesignLayer.Picked>> design =
        y -> Optional.of(new DesignLayer.Picked(5, y, 7, List.of("wall"), null, false, false));
    var wallAbove = LocalScene.nearest(ray, ground, design.apply(9)).orElseThrow();
    assertEquals(new Point(5, 9, 7), wallAbove.cell());
    assertEquals("wall", wallAbove.element(), "the element is the one the design layer holds");
    var buried = LocalScene.nearest(ray, ground, design.apply(1)).orElseThrow();
    assertEquals(new Point(5, 3, 7), buried.cell());
    Assertions.assertNull(buried.element(), "the ground hides a cell under it");
    assertEquals("wall", LocalScene.nearest(ray, null, design.apply(1)).orElseThrow().element());
    Assertions.assertNull(
        LocalScene.nearest(ray, ground, Optional.empty()).orElseThrow().element());
    assertEquals(Optional.empty(), LocalScene.nearest(ray, null, Optional.empty()));
    // The floor under a tile is no cell. It hides a cell of the design behind it, as the ground
    // does, and one in front of it is named.
    var floor = new WorldCellPick.Hit(null, 16, false);
    assertEquals(Optional.empty(), LocalScene.nearest(ray, floor, Optional.empty()));
    assertEquals(Optional.empty(), LocalScene.nearest(ray, floor, design.apply(1)));
    assertEquals("wall", LocalScene.nearest(ray, floor, design.apply(9)).orElseThrow().element());
    // Far ground keeps saying that its level is not a cell's.
    var far = new WorldCellPick.Hit(new Point(5, 3, 7), 16, false);
    assertFalse(LocalScene.nearest(ray, far, Optional.empty()).orElseThrow().exact());
    assertTrue(LocalScene.nearest(ray, far, design.apply(9)).orElseThrow().exact());
  }

  private <T> T onEdt(Supplier<T> read) throws Exception {
    var value = new AtomicReference<T>();
    SwingUtilities.invokeAndWait(() -> value.set(read.get()));
    return value.get();
  }

  private Camera camera() throws Exception {
    var camera = new AtomicReference<Camera>();
    SwingUtilities.invokeAndWait(() -> camera.set(pane.camera()));
    return camera.get();
  }

  private List<String> paneTexts() throws Exception {
    var texts = new ArrayList<String>();
    SwingUtilities.invokeAndWait(() -> collect(pane, texts));
    return texts;
  }

  private static void collect(Component component, List<String> texts) {
    if (component instanceof JLabel label && label.getText() != null) texts.add(label.getText());
    if (component instanceof JTextComponent text && text.getText() != null)
      texts.add(text.getText());
    if (component instanceof Container container)
      for (var child : container.getComponents()) collect(child, texts);
  }

  private void click(String label) throws Exception {
    SwingUtilities.invokeAndWait(() -> button(pane, label).doClick());
  }

  private static JButton button(Component component, String label) {
    if (component instanceof JButton button
        && button.isVisible()
        && (label.equals(button.getText())
            || label.equals(button.getAccessibleContext().getAccessibleName()))) return button;
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        var found = button(child, label);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static void onEdt(Runnable action) throws Exception {
    var pulse = new FutureTask<>(action, null);
    SwingUtilities.invokeLater(pulse);
    pulse.get(2, TimeUnit.SECONDS);
  }

  private static void flush() throws Exception {
    SwingUtilities.invokeAndWait(() -> {});
  }

  /// Waits for a condition that depends on other threads, with a limit so a failure is a failure
  /// and not a hang.
  private static void await(CheckedCondition condition) throws Exception {
    long deadline = System.nanoTime() + 20_000_000_000L;
    while (!condition.holds()) {
      flush();
      if (System.nanoTime() > deadline) throw new AssertionError("The condition never held.");
      Thread.sleep(10);
    }
  }

  @FunctionalInterface
  private interface CheckedCondition {
    boolean holds() throws Exception;
  }

  // ---- the archive known for the site's game ----

  private static final String REGISTRY = "ab".repeat(32);

  /// Sites on the same game version can share an archive unless the site selects its own.
  @Test
  void aSiteWithNoArchiveDrawsWithTheArchiveBuiltForItsGame() throws Exception {
    var known = archiveFor("1.20.1");
    knowFor("1.20.1", known);
    blockListOf("1.20.1");
    start(Optional.empty(), new AssetArchiveStore(temp.resolve("config/site.txt")));
    assertEquals(List.of(Optional.of(known)), openedArchives);
    var selected = new AtomicReference<Optional<Path>>();
    SwingUtilities.invokeAndWait(() -> selected.set(scene.selectedArchive()));
    assertEquals(Optional.of(known), selected.get());
    // Nothing is saved for the site: the archive is the game's, not a choice made for it.
    assertFalse(Files.exists(temp.resolve("config/site.txt")));
  }

  /// Resolve a block list digest prefix before choosing the archive for its game version.
  @Test
  void aBlockListNamedByAPrefixOfItsDigestFindsTheArchiveForItsGame() throws Exception {
    var known = archiveFor("1.20.1");
    knowFor("1.20.1", known);
    blockListOf("1.20.1");
    context.set(
        new LanguageContext(
            1,
            new LanguageContext.Input(SNAPSHOT, "client"),
            new LanguageContext.Input(REGISTRY.substring(0, 6), "command_line")));
    start(Optional.empty(), new AssetArchiveStore(temp.resolve("config/site.txt")));
    assertEquals(List.of(Optional.of(known)), openedArchives);
  }

  /// A prefix that names two stored block lists names none the engine would read.
  @Test
  void aBlockListPrefixThatNamesTwoFindsNoArchive() throws Exception {
    knowFor("1.20.1", archiveFor("1.20.1"));
    blockListOf("1.20.1");
    Files.writeString(
        temp.resolve("site/.ae/registry/" + "ab".repeat(31) + "cd.json"),
        "{\"game\":\"1.20.1\",\"mods\":{},\"blocks\":{}}");
    context.set(
        new LanguageContext(
            1,
            new LanguageContext.Input(SNAPSHOT, "client"),
            new LanguageContext.Input("abab", "command_line")));
    start(Optional.empty(), new AssetArchiveStore(temp.resolve("config/site.txt")));
    assertEquals(List.of(Optional.empty()), openedArchives);
  }

  /// The remembered path is a file anyone can replace, so an archive built for another version is
  /// never drawn with, whatever it is remembered for.
  @Test
  void anArchiveBuiltForAnotherVersionIsNeverUsed() throws Exception {
    knowFor("1.20.1", archiveFor("1.19"));
    blockListOf("1.20.1");
    start(Optional.empty(), new AssetArchiveStore(temp.resolve("config/site.txt")));
    assertEquals(List.of(Optional.empty()), openedArchives);
  }

  @Test
  void aSiteOfAnotherGameDoesNotBorrowTheArchive() throws Exception {
    knowFor("1.20.1", archiveFor("1.20.1"));
    blockListOf("1.19");
    start(Optional.empty(), new AssetArchiveStore(temp.resolve("config/site.txt")));
    assertEquals(List.of(Optional.empty()), openedArchives);
  }

  @Test
  void clearingTheAcceptedBlockListDropsTheArchiveBorrowedForIt() throws Exception {
    var known = archiveFor("1.20.1");
    knowFor("1.20.1", known);
    blockListOf("1.20.1");
    start(Optional.empty());
    await(() -> openedArchives.contains(Optional.of(known)));
    onEdt(() -> {
      context.set(selected(SNAPSHOT));
      scene.reconcile();
      assertEquals(Optional.empty(), scene.selectedArchive());
    });
    assertEquals(List.of(Optional.of(known), Optional.empty()), openedArchives);
  }

  @Test
  void anArchiveTheBuilderRemovedIsNotTakenUpAgain() throws Exception {
    knowFor("1.20.1", archiveFor("1.20.1"));
    blockListOf("1.20.1");
    var store = new AssetArchiveStore(temp.resolve("config/site.txt"));
    store.save(ARCHIVE);
    store.clear();
    start(Optional.empty(), store);
    assertEquals(List.of(Optional.empty()), openedArchives);
  }

  @Test
  void retryCanFindAnArchiveInstalledAfterTheSiteWasOpened() throws Exception {
    var known = archiveFor("1.20.1");
    games = GameAssets.in(temp.resolve("config"));
    blockListOf("1.20.1");
    var store = new AssetArchiveStore(temp.resolve("config/site.txt"));
    start(Optional.empty(), store);
    assertEquals(List.of(Optional.empty()), openedArchives);
    games.remember("1.20.1", known);
    onEdt(scene::retry);
    await(() -> made.size() == 2);
    assertEquals(List.of(Optional.empty(), Optional.of(known)), openedArchives);
    assertFalse(Files.exists(store.file()));
  }

  /// The test archive with the record `ae assets build` writes, naming `game`.
  private Path archiveFor(String game) throws Exception {
    var out = temp.resolve("built-" + game + ".zip");
    try (var in = new ZipFile(ARCHIVE.toFile());
        var zip = new ZipOutputStream(Files.newOutputStream(out))) {
      zip.putNextEntry(new ZipEntry("assembly-assets.json"));
      zip.write(("{\"game\":\"" + game + "\",\"sources\":[]}").getBytes());
      zip.closeEntry();
      for (var entries = in.entries(); entries.hasMoreElements(); ) {
        var entry = entries.nextElement();
        zip.putNextEntry(new ZipEntry(entry.getName()));
        try (var bytes = in.getInputStream(entry)) {
          bytes.transferTo(zip);
        }
        zip.closeEntry();
      }
    }
    return out;
  }

  private void knowFor(String game, Path archive) throws Exception {
    games = GameAssets.in(temp.resolve("config"));
    games.remember(game, archive);
  }

  /// The site's block list, of `game`, chosen with the snapshot.
  private void blockListOf(String game) throws Exception {
    var registry = Files.createDirectories(temp.resolve("site/.ae/registry"));
    Files.writeString(
        registry.resolve(REGISTRY + ".json"),
        "{\"game\":\"" + game + "\",\"mods\":{\"minecraft\":\"" + game + "\"},\"blocks\":{}}");
    context.set(
        new LanguageContext(
            1,
            new LanguageContext.Input(SNAPSHOT, "client"),
            new LanguageContext.Input(REGISTRY, "client")));
  }

  private static LanguageContext selected(String snapshot) {
    return new LanguageContext(1, new LanguageContext.Input(snapshot, "client"), null);
  }

  /// A language service that has a state and a context and nothing else.
  private static LanguageServer server(
      AtomicReference<LanguageServer.State> state,
      AtomicReference<LanguageContext> context,
      AtomicReference<List<LanguageServer.Element>> elements,
      AtomicBoolean elementsStale,
      AtomicBoolean restartCanHelp) {
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "state" -> state.get();
                  case "restartCanHelp" -> restartCanHelp.get();
                  case "context" -> Optional.ofNullable(context.get());
                  case "elements" -> elements.get();
                  case "elementsSnapshot" -> Optional.empty();
                  case "elementsStale" -> elementsStale.get();
                  case "designCurrent" ->
                      state.get() == LanguageServer.State.PAUSED || !elementsStale.get();
                  case "checkingDesign" ->
                      state.get() == LanguageServer.State.READY && elementsStale.get();
                  case "onChange" -> (Runnable) () -> {};
                  case "close" -> null;
                  default -> throw new UnsupportedOperationException(method.getName());
                });
  }

  /// A stand-in for `ae serve` that answers each tile request with one tile of the real file, the
  /// first of the region, and remembers the regions asked for.
  private static final class SceneChannel implements ServeChannel {
    record Region(long minX, long minZ, long maxX, long maxZ) {}

    volatile boolean hold;
    // Answer with the tile only for a region that holds the origin, as the tile there, which is
    // where the file says it is. Any other region has no terrain. Without this every region is
    // answered with the same tile, and they are all drawn over each other at the origin.
    volatile boolean originOnly;
    // Requests after the first this many wait, so a part of the world arrives and the rest does
    // not.
    volatile int answerFirst = Integer.MAX_VALUE;
    volatile Throwable failure;
    private final List<Region> requests = Collections.synchronizedList(new ArrayList<>());
    private final List<Runnable> held = Collections.synchronizedList(new ArrayList<>());

    List<Region> requests() {
      synchronized (requests) {
        return List.copyOf(requests);
      }
    }

    void release() {
      hold = false;
      List<Runnable> now;
      synchronized (held) {
        now = List.copyOf(held);
        held.clear();
      }
      now.forEach(Runnable::run);
    }

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      var region = Json.object(params.get("region"));
      var min = Json.array(region.get("min"));
      var max = Json.array(region.get("max"));
      requests.add(
          new Region((Long) min.get(0), (Long) min.get(2), (Long) max.get(0), (Long) max.get(2)));
      if (failure != null) return CompletableFuture.failedFuture(failure);
      var reply = new CompletableFuture<Object>();
      long minX = (Long) min.get(0);
      long minZ = (Long) min.get(2);
      boolean holdsOrigin =
          minX <= 0 && minZ <= 0 && (Long) max.get(0) >= 0 && (Long) max.get(2) >= 0;
      Runnable answer =
          () ->
              reply.complete(
                  !originOnly
                      ? result(params, minX, minZ)
                      : holdsOrigin ? result(params, 0, 0) : noTiles(params));
      if (hold || requests.size() > answerFirst) held.add(answer);
      else answer.run();
      return reply;
    }

    private static Object noTiles(Map<String, Object> params) {
      var result = new LinkedHashMap<String, Object>(Json.object(result(params, 0, 0)));
      result.put("tiles", List.of());
      return result;
    }

    private static Object result(Map<String, Object> params, long x, long z) {
      boolean textured = params.get("assets") != null;
      var key = textured ? TILE_KEY : UNTEXTURED_KEY;
      var tile = new LinkedHashMap<String, Object>();
      tile.put("built", true);
      tile.put("detail", params.get("detail"));
      tile.put("key", "sha256:" + key);
      tile.put("layer", "world");
      tile.put("path", ".ae/scene/tiles/" + key + ".json");
      tile.put("quads", 6L);
      tile.put("tx", Math.floorDiv(x, 64L));
      tile.put("tz", Math.floorDiv(z, 64L));
      var result = new LinkedHashMap<String, Object>();
      result.put("assets", textured ? CONFORMANCE_ASSETS : null);
      result.put("compile", null);
      result.put("stale", false);
      result.put("tiles", List.of(tile));
      result.put("versions", Map.of());
      return result;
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
}
