package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.studio.json.Json;

/// Writes the plan of a solid stone box of any size into a site, with the files, fingerprints and
/// ID a plan has. Large plans are built by the tests that read them and never checked in.
public final class BoxPlan {
  private static final String AIR = "{\"block\":\"minecraft:air\",\"properties\":{}}";
  private static final String STONE = "{\"block\":\"minecraft:stone\",\"properties\":{}}";
  private static final String OWNER = "{\"element\":\"floor\",\"role\":\"core:base\"}";
  private static final int Y = 64;

  private final int width;
  private final int height;
  private final int depth;
  private final Map<String, String> files = new TreeMap<>();
  private int unitSize = 4096;
  private int floating = -1;
  private int payload;
  private int properties;
  private boolean inPlace;
  private boolean blocking;
  private boolean staged;
  private boolean cleared;

  private BoxPlan(int width, int height, int depth) {
    this.width = width;
    this.height = height;
    this.depth = depth;
  }

  public static BoxPlan of(int width, int height, int depth) {
    return new BoxPlan(width, height, depth);
  }

  /// The cells of each unit of the order.
  public BoxPlan unitSize(int size) {
    unitSize = size;
    return this;
  }

  /// Adds a `floating.json` of one component, holding the first `cells` positions in a row.
  public BoxPlan floating(int cells) {
    floating = cells;
    return this;
  }

  /// Makes each cell a chest holding this many characters, a multiple of four.
  public BoxPlan payload(int characters) {
    payload = characters;
    return this;
  }

  /// Gives each cell's block this many properties that no other cell's has.
  public BoxPlan properties(int count) {
    properties = count;
    return this;
  }

  /// Makes each cell one that already holds what the plan sets there.
  public BoxPlan inPlace() {
    inPlace = true;
    return this;
  }

  /// Makes each cell one that the plan clears.
  public BoxPlan cleared() {
    cleared = true;
    return this;
  }

  public BoxPlan blocking() {
    blocking = true;
    return this;
  }

  /// Adds a `stages.json` of one stage.
  public BoxPlan staged() {
    staged = true;
    return this;
  }

  public int cells() {
    return width * height * depth;
  }

  /// Writes the plan into `site` and returns its ID.
  public String write(Path site) throws IOException {
    var plans = Files.createDirectories(site.resolve(".ae/plans"));
    var folder = Files.createTempDirectory(plans, "box");
    Files.createDirectory(folder.resolve("cells"));
    for (int cx = 0; cx * 16 < width; cx++) {
      for (int cz = 0; cz * 16 < depth; cz++) chunk(folder, cx, cz);
    }
    order(folder);
    if (floating >= 0) floatingFile(folder);
    file(
        folder,
        "registry.json",
        out ->
            out.write(
                "{\"blocks\":{\"minecraft:stone\":{\"mod\":\"minecraft\",\"states\":{\"default\":{},"
                    + "\"properties\":{}},\"traits\":{\"block_entity\":false}}},\"game\":\"test\","
                    + "\"mods\":{\"minecraft\":\"1\"}}"));
    if (staged)
      file(
          folder,
          "stages.json",
          out -> out.write("{\"max_cells\":2000000,\"stages\":[" + cells() + "]}"));
    return manifest(folder);
  }

  private void chunk(Path folder, int cx, int cz) throws IOException {
    file(
        folder,
        "cells/c." + cx + "." + cz + ".json",
        out -> {
          out.write("[");
          boolean first = true;
          for (int y = 0; y < height; y++) {
            for (int z = cz * 16; z < Math.min(depth, cz * 16 + 16); z++) {
              for (int x = cx * 16; x < Math.min(width, cx * 16 + 16); x++) {
                if (!first) out.write(",");
                first = false;
                out.write("{\"at\":[" + x + "," + (Y + y) + "," + z + "],\"from\":");
                if (inPlace) out.write(STONE + ",\"kind\":\"confirm\",\"owner\":" + OWNER + "}");
                else if (cleared) out.write(STONE + ",\"kind\":\"clear\",\"owner\":" + OWNER + "}");
                else {
                  out.write(AIR + ",\"kind\":\"write\",\"owner\":" + OWNER);
                  out.write(",\"to\":" + written(x + "_" + y + "_" + z) + "}");
                }
              }
            }
          }
          out.write("]");
        });
  }

  private String written(String cell) {
    if (payload > 0)
      return "{\"block\":\"minecraft:chest\",\"payload\":\""
          + "A".repeat(payload)
          + "\",\"properties\":{}}";
    if (properties == 0) return STONE;
    var named = new StringBuilder("{\"block\":\"minecraft:stone\",\"properties\":{");
    for (int i = 0; i < properties; i++)
      named.append(i == 0 ? "" : ",").append(String.format("\"p%03d\":\"%s\"", i, cell));
    return named.append("}}").toString();
  }

  private void order(Path folder) throws IOException {
    file(
        folder,
        "order.json",
        out -> {
          // A cell already in place is in no unit, since nothing is written there.
          int written = inPlace ? 0 : cells();
          out.write("{\"units\":[");
          for (int i = 0; i < written; i++) {
            if (i % unitSize == 0) out.write(i == 0 ? "[" : "],[");
            else out.write(",");
            out.write(position(i));
          }
          out.write(written == 0 ? "]}" : "]]}");
        });
  }

  private void floatingFile(Path folder) throws IOException {
    file(
        folder,
        "floating.json",
        out -> {
          out.write("{\"components\":[[");
          for (int i = 0; i < floating; i++) out.write((i == 0 ? "" : ",") + position(i));
          out.write("]]}");
        });
  }

  /// The position of a cell by its place in y, then z, then x order. Past the box it goes on
  /// upward.
  private String position(int index) {
    int x = index % width;
    int z = index / width % depth;
    int y = index / width / depth;
    return "[" + x + "," + (Y + y) + "," + z + "]";
  }

  private String manifest(Path folder) throws IOException {
    var listed = new StringBuilder();
    files.forEach((name, digest) ->
        listed
            .append(listed.isEmpty() ? "" : ",")
            .append('"')
            .append(name)
            .append("\":\"sha256:")
            .append(digest)
            .append('"'));
    var zero = "sha256:" + "0".repeat(64);
    var identity =
        "{\"blocking\":"
            + blocking
            + ",\"dimension\":\"minecraft:overworld\",\"elements\":[\"floor\"],"
            + "\"files\":{"
            + listed
            + "},\"info\":{\"engine\":{\"build\":\""
            + zero
            + "\"},\"snapshot\":\""
            + zero
            + "\"},\"model\":\""
            + zero
            + "\",\"roles\":{"
            // A plan of no cells has no owner to name.
            + (cells() == 0 ? "" : "\"core:base\":{\"class\":\"body\",\"scoped\":false}")
            + "}}";
    var manifest = new LinkedHashMap<>(Json.object(Json.parse(identity)));
    var hashed = new TreeMap<>(manifest);
    hashed.remove("info");
    String id = "p-" + sha256(CanonicalJson.encode(hashed)).substring(0, 16);
    manifest.put("plan_id", id);
    Files.writeString(folder.resolve("manifest.json"), CanonicalJson.encode(manifest));
    Files.move(folder, folder.resolveSibling(id));
    return id;
  }

  /// The bytes of every file the manifest lists, which is what the limit on a whole plan counts.
  public static long bytes(Path site, String id) throws IOException {
    var folder = site.resolve(".ae/plans").resolve(id);
    try (var paths = Files.walk(folder)) {
      return paths
          .filter(Files::isRegularFile)
          .filter(path -> !path.endsWith("manifest.json"))
          .mapToLong(BoxPlan::size)
          .sum();
    }
  }

  private static long size(Path path) {
    try {
      return Files.size(path);
    } catch (IOException unreadable) {
      throw new UncheckedIOException(unreadable);
    }
  }

  private interface Body {
    void write(Text out) throws IOException;
  }

  private interface Text {
    void write(String text) throws IOException;
  }

  private void file(Path folder, String name, Body body) throws IOException {
    var digest = digest();
    try (var out =
        new java.io.BufferedOutputStream(
            new DigestOutputStream(Files.newOutputStream(folder.resolve(name)), digest), 1 << 16)) {
      body.write(text -> write(out, text));
    }
    files.put(name, HexFormat.of().formatHex(digest.digest()));
  }

  private static void write(OutputStream out, String text) throws IOException {
    out.write(text.getBytes(StandardCharsets.UTF_8));
  }

  private static MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException unavailable) {
      throw new IllegalStateException(unavailable);
    }
  }

  private static String sha256(String text) {
    return HexFormat.of().formatHex(digest().digest(text.getBytes(StandardCharsets.UTF_8)));
  }
}
