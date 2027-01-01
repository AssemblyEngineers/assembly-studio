package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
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
    var scope = ArtifactScope.site(site);
    var plan = PlanCellFiles.read(scope.plans().resolve(planId));
    if (plan.status() != PlanCellFiles.Status.AVAILABLE || plan.truncated()) return false;
    try {
      return differsOnlyBy(volume(scope, before), volume(scope, after), plan.cells());
    } catch (IOException | IllegalArgumentException | ClassCastException | NullPointerException e) {
      // A snapshot that does not read as one proves nothing, and neither does its absence.
      return false;
    }
  }

  /// A world needs the same applied plan and history the catalog read. Inspect its cells against
  /// the manifest and check the catalog again after reading the snapshots.
  public static boolean holds(
      WorldFormat world,
      SiteArtifacts.Snapshot catalog,
      String planId,
      @Nullable String before,
      @Nullable String after) {
    if (before == null
        || after == null
        || before.equals(after)
        || !before.matches("[0-9a-f]{64}")
        || !after.matches("[0-9a-f]{64}")) return false;
    var plan = catalog.plans().stream().filter(p -> p.id().equals(planId)).findFirst().orElse(null);
    if (plan == null || !plan.applied() || plan.historical() || plan.designInputs() == null)
      return false;
    var inspected = PlanInspection.inspect(world, planId);
    if (!plan.designInputs().manifestFingerprint().equals(inspected.version())
        || inspected.cells().status() != PlanCells.Status.AVAILABLE) return false;
    var scope = ArtifactScope.world(world);
    try {
      if (!completed(scope, catalog, plan, before, after)) return false;
      var changes = changes(inspected.cells());
      return differsOnlyBy(volume(scope, before), volume(scope, after), changes)
          && catalog.equals(SiteArtifacts.read(world, catalog.server()));
    } catch (IOException
        | IllegalArgumentException
        | ClassCastException
        | NullPointerException
        | SecurityException e) {
      return false;
    }
  }

  /// The catalog reads only headers. Require the full request for the holding Apply of each stage,
  /// all on the same server and between the snapshots.
  private static boolean completed(
      ArtifactScope scope,
      SiteArtifacts.Snapshot catalog,
      SiteArtifacts.Plan plan,
      String before,
      String after)
      throws IOException {
    var earlier = WorldSnapshotFacts.read(scope, before);
    var fetched = WorldSnapshotFacts.read(scope, after);
    if (earlier == null
        || fetched == null
        || !earlier.dimension().equals(plan.dimension())
        || !fetched.dimension().equals(plan.dimension())) return false;
    var latest = holdingReceipts(catalog, plan);
    if (latest.size() != (plan.stages() == null ? 1 : plan.stages())) return false;
    String server = null;
    for (var receipt : latest.values()) {
      if (server != null && !server.equals(receipt.server())) return false;
      server = receipt.server();
      if (!verified(scope, receipt, plan.dimension(), earlier.tick(), fetched.tick())) return false;
    }
    return true;
  }

  private static Map<Long, SiteArtifacts.Receipt> holdingReceipts(
      SiteArtifacts.Snapshot catalog, SiteArtifacts.Plan plan) {
    var latest = new HashMap<Long, SiteArtifacts.Receipt>();
    for (var receipt : catalog.receipts()) {
      if (!receipt.kind().equals("apply")
          || !receipt.planId().equals(plan.id())
          || catalog.server() != null && !catalog.server().equals(receipt.server())) continue;
      if (plan.stages() == null && !receipt.state().equals("done")) continue;
      long stage = receipt.stage() == null ? 0 : receipt.stage();
      var previous = latest.get(stage);
      if (previous == null || previous.id().compareTo(receipt.id()) < 0) latest.put(stage, receipt);
    }
    return latest;
  }

  private static boolean verified(
      ArtifactScope scope,
      SiteArtifacts.Receipt receipt,
      @Nullable String dimension,
      long before,
      long after) {
    // The same full inspection as ReceiptInspection.inspect, including the request's dimension.
    var read = ReceiptInspection.read(scope, receipt.id(), true, RecordLimits.DEFAULT);
    var header = read.header();
    var request = read.request();
    if (header == null || request == null || !request.dimension().equals(dimension)) return false;
    var fields = header.members();
    return "done".equals(fields.get("state"))
        && "apply".equals(fields.get("kind"))
        && receipt.planId().equals(fields.get("plan_id"))
        && receipt.server().equals(fields.get("server"))
        && Objects.equals(receipt.stage(), fields.get("stage"))
        && request.fingerprint().equals(receipt.request())
        && fields.get("result") instanceof Map<?, ?> result
        && result.get("finished_tick") instanceof Long tick
        && tick.equals(receipt.changedTick())
        && tick >= before
        && tick <= after;
  }

  private static List<PlanCellFiles.Change> changes(PlanCells.Result cells) {
    return cells.cells().stream()
        .filter(cell -> cell.kind() != PlanCells.Kind.CONFIRM)
        .map(cell -> {
          var from = Objects.requireNonNull(cell.from());
          var to = cell.to();
          if (cell.kind() == PlanCells.Kind.CONFLICT
              || from.payload() != null
              || to != null && to.payload() != null)
            throw new IllegalArgumentException("Cannot prove this cell from a snapshot.");
          return new PlanCellFiles.Change(cell.x(), cell.y(), cell.z(), null, from, to);
        })
        .toList();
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
      if (!readInFull(was, is)) return false;
      if (!touched) {
        if (!was.equals(is)) return false;
        continue;
      }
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
    var cells = new Object[cellCount(height)];
    int at = 0;
    for (int i = 0; i < runs.size(); i += 2) {
      var content = palette.get(((Long) runs.get(i)).intValue());
      int end = at + ((Long) runs.get(i + 1)).intValue();
      while (at < end) cells[at++] = content;
    }
    return cells;
  }

  private static int cellCount(long height) {
    if (height <= 0 || height > Integer.MAX_VALUE / (SIDE * SIDE))
      throw new IllegalArgumentException("Invalid snapshot height.");
    return (int) height * SIDE * SIDE;
  }

  /// Validate even unchanged chunks, before allocating the arrays for the touched ones.
  private static void checkRuns(Map<?, ?> chunk, long height) {
    var palette = (List<?>) Objects.requireNonNull(chunk.get("palette"));
    var runs = (List<?>) Objects.requireNonNull(chunk.get("runs"));
    if (runs.size() % 2 != 0) throw new IllegalArgumentException("Incomplete run.");
    int remaining = cellCount(height);
    for (int i = 0; i < runs.size(); i += 2) {
      long index = (Long) runs.get(i);
      long length = (Long) runs.get(i + 1);
      if (index < 0 || index >= palette.size() || length <= 0 || length > remaining)
        throw new IllegalArgumentException("Invalid palette index or run length.");
      remaining -= (int) length;
    }
    if (remaining != 0) throw new IllegalArgumentException("The runs stop short.");
  }

  /// A snapshot, or a manifest's tiles read as the one world they cover.
  private static Volume volume(ArtifactScope scope, String digest) throws IOException {
    var manifest = scope.manifests().resolve(digest + ".json");
    var chunks = new HashMap<List<?>, Map<?, ?>>();
    int[] left = {MAX_SNAPSHOT_BYTES};
    if (!Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS)) {
      var capture = snapshot(scope, digest, left);
      addChunks(capture, chunks);
      return volume(capture, chunks);
    }
    var listing = json(manifest, left, scope.format() == null ? null : digest);
    for (var tile : (List<?>) Objects.requireNonNull(listing.get("tiles"))) {
      var entry = (Map<?, ?>) tile;
      var name = SiteArtifacts.digest(entry.get("digest"));
      if (name == null) throw new IOException("A tile names no snapshot.");
      var capture = snapshot(scope, name, left);
      if (!Objects.equals(entry.get("box"), capture.get("box"))
          || !Objects.equals(listing.get("dimension"), capture.get("dimension"))
          || !Objects.equals(listing.get("height"), capture.get("height"))
          || !Objects.equals(listing.get("min_y"), capture.get("min_y")))
        throw new IOException("The tile does not match its manifest.");
      addChunks(capture, chunks);
    }
    if (chunks.isEmpty()) throw new IOException("The manifest has no tiles.");
    return volume(listing, chunks);
  }

  private static Volume volume(Map<?, ?> source, Map<List<?>, Map<?, ?>> chunks) {
    return new Volume(
        Objects.requireNonNull(source.get("dimension")),
        (Long) Objects.requireNonNull(source.get("min_y")),
        (Long) Objects.requireNonNull(source.get("height")),
        chunks);
  }

  /// Every position must be inside the box and unique. With exactly its area in chunks, that proves
  /// coverage without allocating a grid from the declared size.
  private static void addChunks(Map<?, ?> snapshot, Map<List<?>, Map<?, ?>> chunks) {
    var box = (Map<?, ?>) Objects.requireNonNull(snapshot.get("box"));
    long cx = (Long) Objects.requireNonNull(box.get("cx"));
    long cz = (Long) Objects.requireNonNull(box.get("cz"));
    long width = (Long) Objects.requireNonNull(box.get("count_x"));
    long depth = (Long) Objects.requireNonNull(box.get("count_z"));
    var entries = (List<?>) Objects.requireNonNull(snapshot.get("chunks"));
    if (width <= 0
        || depth <= 0
        || width > entries.size()
        || depth > entries.size()
        || width * depth != entries.size()) throw new IllegalArgumentException("Incomplete box.");
    long height = (Long) Objects.requireNonNull(snapshot.get("height"));
    for (var item : entries) {
      var chunk = (Map<?, ?>) item;
      var position = (List<?>) Objects.requireNonNull(chunk.get("chunk"));
      if (position.size() != 2
          || !inside(position.get(0), cx, width)
          || !inside(position.get(1), cz, depth))
        throw new IllegalArgumentException("Invalid chunk.");
      if (!"ok".equals(chunk.get("status"))) throw new IllegalArgumentException("Unread chunk.");
      checkRuns(chunk, height);
      if (chunks.put(position, chunk) != null)
        throw new IllegalArgumentException("Duplicate chunk.");
    }
  }

  private static boolean inside(@Nullable Object value, long start, long count) {
    return value instanceof Long coordinate
        && coordinate >= Integer.MIN_VALUE
        && coordinate <= Integer.MAX_VALUE
        && coordinate >= start
        && coordinate - start >= 0
        && coordinate - start < count;
  }

  private static Map<?, ?> snapshot(ArtifactScope scope, String digest, int[] left)
      throws IOException {
    if (scope.format() != null && WorldSnapshotFacts.read(scope, digest) == null)
      throw new IOException("Invalid world snapshot.");
    return json(
        scope.snapshots().resolve(digest + ".json"), left, scope.format() == null ? null : digest);
  }

  private static Map<?, ?> json(Path file, int[] left, @Nullable String digest) throws IOException {
    var text = ArtifactJson.read(file, left[0]);
    if (digest != null
        && !digest.equals(ArtifactSha256.hexDigest(text.getBytes(StandardCharsets.UTF_8))))
      throw new IOException("Snapshot content changed.");
    left[0] -= text.length();
    return (Map<?, ?>) Objects.requireNonNull(Json.parse(text));
  }
}
