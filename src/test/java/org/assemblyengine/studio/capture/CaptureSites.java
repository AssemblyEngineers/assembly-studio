package org.assemblyengine.studio.capture;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/// Writes the synthetic local sites that no recording covers.
final class CaptureSites {
  private static final String SITE =
      """
      site %s {
        language = 1
        dimension = "minecraft:overworld"
        bounds = { min = [0, -64, 0] max = [255, 319, 255] }
      }
      """;

  private CaptureSites() {}

  static Path empty(Path folder) throws IOException {
    return site(folder, "harbor_quarter");
  }

  /// A copy a scenario can hand to an agent, so nothing it starts ever sees the checkout's files.
  static Path copy(Path source, Path folder) throws IOException {
    var site =
        Files.createDirectories(folder.resolve("sites").resolve(source.getFileName().toString()));
    try (var files = Files.list(source)) {
      for (var file : files.filter(Files::isRegularFile).toList())
        Files.copy(file, site.resolve(file.getFileName().toString()));
    }
    return site;
  }

  /// A copy of the checkout's test extension site, with the builder's permission for its component
  /// written under `state`. The piece only clears air, so the copy gets a wall behind it, and a
  /// world snapshot of one chunk of flat ground with the sample's block list, so the views have
  /// blocks to draw around the overlays.
  static Path extension(Path root, Path state) throws IOException {
    var source = root.resolve("fixtures/test-extension/site");
    var site = state.resolve("sites").resolve("test-extension");
    var consent = Files.createDirectories(state.resolve("extension-consent"));
    try (var files = Files.walk(source)) {
      for (var file : files.toList()) {
        var copy = site.resolve(source.relativize(file));
        if (Files.isDirectory(file)) Files.createDirectories(copy);
        else Files.copy(file, copy);
        var name = file.getFileName().toString();
        if (name.endsWith(".jar"))
          Files.writeString(consent.resolve(name.replace(".jar", ".decision")), "allowed\n");
      }
    }
    Files.writeString(
        site.resolve("context.ae"),
        """
        cells back_wall {
          box = { min = [0, 3, 0] max = [11, 7, 0] }
          block = "minecraft:smooth_sandstone"
        }
        """);
    var lists = Files.createDirectories(site.resolve(".ae/registry"));
    try (var files = Files.list(root.resolve("demo/starter/block-lists/pavilion"))) {
      for (var list : files.toList()) Files.copy(list, lists.resolve(list.getFileName()));
    }
    flatGround(site.resolve(".ae/snapshots"));
    return site;
  }

  // Ground up to the floor of the test piece, at y 3, across the chunk at the origin. A snapshot
  // is stored under the hash of its bytes.
  private static void flatGround(Path snapshots) throws IOException {
    int ground = 16 * 16 * (64 + 3);
    var text =
        """
        {"box":{"count_x":1,"count_z":1,"cx":0,"cz":0},"chunks":[{"chunk":[0,0],"palette":[\
        {"block":"minecraft:polished_andesite","properties":{}},\
        {"block":"minecraft:air","properties":{}}],"runs":[0,%d,1,%d],"status":"ok"}],\
        "dimension":"minecraft:overworld","height":384,"min_y":-64,"tick":800}\
        """
            .formatted(ground, 16 * 16 * 384 - ground);
    var bytes = text.getBytes(StandardCharsets.UTF_8);
    try {
      var name = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
      Files.write(Files.createDirectories(snapshots).resolve(name + ".json"), bytes);
    } catch (NoSuchAlgorithmException missing) {
      throw new IllegalStateException(missing);
    }
  }

  static Path deep(Path folder) throws IOException {
    var site = site(folder, "northern_harbor_regeneration_masterplan");
    var nested = Path.of("districts", "waterfront", "phase_two", "public_realm", "planting");
    for (var parent = nested; parent != null; parent = parent.getParent())
      cells(
          site.resolve(parent).resolve(parent.getFileName() + "_layout.ae"),
          parent.getFileName() + "_primary_structure",
          12);
    cells(
        site.resolve("districts/waterfront/pedestrian_promenade_with_seasonal_market_stalls.ae"),
        "pedestrian_promenade_seasonal_market_stall_foundation",
        30);
    return site;
  }

  private static Path site(Path folder, String name) throws IOException {
    var site = Files.createDirectories(folder.resolve("sites").resolve(name));
    Files.writeString(site.resolve("site.ae"), SITE.formatted(name));
    return site;
  }

  private static void cells(Path file, String prefix, int count) throws IOException {
    var text = new StringBuilder();
    for (int index = 1; index <= count; index++)
      text.append(
          """
          cells %s_%d {
            box = { min = [%d, 64, 8] max = [%d, 64, 12] }
            block = "minecraft:stone_bricks"
          }

          """
              .formatted(prefix, index, 6 * index, 6 * index + 4));
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }
}
