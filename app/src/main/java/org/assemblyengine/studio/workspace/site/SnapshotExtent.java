package org.assemblyengine.studio.workspace.site;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;

/// The area of the world a stored snapshot covers, in blocks.
///
/// A stored snapshot begins with a `box` member, the grid of chunks it holds: `cx` and `cz` of the
/// first chunk and `count_x` and `count_z` of chunks along each axis. Reading that member takes the
/// first few hundred bytes of a file that can be tens of megabytes, where the tiles' own bounds
/// would need the camera to be in the right place already. A snapshot that does not begin that way
/// has no extent here, and the caller says so instead of guessing.
///
/// @param minX the lowest x block
/// @param minZ the lowest z block
/// @param maxX one past the highest x block
/// @param maxZ one past the highest z block
public record SnapshotExtent(long minX, long minZ, long maxX, long maxZ) {
  private static final int CHUNK_BLOCKS = 16;
  private static final int HEAD_BYTES = 4096;
  private static final int MANIFEST_LIMIT = 8 * 1024 * 1024;
  private static final Pattern BOX = Pattern.compile("\\A\\s*\\{\\s*\"box\"\\s*:\\s*(\\{[^{}]*})");
  private static final int SITE_LIMIT = 1024 * 1024;
  private static final Pattern SITE_BOUNDS = Pattern.compile("\\bbounds\\s*=\\s*\\{([^{}]*)}");
  private static final Pattern SITE_CORNER =
      Pattern.compile(
          "\\b(min|max)\\s*=\\s*\\[\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*]");

  /// The design is the subject; include a chunk or a fifth of its span as nearby terrain.
  public static Optional<SnapshotExtent> design(List<LanguageServer.Element> elements) {
    long minX = Long.MAX_VALUE;
    long minZ = Long.MAX_VALUE;
    long maxX = Long.MIN_VALUE;
    long maxZ = Long.MIN_VALUE;
    for (var element : elements) {
      var box = element.box();
      if (box == null || box.minX() > box.maxX() || box.minZ() > box.maxZ()) continue;
      minX = Math.min(minX, box.minX());
      minZ = Math.min(minZ, box.minZ());
      maxX = Math.max(maxX, (long) box.maxX() + 1);
      maxZ = Math.max(maxZ, (long) box.maxZ() + 1);
    }
    if (minX > maxX) return Optional.empty();
    long margin =
        Math.max(CHUNK_BLOCKS, (long) Math.ceil(Math.max(maxX - minX, maxZ - minZ) * 0.2));
    return Optional.of(
        new SnapshotExtent(minX - margin, minZ - margin, maxX + margin, maxZ + margin));
  }

  /// Reads the capture first, then the declared site area when no usable capture box exists.
  public static Optional<SnapshotExtent> initial(Path site, String selector) {
    return read(site, selector).or(() -> readSite(site));
  }

  public static Optional<SnapshotExtent> readSite(Path site) {
    return extent(readSiteBounds(site));
  }

  public static Optional<SiteBounds> readSiteBounds(SiteScope scope) {
    var world = scope.inspection();
    if (world == null) return readSiteBounds(scope.root());
    return Optional.of(
        new SiteBounds(point(world.assembly().min()), point(world.assembly().max())));
  }

  private static org.assemblyengine.studio.serve.Point point(WorldInspection.Point point) {
    return new org.assemblyengine.studio.serve.Point(point.x(), point.y(), point.z());
  }

  public static Optional<SnapshotExtent> extent(Optional<SiteBounds> declared) {
    return declared.flatMap(bounds -> {
      if (bounds.max().x() == Long.MAX_VALUE || bounds.max().z() == Long.MAX_VALUE)
        return Optional.empty();
      return Optional.of(
          new SnapshotExtent(
              bounds.min().x(), bounds.min().z(), bounds.max().x() + 1, bounds.max().z() + 1));
    });
  }

  /// The site's bounds as `site.ae` declares them, both corners inclusive.
  public record SiteBounds(
      org.assemblyengine.studio.serve.Point min, org.assemblyengine.studio.serve.Point max) {}

  public static Optional<SiteBounds> readSiteBounds(Path site) {
    var file = site.resolve("site.ae");
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
    try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      var bytes = input.readNBytes(SITE_LIMIT + 1);
      if (bytes.length > SITE_LIMIT) return Optional.empty();
      var text = new String(bytes, StandardCharsets.UTF_8).replaceAll("(?m)(?://|#)[^\\r\\n]*", "");
      var match = SITE_BOUNDS.matcher(text);
      if (!match.find()) return Optional.empty();
      long[] min = null;
      long[] max = null;
      var corner = SITE_CORNER.matcher(match.group(1));
      while (corner.find()) {
        var value =
            new long[] {
              Long.parseLong(corner.group(2)),
              Long.parseLong(corner.group(3)),
              Long.parseLong(corner.group(4))
            };
        if (corner.group(1).equals("min")) min = value;
        else max = value;
      }
      if (min == null || max == null || min[0] > max[0] || min[1] > max[1] || min[2] > max[2])
        return Optional.empty();
      return Optional.of(
          new SiteBounds(
              new org.assemblyengine.studio.serve.Point(min[0], min[1], min[2]),
              new org.assemblyengine.studio.serve.Point(max[0], max[1], max[2])));
    } catch (IOException | RuntimeException unreadable) {
      return Optional.empty();
    }
  }

  public double centerX() {
    return (minX + maxX) / 2.0;
  }

  public double centerZ() {
    return (minZ + maxZ) / 2.0;
  }

  /// The longer side, in blocks.
  public double span() {
    return Math.max(maxX - minX, maxZ - minZ);
  }

  /// The extent of the stored snapshot a selector names, read from the head of its file under
  /// `.ae/snapshots` in the site, or from the manifest of that name under `.ae/manifests` when
  /// there is no snapshot. It reads the disk, so it runs off the event thread.
  public static Optional<SnapshotExtent> read(Path site, String selector) {
    return read(SiteScope.legacy(site), selector);
  }

  public static Optional<SnapshotExtent> read(SiteScope scope, String selector) {
    var site = scope.root();
    var name = selector.startsWith("sha256:") ? selector.substring("sha256:".length()) : selector;
    if (!name.matches("[0-9a-f]{1,64}")) return Optional.empty();
    var file = site.resolve(scope.store()).resolve("snapshots").resolve(name + ".json");
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
      return readManifest(site.resolve(scope.store() + "/manifests/" + name + ".json"));
    try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      return parse(new String(input.readNBytes(HEAD_BYTES), StandardCharsets.UTF_8));
    } catch (IOException missing) {
      return Optional.empty();
    }
  }

  /// The area a manifest's tiles cover together, for a site whose snapshot is a tiled fetch. The
  /// manifest lists every tile's box, so unlike a snapshot it is read whole, within a bound.
  private static Optional<SnapshotExtent> readManifest(Path file) {
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
    try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      var bytes = input.readNBytes(MANIFEST_LIMIT + 1);
      if (bytes.length > MANIFEST_LIMIT) return Optional.empty();
      return parseManifest(new String(bytes, StandardCharsets.UTF_8));
    } catch (IOException missing) {
      return Optional.empty();
    }
  }

  /// The extent of the boxes a manifest lists, or empty when it lists none that read.
  public static Optional<SnapshotExtent> parseManifest(String text) {
    try {
      if (!(Json.parse(text) instanceof java.util.Map<?, ?> manifest)) return Optional.empty();
      var tiles = manifest.get("tiles");
      if (!(tiles instanceof java.util.List<?> listed) || listed.isEmpty()) return Optional.empty();
      long minX = Long.MAX_VALUE;
      long minZ = Long.MAX_VALUE;
      long maxX = Long.MIN_VALUE;
      long maxZ = Long.MIN_VALUE;
      for (var tile : listed) {
        if (!(Json.object(tile).get("box") instanceof java.util.Map<?, ?> box))
          return Optional.empty();
        if (!(box.get("cx") instanceof Long cx)
            || !(box.get("cz") instanceof Long cz)
            || !(box.get("count_x") instanceof Long countX)
            || !(box.get("count_z") instanceof Long countZ)
            || countX < 1
            || countZ < 1) return Optional.empty();
        minX = Math.min(minX, cx * CHUNK_BLOCKS);
        minZ = Math.min(minZ, cz * CHUNK_BLOCKS);
        maxX = Math.max(maxX, (cx + countX) * CHUNK_BLOCKS);
        maxZ = Math.max(maxZ, (cz + countZ) * CHUNK_BLOCKS);
      }
      return Optional.of(new SnapshotExtent(minX, minZ, maxX, maxZ));
    } catch (RuntimeException malformed) {
      return Optional.empty();
    }
  }

  /// The extent a snapshot's opening text gives, or empty when it does not open with a box.
  public static Optional<SnapshotExtent> parse(String head) {
    var match = BOX.matcher(head);
    if (!match.find()) return Optional.empty();
    try {
      if (!(Json.parse(match.group(1)) instanceof java.util.Map<?, ?> box)) return Optional.empty();
      if (!(box.get("cx") instanceof Long cx)
          || !(box.get("cz") instanceof Long cz)
          || !(box.get("count_x") instanceof Long countX)
          || !(box.get("count_z") instanceof Long countZ)
          || countX < 1
          || countZ < 1) return Optional.empty();
      return Optional.of(
          new SnapshotExtent(
              cx * CHUNK_BLOCKS,
              cz * CHUNK_BLOCKS,
              (cx + countX) * CHUNK_BLOCKS,
              (cz + countZ) * CHUNK_BLOCKS));
    } catch (RuntimeException malformed) {
      return Optional.empty();
    }
  }
}
