package org.assemblyengine.studio.view3d;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import org.assemblyengine.studio.serve.SceneTile;

/// Tiles and archives for the view3d tests: the Engine's conformance tiles, copied under the test
/// resources, and tiles and archives written to order.
public final class TestTiles {
  private TestTiles() {}

  /// The fingerprint the conformance archive `assets.zip` has in the tiles built from it.
  public static final String CONFORMANCE_ASSETS =
      "sha256:5bfeac6b3091e878888dc76a9d6ba78ac96998845f80141e872b24f561524db5";

  /// The fingerprint the liquids conformance archive has in the tiles built from it.
  static final String LIQUIDS_ASSETS =
      "sha256:69d91b3e844118ac04efe32f37d112eb6cd882736adc39a91179da8bb518524e";

  /// A quad of a tile as the file holds it. `translucent` is 1 for a quad of water.
  public record Quad(int mark, int shade, int texture, int tint, int translucent, int[] vertices) {
    Quad(int mark, int shade, int texture, int tint, int[] vertices) {
      this(mark, shade, texture, tint, 0, vertices);
    }

    Quad water() {
      return new Quad(mark, shade, texture, tint, 1, vertices);
    }
  }

  static Path fixtures() {
    return Path.of(System.getProperty("studio.root", "."))
        .resolve("app/src/test/resources/org/assemblyengine/studio/view3d/scene-tiles");
  }

  /// The site of a conformance case: a directory whose `.ae/scene/tiles/` holds its tiles.
  static Path site(String name) {
    return fixtures().resolve(name);
  }

  public static Path conformanceArchive() {
    return fixtures().resolve("assets.zip");
  }

  /// The site of a case of the scene-liquids conformance fixtures, in the same layout.
  static Path liquidsSite(String name) {
    return fixtures().resolveSibling("scene-liquids").resolve(name);
  }

  static Path liquidsArchive() {
    return fixtures().resolveSibling("scene-liquids").resolve("assets.zip");
  }

  /// Every tile of a liquids case, by key.
  static Map<String, SceneTile> liquidTiles(String name) {
    var tiles = new java.util.TreeMap<String, SceneTile>();
    try (var files = Files.list(liquidsSite(name).resolve(".ae/scene/tiles"))) {
      for (var file : files.toList()) {
        String key = file.getFileName().toString().replace(".json", "");
        tiles.put(key, SceneTile.read(liquidsSite(name), path(key)));
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return tiles;
  }

  /// The path, relative to the site, of the tile of a key.
  static String path(String key) {
    return ".ae/scene/tiles/" + key + ".json";
  }

  static List<String> keys(String name) {
    try (var files = Files.list(site(name).resolve(".ae/scene/tiles"))) {
      return files
          .map(f -> f.getFileName().toString().replace(".json", ""))
          .sorted()
          .collect(Collectors.toList());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  static SceneTile fixture(String name, String key) {
    try {
      return SceneTile.read(site(name), path(key));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /// A flat square of `size` units facing up at (x, y, z), whose corners are the first quad's
  /// corners of the `up` face in the contract's order, with the texture corners of a whole texture.
  public static Quad flat(
      int mark, int shade, int texture, int tint, int x, int y, int z, int size) {
    return new Quad(
        mark,
        shade,
        texture,
        tint,
        new int[] {
          x, y, z, 0, 0, x, y, z + size, 0, 1024, x + size, y, z + size, 1024, 1024, x + size, y, z,
          1024, 0
        });
  }

  static String json(
      String assets, int detail, long tx, long tz, List<String> textures, List<Quad> quads) {
    return json("world", assets, detail, tx, tz, textures, quads);
  }

  public static String json(
      String layer,
      String assets,
      int detail,
      long tx,
      long tz,
      List<String> textures,
      List<Quad> quads) {
    var text = new StringBuilder();
    text.append("{\"assets\":").append(assets == null ? "null" : "\"" + assets + "\"");
    text.append(",\"count\":").append(quads.size());
    text.append(",\"detail\":").append(detail).append(",\"layer\":\"").append(layer);
    text.append("\",\"quads\":{");
    text.append("\"marks\":").append(column(quads, Quad::mark)).append(',');
    text.append("\"shades\":").append(column(quads, Quad::shade)).append(',');
    text.append("\"textures\":").append(column(quads, Quad::texture)).append(',');
    text.append("\"tints\":").append(column(quads, Quad::tint)).append(',');
    // The schema requires the member of a tile of format 3, which a tile with no water has too.
    text.append("\"translucent\":").append(column(quads, Quad::translucent)).append(',');
    var numbers = new ArrayList<String>();
    for (var q : quads) for (int v : q.vertices()) numbers.add(Integer.toString(v));
    text.append("\"vertices\":[").append(String.join(",", numbers)).append("]},");
    text.append("\"textures\":")
        .append(
            textures.stream().map(t -> "\"" + t + "\"").collect(Collectors.joining(",", "[", "]")));
    text.append(",\"tx\":").append(tx).append(",\"tz\":").append(tz);
    text.append(",\"unit\":64,\"unknown\":0}");
    return text.toString();
  }

  private static String column(List<Quad> quads, java.util.function.ToIntFunction<Quad> of) {
    return quads.stream()
        .map(q -> Integer.toString(of.applyAsInt(q)))
        .collect(Collectors.joining(",", "[", "]"));
  }

  /// Writes `json` as a tile of `site`, under the digest of its text, and returns its path.
  public static String write(Path site, String json) {
    return writeIn(site, "tiles", json);
  }

  /// Writes `json` as a design cells file of `site`, under the digest of its text, and returns its
  /// path.
  public static String writeCells(Path site, String json) {
    return writeIn(site, "cells", json);
  }

  private static String writeIn(Path site, String folder, String json) {
    try {
      var digest =
          HexFormat.of()
              .formatHex(
                  MessageDigest.getInstance("SHA-256")
                      .digest(json.getBytes(StandardCharsets.UTF_8)));
      var path = ".ae/scene/" + folder + "/" + digest + ".json";
      var file = site.resolve(path);
      // As the engine does: a file that exists is kept, and a new one is
      // moved onto its name whole. A second request that names a tile must not empty the file a
      // worker is reading for the first.
      if (Files.exists(file)) return path;
      Files.createDirectories(file.getParent());
      var scratch = Files.createTempFile(file.getParent().getParent(), "scratch", ".json");
      Files.writeString(scratch, json);
      Files.move(
          scratch, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      return path;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  static SceneTile read(Path site, String json) {
    try {
      return SceneTile.read(site, write(site, json));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /// A zip of PNG textures, by entry name such as `assets/minecraft/textures/block/a.png`.
  static void archive(Path zip, Map<String, BufferedImage> textures) throws IOException {
    try (OutputStream file = Files.newOutputStream(zip);
        var out = new ZipOutputStream(file)) {
      for (var texture : textures.entrySet()) {
        out.putNextEntry(new ZipEntry(texture.getKey()));
        ImageIO.write(texture.getValue(), "png", out);
        out.closeEntry();
      }
    }
  }

  /// An image of the given ARGB pixels, row by row.
  static BufferedImage image(int width, int height, int... argb) {
    var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
    for (int i = 0; i < argb.length; i++) image.setRGB(i % width, i / width, argb[i]);
    return image;
  }
}
