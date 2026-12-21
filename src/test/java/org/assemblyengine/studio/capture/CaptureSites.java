package org.assemblyengine.studio.capture;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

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
