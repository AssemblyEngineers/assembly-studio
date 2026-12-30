package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.studio.artifacts.SiteArtifacts.SnapshotFacts;
import org.jspecify.annotations.Nullable;

/// Reads the facts of the selected artifact itself. Tile contents and coverage belong to the
/// Engine's snapshot check, not to the catalog.
final class WorldSnapshotFacts {
  private static final LinkOption NOFOLLOW = LinkOption.NOFOLLOW_LINKS;

  private WorldSnapshotFacts() {}

  static @Nullable SnapshotFacts read(ArtifactScope scope, String digest) throws IOException {
    scope.checkCurrent();
    Path manifest = scope.manifests().resolve(digest + ".json");
    Path snapshot = scope.snapshots().resolve(digest + ".json");
    if (Files.isSymbolicLink(scope.manifests()) || Files.isSymbolicLink(scope.snapshots()))
      return null;
    boolean tiled = !Files.notExists(manifest, NOFOLLOW);
    if (tiled && !Files.notExists(snapshot, NOFOLLOW)) return null;
    Path file = tiled ? manifest : snapshot;
    if (!Files.isRegularFile(file, NOFOLLOW)) return null;
    var facts = readFile(file, digest, tiled);
    scope.checkCurrent();
    return facts;
  }

  private static @Nullable SnapshotFacts readFile(Path file, String digest, boolean tiled)
      throws IOException {
    var hash = ArtifactSha256.newDigest();
    var values = new HashMap<String, @Nullable Object>();
    String array = tiled ? "tiles" : "chunks";
    var keys =
        tiled
            ? Set.of("dimension", "height", "min_y", "tick", "tiles")
            : Set.of("box", "chunks", "dimension", "height", "min_y", "tick");
    try (var input = Files.newInputStream(file, NOFOLLOW)) {
      var stream =
          new PlanJsonStream(
              input,
              hash,
              "snapshot",
              RecordLimits.DEFAULT.indexBytes(),
              PlanLimits.DEFAULT.documentBytes());
      stream.object(name -> {
        // Reject unknown members before buffering their values, even in a large snapshot.
        if (!keys.contains(name)) throw new IllegalArgumentException("Unexpected snapshot member");
        if (!name.equals(array)) {
          values.put(name, stream.value());
          return;
        }
        int count = stream.array(() -> checkEntry(stream.value(), tiled));
        if (count == 0) throw new IllegalArgumentException("Empty snapshot");
        values.put(name, count);
      });
      stream.end();
    }
    if (!values.keySet().equals(keys)) return null;
    if (!ArtifactSha256.finishFingerprint(hash).equals("sha256:" + digest)) return null;
    return facts(values, tiled);
  }

  private static void checkEntry(@Nullable Object value, boolean tiled) {
    if (!(value instanceof Map<?, ?> entry))
      throw new IllegalArgumentException("Invalid snapshot entry");
    if (tiled) {
      if (!entry.keySet().equals(Set.of("box", "digest"))
          || !(entry.get("digest") instanceof String digest)
          || !digest.matches("[0-9a-f]{64}")
          || !box(entry.get("box"))) throw new IllegalArgumentException("Invalid snapshot tile");
    } else if (!entry.containsKey("chunk") || !entry.containsKey("status")) {
      throw new IllegalArgumentException("Invalid snapshot chunk");
    }
  }

  private static @Nullable SnapshotFacts facts(Map<?, ?> values, boolean tiled) {
    if (!tiled && !box(values.get("box"))) return null;
    if (!(values.get("dimension") instanceof String dimension)
        || dimension.length() > 256
        || !dimension.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")
        || !(values.get("tick") instanceof Long tick)
        || tick < 0
        || !(values.get("min_y") instanceof Long)
        || !(values.get("height") instanceof Long height)
        || height < 16
        || height % 16 != 0) return null;
    return new SnapshotFacts(tick, dimension);
  }

  private static boolean box(@Nullable Object value) {
    if (!(value instanceof Map<?, ?> box)
        || !box.keySet().equals(Set.of("count_x", "count_z", "cx", "cz"))) return false;
    return between(box.get("cx"), -1875000, 1875000)
        && between(box.get("cz"), -1875000, 1875000)
        && between(box.get("count_x"), 1, 2112)
        && between(box.get("count_z"), 1, 2112);
  }

  private static boolean between(@Nullable Object value, long min, long max) {
    return value instanceof Long n && n >= min && n <= max;
  }
}
