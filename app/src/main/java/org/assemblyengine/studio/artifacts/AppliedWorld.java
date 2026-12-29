package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// Whether a later snapshot is an earlier one with one plan built in it and nothing else changed.
///
/// An apply's record proves what the apply wrote, and says nothing of the rest of the world, so
/// only the two snapshots can show that nobody else changed it in between. Every answer short of
/// proof is false: a chunk that was not read, a file past a limit, a block beside the plan that
/// turned on its own. Blocking I/O: a caller runs it off the event thread.
public final class AppliedWorld {
  /// The most snapshot text one side may take, since both sides are held at once.
  private static final int MAX_SNAPSHOT_BYTES = 32 * 1024 * 1024;

  private static final int SIDE = 16;

  private AppliedWorld() {}

  private record Cell(long x, long y, long z) {}

  private record Volume(Object dimension, long minY, long height, Map<List<?>, Map<?, ?>> chunks) {}

  /// @param before the digest of the snapshot the plan was made from
  /// @param after the digest of the snapshot taken since
  public static boolean holds(
      Path site, String planId, @Nullable String before, @Nullable String after) {
    if (before == null || after == null || before.equals(after)) return false;
    var plan = PlanCellFiles.read(site.resolve(".ae").resolve("plans").resolve(planId));
    if (plan.status() != PlanCellFiles.Status.AVAILABLE || plan.truncated()) return false;
    try {
      return differsOnlyBy(volume(site, before), volume(site, after), plan.cells());
    } catch (IOException | IllegalArgumentException | ClassCastException | NullPointerException e) {
      // A snapshot that does not read as one proves nothing, and neither does its absence.
      return false;
    }
  }

  private static boolean differsOnlyBy(
      Volume before, Volume after, List<PlanCellFiles.Change> changes) {
    if (changes.isEmpty() || !sameExtent(before, after)) return false;
    var planned =
        changes.stream()
            .collect(
                Collectors.toMap(c -> new Cell(c.x(), c.y(), c.z()), c -> c, (one, two) -> two));
    int built = 0;
    for (var chunk : after.chunks().entrySet()) {
      // sameExtent found the same chunks in both.
      var was = Objects.requireNonNull(before.chunks().get(chunk.getKey()));
      var is = chunk.getValue();
      var origin =
          new Cell(
              (Long) chunk.getKey().get(0) * SIDE,
              after.minY(),
              (Long) chunk.getKey().get(1) * SIDE);
      boolean touched =
          planned.keySet().stream()
              .anyMatch(c ->
                  Math.floorDiv(c.x(), SIDE) * SIDE == origin.x()
                      && Math.floorDiv(c.z(), SIDE) * SIDE == origin.z());
      if (!touched) {
        if (!was.equals(is)) return false;
        continue;
      }
      if (!readInFull(was, is)) return false;
      int here = built(cells(was, after.height()), cells(is, after.height()), origin, planned);
      if (here < 0) return false;
      built += here;
    }
    return built == planned.size();
  }

  private static boolean sameExtent(Volume before, Volume after) {
    return before.dimension().equals(after.dimension())
        && before.minY() == after.minY()
        && before.height() == after.height()
        && before.chunks().keySet().equals(after.chunks().keySet());
  }

  private static boolean readInFull(Map<?, ?> was, Map<?, ?> is) {
    return "ok".equals(was.get("status"))
        && "ok".equals(is.get("status"))
        && Objects.equals(was.get("biomes"), is.get("biomes"));
  }

  /// How many of a chunk's cells hold what the plan set there, or -1 when one of them does not or a
  /// cell outside the plan changed.
  private static int built(
      Object[] old, Object[] now, Cell origin, Map<Cell, PlanCellFiles.Change> planned) {
    int built = 0;
    for (int at = 0; at < now.length; at++) {
      var cell =
          new Cell(
              origin.x() + at % SIDE,
              origin.y() + at / (SIDE * SIDE),
              origin.z() + at / SIDE % SIDE);
      var change = planned.get(cell);
      if (change == null) {
        if (!now[at].equals(old[at])) return -1;
      } else if (!isBuilt(change, (Map<?, ?>) now[at])) {
        return -1;
      } else {
        built++;
      }
    }
    return built;
  }

  /// The plan's cells carry no payload, so the block and its state are all there is to compare.
  private static boolean isBuilt(PlanCellFiles.Change change, Map<?, ?> content) {
    var to = change.to();
    if (to == null)
      return PlanCellFiles.isAir(
          new PlanCells.Content(
              (String) Objects.requireNonNull(content.get("block")), Map.of(), null));
    return to.block().equals(content.get("block"))
        && to.properties().equals(content.get("properties"));
  }

  /// The palette entry of each cell of a chunk, by y, then z, then x.
  private static Object[] cells(Map<?, ?> chunk, long height) {
    var palette = (List<?>) Objects.requireNonNull(chunk.get("palette"));
    var runs = (List<?>) Objects.requireNonNull(chunk.get("runs"));
    var cells = new Object[Math.toIntExact(height * SIDE * SIDE)];
    int at = 0;
    for (int i = 0; i + 1 < runs.size(); i += 2) {
      var content = palette.get(Math.toIntExact((Long) runs.get(i)));
      int end = Math.toIntExact(at + (Long) runs.get(i + 1));
      if (end <= at || end > cells.length) throw new IllegalArgumentException("A run is too long.");
      while (at < end) cells[at++] = content;
    }
    if (at != cells.length) throw new IllegalArgumentException("The runs stop short.");
    return cells;
  }

  /// A snapshot, or a manifest's tiles read as the one world they cover.
  private static Volume volume(Path site, String digest) throws IOException {
    var store = site.resolve(".ae");
    var manifest = store.resolve("manifests").resolve(digest + ".json");
    var chunks = new HashMap<List<?>, Map<?, ?>>();
    int[] left = {MAX_SNAPSHOT_BYTES};
    if (!Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS))
      return volume(snapshot(store, digest, left), chunks);
    Volume volume = null;
    for (var tile : (List<?>) Objects.requireNonNull(json(manifest, left).get("tiles"))) {
      var name = SiteArtifacts.digest(((Map<?, ?>) tile).get("digest"));
      if (name == null) throw new IOException("A tile names no snapshot.");
      var next = volume(snapshot(store, name, left), chunks);
      if (volume != null
          && (!volume.dimension().equals(next.dimension())
              || volume.minY() != next.minY()
              || volume.height() != next.height()))
        throw new IOException("The tiles are not of one world.");
      volume = next;
    }
    if (volume == null) throw new IOException("The manifest has no tiles.");
    return volume;
  }

  private static Volume volume(Map<?, ?> snapshot, Map<List<?>, Map<?, ?>> chunks) {
    // holds() takes the throw for a member left out as proving nothing.
    for (var item : (List<?>) Objects.requireNonNull(snapshot.get("chunks"))) {
      var chunk = (Map<?, ?>) item;
      chunks.put((List<?>) chunk.get("chunk"), chunk);
    }
    return new Volume(
        Objects.requireNonNull(snapshot.get("dimension")),
        (Long) Objects.requireNonNull(snapshot.get("min_y")),
        (Long) Objects.requireNonNull(snapshot.get("height")),
        chunks);
  }

  private static Map<?, ?> snapshot(Path store, String digest, int[] left) throws IOException {
    return json(store.resolve("snapshots").resolve(digest + ".json"), left);
  }

  private static Map<?, ?> json(Path file, int[] left) throws IOException {
    var text = ArtifactJson.read(file, left[0]);
    left[0] -= text.length();
    return (Map<?, ?>) Objects.requireNonNull(Json.parse(text));
  }
}
