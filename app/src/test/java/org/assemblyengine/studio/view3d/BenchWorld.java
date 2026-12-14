package org.assemblyengine.studio.view3d;

import java.awt.image.BufferedImage;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.IntUnaryOperator;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.SceneTile;
import org.assemblyengine.studio.serve.ServeChannel;

/// A world of `grid` by `grid` tiles for the tile budget's measurements, made of the demo's
/// recorded tiles.
///
/// The recorded tiles are real engine output of format 3, 38,000 to 40,000 quads at detail 0 and
/// 18,000 to 23,000 at detail 1. A tile of the world is one of them with its tile coordinates and
/// every vertex's x and z moved by whole tiles, which the format allows because a vertex is a
/// position in the world and the tile says only where its column is. The files are written the
/// first time they are asked for, under the site's store, so a run that has asked for them before
/// finds them there. Terrain repeats from tile to tile, and its cost does not depend on what it
/// repeats.
///
/// [#channel] answers `ae/scene/tiles` as the engine does, from those files, and writes down each
/// request it gets.
final class BenchWorld {
  /// The archive fingerprint the recorded tiles name.
  private final String assets;

  private final Path root;
  private final int grid;
  private final Path site;
  private final Map<Integer, List<SceneTile>> bases = new TreeMap<>();
  private final List<String> textures;
  private final Map<String, String> written = new ConcurrentHashMap<>();
  private final List<int[]> requests = Collections.synchronizedList(new ArrayList<>());

  /// @param root where the site is made, which is a folder of its own
  /// @param demo the demo's recorded scene directory, whose store holds the tiles to copy
  /// @param grid how many tiles the world is across, so `grid * grid` of them
  BenchWorld(Path root, Path demo, int grid) throws IOException {
    this.root = root;
    this.grid = grid;
    this.site = root.resolve("site");
    Files.createDirectories(site.resolve(".ae/scene/tiles"));
    String found = null;
    var names = new java.util.LinkedHashSet<String>();
    try (var files = Files.list(demo.resolve(".ae/scene/tiles"))) {
      for (var file : files.sorted().toList()) {
        var tile = SceneTile.read(demo, ".ae/scene/tiles/" + file.getFileName());
        // The store also holds a tiny tile of the conformance cases.
        if (tile.quads().count() < 1000) continue;
        bases.computeIfAbsent(tile.detail(), d -> new ArrayList<>()).add(tile);
        found = tile.assets().orElseThrow();
        names.addAll(tile.textures());
      }
    }
    if (found == null || !bases.containsKey(0) || !bases.containsKey(1))
      throw new IOException("The demo store has no tiles of both details");
    this.assets = found;
    this.textures = List.copyOf(names);
    writeArchive();
  }

  Path site() {
    return site;
  }

  /// The archive's path relative to the site, as the engine is told it.
  String archiveName() {
    return "assets.zip";
  }

  int grid() {
    return grid;
  }

  /// The texture names the tiles use.
  List<String> textures() {
    return textures;
  }

  /// A stand-in for the game's archive: a square flat-colored texture for each texture the tiles
  /// use, and as many more as the game's block set has, so the atlas is the size a real one is.
  private void writeArchive() throws IOException {
    var zip = site.resolve(archiveName());
    if (Files.isRegularFile(zip)) return;
    var entries = new TreeMap<String, BufferedImage>();
    int index = 0;
    for (var name : textures) entries.put(entry(name), swatch(index++));
    for (int i = 0; i < 1500; i++)
      entries.put("assets/minecraft/textures/block/filler_" + i + ".png", swatch(index++));
    TestTiles.archive(zip, entries);
  }

  private static String entry(String texture) {
    int colon = texture.indexOf(':');
    return "assets/"
        + texture.substring(0, colon)
        + "/textures/"
        + texture.substring(colon + 1)
        + ".png";
  }

  private static BufferedImage swatch(int index) {
    var image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
    int color = 0xFF000000 | (index * 0x9E3779B1);
    for (int y = 0; y < 16; y++)
      for (int x = 0; x < 16; x++) image.setRGB(x, y, (x + y) % 5 == 0 ? color ^ 0x202020 : color);
    return image;
  }

  /// The tile files that already exist in the store.
  int filesWritten() {
    return written.size();
  }

  /// The quads of the tile at a place and detail, which is what its recorded copy holds.
  int quads(long tx, long tz, int detail) {
    return base(tx, tz, detail).quads().count();
  }

  private SceneTile base(long tx, long tz, int detail) {
    var of = bases.get(detail);
    return of.get((int) Math.floorMod(tx + tz, (long) of.size()));
  }

  /// The tile's path in the store, writing the file if there is none yet.
  String tile(long tx, long tz, int detail) {
    return written.computeIfAbsent(
        tx + "," + tz + "," + detail,
        k -> {
          try {
            return make(tx, tz, detail);
          } catch (IOException e) {
            throw new UncheckedIOException(e);
          }
        });
  }

  private String make(long tx, long tz, int detail) throws IOException {
    String hex = digest("bench " + tx + " " + tz + " " + detail);
    String path = ".ae/scene/tiles/" + hex + ".json";
    var file = site.resolve(path);
    if (Files.isRegularFile(file)) return path;
    var base = base(tx, tz, detail);
    var temporary = Files.createTempFile(file.getParent(), "writing", ".tmp");
    try (var out =
        new BufferedWriter(
            new OutputStreamWriter(Files.newOutputStream(temporary), StandardCharsets.US_ASCII),
            1 << 20)) {
      write(out, base, tx, tz, detail);
    }
    Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE);
    return path;
  }

  private void write(BufferedWriter out, SceneTile base, long tx, long tz, int detail)
      throws IOException {
    var q = base.quads();
    int n = q.count();
    long dx = (tx - base.tx()) * VertexLayout.TILE_UNITS;
    long dz = (tz - base.tz()) * VertexLayout.TILE_UNITS;
    out.write("{\"assets\":\"" + assets + "\",\"count\":" + n + ",\"detail\":" + detail);
    out.write(",\"layer\":\"world\",\"quads\":{");
    column(out, "marks", n, q::mark);
    column(out, "shades", n, q::shade);
    column(out, "textures", n, q::texture);
    column(out, "tints", n, q::tint);
    column(out, "translucent", n, q::translucent);
    out.write("\"vertices\":[");
    for (int quad = 0; quad < n; quad++) {
      for (int number = 0; number < 20; number++) {
        long value = q.vertex(quad, number);
        int axis = number % 5;
        if (axis == 0) value += dx;
        else if (axis == 2) value += dz;
        if (quad > 0 || number > 0) out.write(',');
        out.write(Long.toString(value));
      }
    }
    out.write("]},\"textures\":[");
    for (int i = 0; i < base.textures().size(); i++) {
      if (i > 0) out.write(',');
      out.write('"' + base.textures().get(i) + '"');
    }
    out.write("],\"tx\":" + tx + ",\"tz\":" + tz + ",\"unit\":64,\"unknown\":" + base.unknown());
    out.write("}");
  }

  private static void column(BufferedWriter out, String name, int n, IntUnaryOperator of)
      throws IOException {
    out.write("\"" + name + "\":[");
    for (int i = 0; i < n; i++) {
      if (i > 0) out.write(',');
      out.write(Integer.toString(of.applyAsInt(i)));
    }
    out.write("],");
  }

  private static String digest(String text) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /// The requests the engine got, each as its detail then the count of tiles it named inside the
  /// world.
  List<int[]> requests() {
    synchronized (requests) {
      return List.copyOf(requests);
    }
  }

  /// The channel of an engine that answers `ae/scene/tiles` for this world and nothing else.
  ServeChannel channel() {
    return new ServeChannel() {
      @Override
      public CompletableFuture<Object> request(String method, Map<String, Object> params) {
        var region = Json.object(params.get("region"));
        var min = Json.array(region.get("min"));
        var max = Json.array(region.get("max"));
        int detail = (int) (long) (Long) params.get("detail");
        long txMin = Math.max(0, Math.floorDiv((Long) min.get(0), 64L));
        long txMax = Math.min(grid - 1, Math.floorDiv((Long) max.get(0), 64L));
        long tzMin = Math.max(0, Math.floorDiv((Long) min.get(2), 64L));
        long tzMax = Math.min(grid - 1, Math.floorDiv((Long) max.get(2), 64L));
        var tiles = new ArrayList<Object>();
        for (long tz = tzMin; tz <= tzMax; tz++) {
          for (long tx = txMin; tx <= txMax; tx++) {
            String path = tile(tx, tz, detail);
            var one = new LinkedHashMap<String, Object>();
            one.put("built", false);
            one.put("detail", (long) detail);
            one.put(
                "key", "sha256:" + path.substring(".ae/scene/tiles/".length(), path.length() - 5));
            one.put("layer", "world");
            one.put("path", path);
            one.put("quads", (long) quads(tx, tz, detail));
            one.put("tx", tx);
            one.put("tz", tz);
            tiles.add(one);
          }
        }
        requests.add(
            new int[] {detail, tiles.size(), (int) (txMax - txMin + 1), (int) (tzMax - tzMin + 1)});
        var result = new LinkedHashMap<String, Object>();
        result.put("assets", assets);
        result.put("compile", null);
        result.put("stale", false);
        result.put("tiles", tiles);
        result.put("versions", Map.of());
        return CompletableFuture.completedFuture(result);
      }

      @Override
      public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
        return false;
      }

      @Override
      public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
        return () -> {};
      }
    };
  }

  /// Where this world's files are, for a caller that deletes them.
  Path root() {
    return root;
  }
}
