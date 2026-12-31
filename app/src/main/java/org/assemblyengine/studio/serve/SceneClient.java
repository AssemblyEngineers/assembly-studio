package org.assemblyengine.studio.serve;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.assemblyengine.studio.contracts.ContractSchema;

/// The `ae/scene/` namespace of `ae serve`: the tile files a scene view draws and the cells the
/// design plans to set. The engine writes the files under `.ae/scene/` or the corresponding world
/// store, and a reply gives their paths.
///
/// Futures complete on the thread that reads the connection, not the event dispatch thread.
public final class SceneClient {
  private static final ContractSchema RESULTS = ContractSchema.named("scene-results");

  // A filesystem that ignores interruption must not create a new blocked thread for every read.
  private static final ThreadPoolExecutor READS =
      new ThreadPoolExecutor(
          4,
          4,
          0,
          TimeUnit.SECONDS,
          new ArrayBlockingQueue<>(32),
          Thread.ofPlatform().daemon().name("studio-scene-read-", 0).factory());
  private static final ThreadPoolExecutor INTERRUPTS =
      new ThreadPoolExecutor(
          2,
          2,
          0,
          TimeUnit.SECONDS,
          new ArrayBlockingQueue<>(64),
          Thread.ofPlatform().daemon().name("studio-abandon-read-", 0).factory());

  /// A filesystem provider may close its channel inline during interrupt. Never interrupt a running
  /// file task on the event thread, in a scene lock, or on a deadline scheduler.
  public static void interruptRead(Future<?> task) {
    try {
      INTERRUPTS.execute(() -> task.cancel(true));
    } catch (RejectedExecutionException busy) {
      task.cancel(false);
    }
  }

  @FunctionalInterface
  private interface FileRead<T> {
    T read() throws IOException;
  }

  private static <T> CompletableFuture<T> readFile(String path, FileRead<T> read) {
    var result = new CompletableFuture<T>();
    var task =
        new FutureTask<Void>(
            () -> {
              try {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException(path);
                result.complete(read.read());
              } catch (Throwable failure) {
                result.completeExceptionally(failure);
                if (failure instanceof Error fatal) {
                  var thread = Thread.currentThread();
                  thread.getUncaughtExceptionHandler().uncaughtException(thread, fatal);
                }
              }
            },
            null);
    result
        .orTimeout(30, TimeUnit.SECONDS)
        .whenComplete((value, failure) -> {
          if (failure instanceof java.util.concurrent.TimeoutException || result.isCancelled()) {
            if (READS.remove(task)) task.cancel(false);
            else interruptRead(task);
          }
        });
    try {
      READS.execute(task);
    } catch (RejectedExecutionException refused) {
      result.completeExceptionally(refused);
    }
    return result;
  }

  private final ServeChannel channel;

  public SceneClient(ServeChannel channel) {
    this.channel = channel;
  }

  /// The parameters of `ae/scene/tiles`, all of which the request must carry.
  ///
  /// @param assets the asset archive's path, relative to the site directory unless absolute, or
  ///   empty for none
  /// @param compile the identity of the retained compile, which a `design` layer needs, or empty
  /// @param detail 0 or 1
  /// @param layers each layer at most once, in the order the tiles come back
  /// @param region the cells to cover, whose `y` bounds do not change the tiles
  /// @param registry a selector naming a stored registry dump, or empty for none
  /// @param snapshot a selector naming a stored snapshot
  public record TilesRequest(
      Optional<String> assets,
      Optional<String> compile,
      int detail,
      List<SceneTile.Layer> layers,
      Span region,
      Optional<String> registry,
      String snapshot) {
    public TilesRequest {
      layers = List.copyOf(layers);
    }

    Map<String, Object> toJson() {
      var json = new LinkedHashMap<String, Object>();
      json.put("assets", assets.orElse(null));
      json.put("compile", compile.orElse(null));
      json.put("detail", (long) detail);
      json.put("layers", layers.stream().map(SceneTile.Layer::word).toList());
      json.put("region", region.toJson());
      json.put("registry", registry.orElse(null));
      json.put("snapshot", snapshot);
      return json;
    }
  }

  /// One tile a reply lists.
  ///
  /// @param built whether this request wrote the file, as against finding it in the store
  /// @param key the fingerprint of the tile's key
  /// @param path the tile file, relative to the site directory
  /// @param quads the count of quads in the file
  public record TileRef(
      boolean built,
      int detail,
      String key,
      SceneTile.Layer layer,
      String path,
      long quads,
      long tx,
      long tz) {
    /// Reads the tile on a bounded worker. Cancelling the future interrupts the read.
    public CompletableFuture<SceneTile> load(Path site) {
      return readFile(path, () -> SceneTile.read(site, path));
    }
  }

  /// The result of `ae/scene/tiles`.
  ///
  /// @param assets the fingerprint of the asset archive, or empty when the request named none
  /// @param compile the identity of the retained compile the design layer was built from, or empty
  ///   without that layer
  /// @param stale the retained compile's status, `false` without the design layer
  /// @param tiles the tiles of each layer in the order of the request, each layer's in ascending
  ///   `tz` and then `tx`
  /// @param versions the buffer versions of the retained compile, empty without the design layer
  public record Tiles(
      Optional<String> assets,
      Optional<String> compile,
      boolean stale,
      List<TileRef> tiles,
      Map<String, Integer> versions) {
    public Tiles {
      tiles = List.copyOf(tiles);
      versions = Map.copyOf(versions);
    }

    static Tiles of(Object json) {
      var tiles =
          Wire.array(json, "tiles").stream()
              .map(tile ->
                  new TileRef(
                      Wire.flag(tile, "built"),
                      (int) Wire.integer(tile, "detail"),
                      Wire.string(tile, "key"),
                      SceneTile.Layer.ofWord(Wire.string(tile, "layer")),
                      Wire.string(tile, "path"),
                      Wire.integer(tile, "quads"),
                      Wire.integer(tile, "tx"),
                      Wire.integer(tile, "tz")))
              .toList();
      return new Tiles(
          Wire.optionalString(json, "assets"),
          Wire.optionalString(json, "compile"),
          Wire.flag(json, "stale"),
          tiles,
          Wire.versions(json, "versions"));
    }
  }

  /// The result of `ae/scene/designCells`.
  ///
  /// @param built whether this request wrote the file
  /// @param path the cells file, relative to the site directory
  /// @param runs the count of runs in the file
  public record DesignCells(
      boolean built,
      String compile,
      String path,
      long runs,
      boolean stale,
      Map<String, Integer> versions) {
    public DesignCells {
      versions = Map.copyOf(versions);
    }

    /// Reads cells on a bounded worker. Cancelling the future interrupts the read.
    public CompletableFuture<DesignCellsFile> load(Path site) {
      return readFile(path, () -> DesignCellsFile.read(site, path));
    }

    /// Prepares a view of the file on the same bounded worker, before publishing it.
    public <T> CompletableFuture<T> load(Path site, Function<DesignCellsFile, T> prepare) {
      return readFile(path, () -> prepare.apply(DesignCellsFile.read(site, path)));
    }

    static DesignCells of(Object json) {
      return new DesignCells(
          Wire.flag(json, "built"),
          Wire.string(json, "compile"),
          Wire.string(json, "path"),
          Wire.integer(json, "runs"),
          Wire.flag(json, "stale"),
          Wire.versions(json, "versions"));
    }
  }

  /// Builds the tiles of a region, or finds them in the store, and lists them.
  public CompletableFuture<Tiles> tiles(TilesRequest request) {
    return Calls.request(
        channel, "ae/scene/tiles", request.toJson(), RESULTS, "tilesResult", Tiles::of);
  }

  /// Writes the cells every element of the retained compile plans to set in `region`, as runs along
  /// X, and gives the file's path. `compile` is the identity of the retained compile.
  public CompletableFuture<DesignCells> designCells(String compile, Span region) {
    var params = new LinkedHashMap<String, Object>();
    params.put("compile", compile);
    params.put("region", region.toJson());
    return Calls.request(
        channel, "ae/scene/designCells", params, RESULTS, "designCellsResult", DesignCells::of);
  }
}
