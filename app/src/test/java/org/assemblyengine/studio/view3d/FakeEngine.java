package org.assemblyengine.studio.view3d;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.serve.ServeChannel;

/// A stand-in for `ae serve` that answers `ae/scene/tiles` with tiles it writes into a site, each a
/// stone cube's top and bottom, so a streamer is tested with real files and real replies.
///
/// With `manual` on, a request is held until the test answers or fails it, which lets a test move
/// the camera while a request is out.
final class FakeEngine implements ServeChannel {
  /// A request as the streamer sent it.
  record Request(
      int detail,
      List<String> layers,
      long txMin,
      long txMax,
      long tzMin,
      long tzMax,
      Optional<String> compile,
      CompletableFuture<Object> reply) {
    int tiles() {
      return (int) ((txMax - txMin + 1) * (tzMax - tzMin + 1)) * layers.size();
    }
  }

  /// The fingerprint of the asset archive the engine says its tiles are built with.
  volatile String assets = TestTiles.CONFORMANCE_ASSETS;

  /// The identity of the retained compile the engine holds, or null for none that lowered elements.
  /// A design request for another identity is refused as the contract says.
  volatile String retained;

  /// Whether the retained compile stopped on findings.
  volatile boolean stale;

  /// How many more faces each tile has under its first, one half a block under another, so a whole
  /// tile keeps a good many of them as near the ground. A whole tile draws them all and a skin
  /// none, as a real tile's caves and cliffs are most of it and no part of its skin.
  volatile int buried;

  /// The runs of a design cells file, as the JSON of each, which every cells request answers with.
  volatile List<String> cellRuns = List.of();

  private final List<Map<String, Object>> cellRequests =
      Collections.synchronizedList(new ArrayList<>());
  private final Path site;
  private final boolean manual;
  private final List<Request> requests = Collections.synchronizedList(new ArrayList<>());
  private final Map<String, String> pathsOfTilesToReplace = new LinkedHashMap<>();

  FakeEngine(Path site, boolean manual) {
    this.site = site;
    this.manual = manual;
  }

  List<Request> requests() {
    synchronized (requests) {
      return List.copyOf(requests);
    }
  }

  /// Makes the tile at these coordinates and detail come from `path`, a file the test controls, in
  /// place of one the engine writes.
  void replace(long tx, long tz, int detail, String path) {
    synchronized (pathsOfTilesToReplace) {
      pathsOfTilesToReplace.put(tx + "," + tz + "," + detail, path);
    }
  }

  /// The design cells requests the engine got, as their parameters.
  List<Map<String, Object>> cellRequests() {
    synchronized (cellRequests) {
      return List.copyOf(cellRequests);
    }
  }

  /// The tile file this engine writes for a tile: its path, which holds the digest of its text.
  String tilePath(long tx, long tz, int detail) {
    return tilePath("world", Optional.empty(), tx, tz, detail);
  }

  /// A design tile's text depends on the compile it was built from, as a real one's key does.
  String tilePath(String layer, Optional<String> compile, long tx, long tz, int detail) {
    int mark = layer.equals("design") ? 1 : 0;
    int tint = compile.map(c -> c.hashCode() & 0xffffff).orElse(-1);
    var quads = new ArrayList<TestTiles.Quad>();
    quads.add(
        TestTiles.flat(mark, 1, 0, tint, (int) (tx * 4096) + 64, 64, (int) (tz * 4096) + 64, 64));
    quads.add(
        TestTiles.flat(mark, 1, 0, tint, (int) (tx * 4096) + 192, 128, (int) (tz * 4096) + 64, 64));
    for (int under = 0; under < buried; under++)
      quads.add(
          TestTiles.flat(
              mark, 1, 0, tint, (int) (tx * 4096) + 64, -32 * under, (int) (tz * 4096) + 64, 64));
    return TestTiles.write(
        site,
        TestTiles.json(layer, assets, detail, tx, tz, List.of("minecraft:block/stone"), quads));
  }

  /// Answers a held request.
  void answer(int index) {
    var request = requests().get(index);
    request.reply().complete(reply(request));
  }

  /// Answers held requests together: every reply is written first, so they arrive at once.
  void answerTogether(int... indices) {
    var held = requests();
    var replies = new ArrayList<Object>();
    for (int index : indices) replies.add(reply(held.get(index)));
    for (int i = 0; i < indices.length; i++) held.get(indices[i]).reply().complete(replies.get(i));
  }

  void fail(int index, Throwable failure) {
    requests().get(index).reply().completeExceptionally(failure);
  }

  @Override
  public CompletableFuture<Object> request(String method, Map<String, Object> params) {
    if (method.equals("ae/scene/designCells")) return cells(params);
    var region = Json.object(params.get("region"));
    var min = Json.array(region.get("min"));
    var max = Json.array(region.get("max"));
    var layers = new ArrayList<String>();
    for (Object layer : Json.array(params.get("layers"))) layers.add((String) layer);
    var request =
        new Request(
            (int) (long) (Long) params.get("detail"),
            layers,
            Math.floorDiv((Long) min.get(0), 64L),
            Math.floorDiv((Long) max.get(0), 64L),
            Math.floorDiv((Long) min.get(2), 64L),
            Math.floorDiv((Long) max.get(2), 64L),
            Optional.ofNullable((String) params.get("compile")),
            manual ? new CompletableFuture<>() : null);
    if (!manual) {
      requests.add(request);
      if (request.layers().contains("design")) {
        var refused = designRefusal(request.compile());
        if (refused != null) return CompletableFuture.failedFuture(refused);
      }
      return CompletableFuture.completedFuture(reply(request));
    }
    requests.add(request);
    return request.reply();
  }

  /// The refusal row 9 of the tiles request gives, or null when the compile is the retained one.
  private ServeRefusal designRefusal(Optional<String> compile) {
    if (retained == null || compile.isEmpty())
      return new ServeRefusal(
          -32602,
          "Invalid params",
          Map.of(
              "finding",
              Map.of("cause", "no_design", "code", "AE7006", "message", "No design to draw.")));
    if (!compile.get().equals(retained))
      return new ServeRefusal(-32801, "Content modified", Map.of());
    return null;
  }

  private CompletableFuture<Object> cells(Map<String, Object> params) {
    synchronized (cellRequests) {
      cellRequests.add(params);
    }
    var refused = designRefusal(Optional.ofNullable((String) params.get("compile")));
    if (refused != null) return CompletableFuture.failedFuture(refused);
    var region = Json.object(params.get("region"));
    var min = Json.array(region.get("min"));
    var max = Json.array(region.get("max"));
    String text =
        "{\"region\":{\"max\":"
            + max
            + ",\"min\":"
            + min
            + "},\"runs\":["
            + String.join(",", cellRuns)
            + "]}";
    String path = TestTiles.writeCells(site, text);
    var result = new LinkedHashMap<String, Object>();
    result.put("built", true);
    result.put("compile", retained);
    result.put("path", path);
    result.put("runs", (long) cellRuns.size());
    result.put("stale", stale);
    result.put("versions", Map.of());
    return CompletableFuture.completedFuture(result);
  }

  private Object reply(Request request) {
    var tiles = new ArrayList<Object>();
    for (String layer : request.layers()) {
      for (long tz = request.tzMin(); tz <= request.tzMax(); tz++) {
        for (long tx = request.txMin(); tx <= request.txMax(); tx++) {
          String replaced;
          synchronized (pathsOfTilesToReplace) {
            replaced = pathsOfTilesToReplace.get(tx + "," + tz + "," + request.detail());
          }
          String path =
              replaced != null
                  ? replaced
                  : tilePath(layer, request.compile(), tx, tz, request.detail());
          var tile = new LinkedHashMap<String, Object>();
          tile.put("built", true);
          tile.put("detail", (long) request.detail());
          tile.put(
              "key", "sha256:" + path.substring(".ae/scene/tiles/".length(), path.length() - 5));
          tile.put("layer", layer);
          tile.put("path", path);
          tile.put("quads", 2L);
          tile.put("tx", tx);
          tile.put("tz", tz);
          tiles.add(tile);
        }
      }
    }
    var result = new LinkedHashMap<String, Object>();
    result.put("assets", assets);
    boolean design = request.layers().contains("design");
    result.put("compile", design ? request.compile().orElse(null) : null);
    result.put("stale", design && stale);
    result.put("tiles", tiles);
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
