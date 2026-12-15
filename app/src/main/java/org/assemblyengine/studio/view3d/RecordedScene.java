package org.assemblyengine.studio.view3d;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.SceneClient.TilesRequest;
import org.assemblyengine.studio.serve.SceneTile;

/// A [SceneSource] of world and design tiles the engine wrote earlier.
///
/// It asks a [SceneClient] for each request it is given, which for the demo replays the engine's
/// recorded replies, reads the tile files they name and builds them with the same [MeshBuilder] and
/// [AtlasBuilder] a live scene uses. There is no process, and nothing is asked for again: the tiles
/// are loaded once, in the background, and the listeners hear when they are in.
///
/// The asset archive is optional. When the archive at hand is the one the tiles were built with,
/// which its SHA-256 says, the quads are textured. Otherwise every texture is one flat gray, so the
/// terrain shows its shape and light instead of the fallback color a missing texture gets. The
/// archive is the game's own artwork, so the demo does not carry it.
public final class RecordedScene implements SceneSource, AutoCloseable {
  // A stone gray, the commonest block of the recorded terrain, for the flat atlas.
  private static final int FLAT_GRAY = 0xA8A8A8;

  private static final String SHA_256 = "sha256:";
  private static final ThreadPoolExecutor LOADERS =
      new ThreadPoolExecutor(
          2,
          2,
          0,
          TimeUnit.SECONDS,
          new ArrayBlockingQueue<>(8),
          Thread.ofPlatform().daemon().name("studio-recorded-scene-", 0).factory());
  private static final ScheduledThreadPoolExecutor DEADLINES =
      new ScheduledThreadPoolExecutor(
          1, Thread.ofPlatform().daemon().name("studio-recorded-deadline").factory());

  static {
    DEADLINES.setRemoveOnCancelPolicy(true);
  }

  private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
  private final CompletableFuture<Void> loaded = new CompletableFuture<>();
  private final AtomicBoolean settled = new AtomicBoolean();
  private volatile Loaded content = Loaded.EMPTY;
  private volatile boolean closed;
  private final FutureTask<Void> loader;

  /// Starts loading the tiles the requests name.
  ///
  /// @param client where the tile lists come from
  /// @param site the site directory the listed tile paths are relative to
  /// @param requests the tile lists to ask for, in order, which must agree on the asset archive
  /// @param archive the asset archive at hand, if there is one
  public RecordedScene(
      SceneClient client, Path site, List<TilesRequest> requests, Optional<Path> archive) {
    this(client, site, requests, archive, List.of());
  }

  /// Uses the recorded placed cells as a solid, untextured design when the replay supplies world
  /// tiles alone. The cut views still get their terrain only from those world tiles.
  public RecordedScene(
      SceneClient client,
      Path site,
      List<TilesRequest> requests,
      Optional<Path> archive,
      List<Run> placedCells) {
    var requested = List.copyOf(requests);
    var cells = List.copyOf(placedCells);
    loader =
        new FutureTask<>(
            () -> {
              try {
                var result = load(client, site, requested, archive, cells);
                if (settled.compareAndSet(false, true)) {
                  synchronized (this) {
                    if (!closed) content = result;
                  }
                  loaded.complete(null);
                  for (var listener : listeners) listener.run();
                }
              } catch (Throwable failure) {
                finishFailure(failure);
                if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                if (failure instanceof Error fatal) {
                  var thread = Thread.currentThread();
                  thread.getUncaughtExceptionHandler().uncaughtException(thread, fatal);
                }
              }
            },
            null);
    var deadline =
        DEADLINES.schedule(
            () -> {
              if (finishFailure(
                  new TimeoutException("The recorded preview did not load in time."))) {
                if (LOADERS.remove(loader)) loader.cancel(false);
                else SceneClient.interruptRead(loader);
              }
            },
            60,
            TimeUnit.SECONDS);
    loaded.whenComplete((ignored, failure) -> deadline.cancel(false));
    try {
      LOADERS.execute(loader);
    } catch (RejectedExecutionException refused) {
      finishFailure(refused);
    }
  }

  private boolean finishFailure(Throwable failure) {
    if (!settled.compareAndSet(false, true)) return false;
    loaded.completeExceptionally(failure);
    return true;
  }

  /// Frees the scene's meshes and atlas, which are direct memory the garbage collector would
  /// otherwise keep for as long as anything still holds the scene, and stops loading. The scene
  /// then draws nothing. Safe to call twice.
  @Override
  public void close() {
    synchronized (this) {
      closed = true;
      content = Loaded.EMPTY;
    }
    if (settled.compareAndSet(false, true)) loaded.cancel(false);
    if (LOADERS.remove(loader)) loader.cancel(false);
    else SceneClient.interruptRead(loader);
    listeners.clear();
  }

  private record Loaded(
      AtlasBuilder atlas, List<TileMesh> world, List<TileMesh> design, boolean textured) {
    private static final Loaded EMPTY = new Loaded(null, List.of(), List.of(), false);
  }

  private Loaded load(
      SceneClient client,
      Path site,
      List<TilesRequest> requests,
      Optional<Path> archive,
      List<Run> placedCells)
      throws IOException, InterruptedException {
    var world = new ArrayList<TileMesh>();
    var design = new ArrayList<TileMesh>();
    AtlasBuilder builder = null;
    boolean hasTextures = false;
    for (var request : requests) {
      if (closed) throw new InterruptedException("The recorded scene was closed");
      var reply = join(client.tiles(request));
      if (builder == null) {
        String name = reply.assets().orElse(AtlasBuilder.NO_ARCHIVE);
        hasTextures =
            reply.assets().isPresent() && archive.isPresent() && matches(archive.get(), name);
        builder =
            hasTextures ? new AtlasBuilder(name, archive) : AtlasBuilder.flat(name, FLAT_GRAY);
      } else {
        String name = reply.assets().orElse(AtlasBuilder.NO_ARCHIVE);
        if (!builder.fingerprint().equals(name))
          throw new IOException(
              "Recorded replies name different asset archives: "
                  + builder.fingerprint()
                  + " and "
                  + name);
      }
      for (var ref : reply.tiles()) {
        var tile = SceneTile.read(site, ref.path());
        String name = tile.assets().orElse(AtlasBuilder.NO_ARCHIVE);
        if (!name.equals(builder.fingerprint()))
          throw new IOException(
              "Recorded tile "
                  + ref.path()
                  + " names asset archive "
                  + name
                  + "; expected "
                  + builder.fingerprint());
        if (closed) throw new InterruptedException("The recorded scene was closed");
        if (tile.layer() != ref.layer())
          throw new IOException("Recorded tile layer does not match its reply: " + ref.path());
        // Top and Side already draw the design's recorded cells. Their terrain underlay must
        // project only the world, so a roof never enters the slice as a piece of ground.
        var layer = ref.layer() == SceneTile.Layer.WORLD ? world : design;
        layer.add(MeshBuilder.build(ref.key(), tile, builder).mesh());
      }
    }
    if (design.isEmpty() && !placedCells.isEmpty())
      design.addAll(HighlightMesh.buildSolid("recorded-design", placedCells, FLAT_GRAY));
    return new Loaded(builder, List.copyOf(world), List.copyOf(design), hasTextures);
  }

  private static <T> T join(CompletableFuture<T> future) throws IOException, InterruptedException {
    try {
      return future.get(30, TimeUnit.SECONDS);
    } catch (TimeoutException expired) {
      future.cancel(false);
      throw new IOException("The recorded engine reply did not arrive in time.", expired);
    } catch (ExecutionException failed) {
      var cause = failed.getCause();
      if (cause instanceof IOException io) throw io;
      throw new IOException("Could not read the recorded tile reply: " + cause, cause);
    }
  }

  /// Whether the file is the archive the fingerprint names, which is the SHA-256 of its bytes.
  private static boolean matches(Path file, String fingerprint) throws IOException {
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || !fingerprint.startsWith(SHA_256))
      return false;
    try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      var digest = MessageDigest.getInstance("SHA-256");
      byte[] chunk = new byte[1 << 16];
      for (int n = in.read(chunk); n >= 0; n = in.read(chunk)) digest.update(chunk, 0, n);
      return HexFormat.of()
          .formatHex(digest.digest())
          .equals(fingerprint.substring(SHA_256.length()));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  /// A future that completes when every tile is built, or fails with the reason one was not. A seam
  /// for tests, which would otherwise sleep until the scene is in.
  public CompletableFuture<Void> loaded() {
    return loaded;
  }

  /// Whether the quads have their textures, as against the flat gray.
  public boolean textured() {
    return content.textured();
  }

  /// Calls the listener on failure, including one that arrived before it was added.
  public void onFailure(Consumer<Throwable> listener) {
    loaded.whenComplete((ignored, failure) -> {
      if (failure != null && !loaded.isCancelled()) listener.accept(failure);
    });
  }

  @Override
  public TextureAtlas atlas() {
    var current = content.atlas();
    return current == null ? null : current.atlas();
  }

  @Override
  public List<TileMesh> meshes() {
    return content.world();
  }

  @Override
  public List<TileMesh> designMeshes() {
    return content.design();
  }

  @Override
  public void onChange(Runnable listener) {
    listeners.add(listener);
    // A view that subscribes after the tiles came in would otherwise never hear of them.
    if (loaded.isDone() && !loaded.isCompletedExceptionally()) Thread.startVirtualThread(listener);
  }
}
