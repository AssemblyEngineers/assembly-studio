package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// Lightweight disk catalog for navigation, not authorization to apply or roll back a plan. Dates
/// are artifact file modification times because plan IDs do not encode chronology. Reads plan
/// metadata and receipt headers. World rollbacks also need the checked request evidence.
public final class SiteArtifacts {
  private static final String SHA256_PREFIX = "sha256:";

  /// @param snapshot the world snapshot the manifest records the plan was compiled against
  ///   (`info.snapshot`), as the 64 digits that name its stored file, or null
  /// @param registry the block list the plan holds a copy of (`files` gives `registry.json` the
  ///   stored dump's content hash), in the same form, or null
  /// @param model the model hash of the design the plan was made from (`model`), in the same form,
  ///   or null. Two plans with the same one were made from the same design.
  /// @param designInputs the validated manifest's identity and dependency list, or null when no
  ///   supported manifest could be read
  /// @param stages how many stages a plan made with `--stage` has (`stages.json`), or null for a
  ///   plan made without, or one whose stages could not be read
  /// @param applied whether finished Apply receipts hold the plan in the world on the server the
  ///   catalog was read for ([#holdingApply])
  public record Plan(
      String id,
      Instant modified,
      boolean applied,
      boolean clearOfBlockingFindings,
      @Nullable String snapshot,
      @Nullable String registry,
      @Nullable String dimension,
      @Nullable String model,
      @Nullable Integer stages,
      @Nullable PlanDesignInputs designInputs,
      boolean historical) {
    public Plan(
        String id,
        Instant modified,
        boolean applied,
        boolean clearOfBlockingFindings,
        @Nullable String snapshot,
        @Nullable String registry,
        @Nullable String dimension,
        @Nullable String model,
        @Nullable Integer stages,
        @Nullable PlanDesignInputs designInputs) {
      this(
          id,
          modified,
          applied,
          clearOfBlockingFindings,
          snapshot,
          registry,
          dimension,
          model,
          stages,
          designInputs,
          false);
    }

    private Plan withApplied(boolean held) {
      return new Plan(
          id,
          modified,
          held,
          clearOfBlockingFindings,
          snapshot,
          registry,
          dimension,
          model,
          stages,
          designInputs,
          historical);
    }

    public Plan(
        String id,
        Instant modified,
        boolean applied,
        boolean clearOfBlockingFindings,
        @Nullable String snapshot,
        @Nullable String registry,
        @Nullable String dimension,
        @Nullable String model,
        @Nullable Integer stages) {
      this(
          id,
          modified,
          applied,
          clearOfBlockingFindings,
          snapshot,
          registry,
          dimension,
          model,
          stages,
          null);
    }

    public Plan(String id, Instant modified, boolean applied, boolean clearOfBlockingFindings) {
      this(id, modified, applied, clearOfBlockingFindings, null, null, null, null, null);
    }

    public Plan(
        String id,
        Instant modified,
        boolean applied,
        boolean clearOfBlockingFindings,
        @Nullable String snapshot,
        @Nullable String registry,
        @Nullable String dimension,
        @Nullable String model) {
      this(
          id,
          modified,
          applied,
          clearOfBlockingFindings,
          snapshot,
          registry,
          dimension,
          model,
          null);
    }

    public Plan(
        String id,
        Instant modified,
        boolean applied,
        boolean clearOfBlockingFindings,
        @Nullable String snapshot,
        @Nullable String registry,
        @Nullable String dimension) {
      this(
          id,
          modified,
          applied,
          clearOfBlockingFindings,
          snapshot,
          registry,
          dimension,
          null,
          null);
    }

    public Plan(
        String id,
        Instant modified,
        boolean applied,
        boolean clearOfBlockingFindings,
        @Nullable String snapshot,
        @Nullable String registry) {
      this(id, modified, applied, clearOfBlockingFindings, snapshot, registry, null, null, null);
    }
  }

  /// @param changedTick the game tick by which the receipt's run had finished writing to the world,
  ///   [Long#MAX_VALUE] while the run is queued or under way, so it may be writing still, or null
  ///   when the receipt records no run
  public record Receipt(
      String id,
      String planId,
      String kind,
      String state,
      String server,
      Instant modified,
      @Nullable Long changedTick,
      @Nullable String dimension,
      @Nullable Long stage,
      @Nullable String request,
      @Nullable String assembly,
      @Nullable String aeVersion) {
    public Receipt(
        String id,
        String planId,
        String kind,
        String state,
        String server,
        Instant modified,
        @Nullable Long changedTick,
        @Nullable String dimension,
        @Nullable Long stage,
        @Nullable String request) {
      this(
          id,
          planId,
          kind,
          state,
          server,
          modified,
          changedTick,
          dimension,
          stage,
          request,
          null,
          null);
    }

    private Receipt withState(String effectiveState) {
      return new Receipt(
          id,
          planId,
          kind,
          effectiveState,
          server,
          modified,
          changedTick,
          dimension,
          stage,
          request,
          assembly,
          aeVersion);
    }

    public Receipt(
        String id,
        String planId,
        String kind,
        String state,
        String server,
        Instant modified,
        @Nullable Long changedTick,
        @Nullable String dimension,
        @Nullable Long stage) {
      this(id, planId, kind, state, server, modified, changedTick, dimension, stage, null);
    }

    public Receipt(
        String id, String planId, String kind, String state, String server, Instant modified) {
      this(id, planId, kind, state, server, modified, null, null, null);
    }

    public Receipt(
        String id,
        String planId,
        String kind,
        String state,
        String server,
        Instant modified,
        @Nullable Long changedTick,
        @Nullable String dimension) {
      this(id, planId, kind, state, server, modified, changedTick, dimension, null);
    }

    public Receipt(
        String id,
        String planId,
        String kind,
        String state,
        String server,
        Instant modified,
        @Nullable Long changedTick) {
      this(id, planId, kind, state, server, modified, changedTick, null, null);
    }
  }

  /// @param server the server whose receipts say whether a plan is applied, or null for any server
  public record Snapshot(List<Plan> plans, List<Receipt> receipts, @Nullable String server) {
    public Snapshot {
      plans = List.copyOf(plans);
      receipts = List.copyOf(receipts);
    }

    public Snapshot(List<Plan> plans, List<Receipt> receipts) {
      this(plans, receipts, null);
    }
  }

  private SiteArtifacts() {}

  /// Call off the EDT, then publish the immutable snapshot to the tree and other artifact lists.
  public static Snapshot read(Path root) {
    return read(root, null);
  }

  /// As [#read(Path)], with a plan applied only by receipts of `server`, the server Studio applies
  /// to, or of any server when it is null.
  public static Snapshot read(Path root, @Nullable String server) {
    var receipts = new ArrayList<Receipt>();
    for (var id : ReceiptInspection.discover(root).receiptIds()) {
      var file = root.resolve("receipts").resolve(id).resolve("receipt.json");
      receipts.add(receipt(file, id, null));
    }
    var plans = new ArrayList<Plan>();
    for (var id : PlanInspection.discover(root).planIds()) {
      var manifest = root.resolve(".ae/plans").resolve(id).resolve("manifest.json");
      var read = plan(manifest, id, false);
      boolean applied = holdingApply(receipts, id, read.stages(), server) != null;
      plans.add(read.withApplied(applied));
    }
    return catalog(plans, receipts, server);
  }

  public static Snapshot read(WorldFormat world) {
    return read(world, null);
  }

  /// Keep navigation header-only unless a rollback needs its inverse checked.
  public static Snapshot read(WorldFormat world, @Nullable String server) {
    var scope = ArtifactScope.world(world);
    var receipts = new ArrayList<Receipt>();
    var plans = new ArrayList<Plan>();
    try {
      scope.checkCurrent();
      var history = ReceiptInspection.discover(world);
      for (String id : history.receiptIds()) {
        Path file = scope.receipts().resolve(id).resolve("receipt.json");
        receipts.add(receipt(file, id, world));
      }
      var applies = appliesByPlan(world, receipts);
      for (String id : PlanInspection.discover(world).planIds()) {
        var plan = worldPlan(world, id);
        boolean applied =
            plan.designInputs() != null
                && heldByWorldApply(world, plan, applies.getOrDefault(id, List.of()), server);
        plans.add(plan.withApplied(applied));
      }
      scope.checkCurrent();
      return catalog(plans, receipts, server);
    } catch (IOException | SecurityException changed) {
      return new Snapshot(List.of(), List.of(), server);
    }
  }

  private static Map<String, List<Receipt>> appliesByPlan(
      WorldFormat world, List<Receipt> receipts) {
    if (!completeHistory(world, receipts)) {
      // A saved apply can still say done after a reversal. Publish no effective states
      // from an incomplete history, including any states checked before the failure.
      receipts.replaceAll(receipt -> receipt.withState("unavailable"));
      return Map.of();
    }
    var applies = new HashMap<String, List<Receipt>>();
    for (var receipt : receipts) {
      if (receipt.kind().equals("apply"))
        applies.computeIfAbsent(receipt.planId(), ignored -> new ArrayList<>()).add(receipt);
    }
    return applies;
  }

  private static boolean heldByWorldApply(
      WorldFormat world, Plan plan, List<Receipt> receipts, @Nullable String server) {
    if (plan.stages() != null && plan.stages() == 0) return false;
    for (var receipt : receipts) {
      if (world.importedReceipt(receipt.id()) != plan.historical()) return false;
      if (receipt.dimension() != null && !receipt.dimension().equals(plan.dimension()))
        return false;
      if (receipt.stage() == null
          ? plan.stages() != null
          : plan.stages() == null || receipt.stage() >= plan.stages()) return false;
    }
    return holdingApply(receipts, plan.id(), plan.stages(), server) != null;
  }

  private static boolean completeHistory(WorldFormat world, List<Receipt> receipts) {
    boolean needsStore = false;
    int number = 0;
    for (var receipt : receipts) {
      if (!receipt.id().equals(ReceiptStoreFiles.sequenceId(++number))
          || receipt.state().equals("unavailable")) return false;
      if ((receipt.kind().equals("rollback") && receipt.state().equals("done"))
          || receipt.state().equals("rolled_back")) needsStore = true;
    }
    if (!needsStore) return true;
    var store = ReceiptStoreInspection.inspect(world);
    if (store.status() != ReceiptStoreInspection.Status.RECORDED
        || store.receipts().size() != receipts.size()) return false;
    for (int i = 0; i < receipts.size(); i++) {
      var saved = receipts.get(i);
      var checked = store.receipts().get(i);
      if (!saved.id().equals(checked.id())
          || !saved.planId().equals(checked.planId())
          || !saved.kind().equals(checked.kind())
          || !saved.server().equals(checked.server())) return false;
      receipts.set(i, saved.withState(checked.state()));
    }
    return true;
  }

  private static Snapshot catalog(
      List<Plan> plans, List<Receipt> receipts, @Nullable String server) {
    receipts.sort(
        Comparator.comparing(Receipt::modified)
            .reversed()
            .thenComparing(Receipt::id, Comparator.reverseOrder()));
    plans.sort(Comparator.comparing(Plan::modified).reversed().thenComparing(Plan::id));
    return new Snapshot(plans, receipts, server);
  }

  /// The id of the receipt of the Apply that holds a plan in the world on `server`, or null when
  /// none does. Only receipts to that server count: an Apply rehearsed on a sandbox says nothing of
  /// a live server. A null `server` counts every server.
  ///
  /// A plan with no stages is held by its newest finished Apply receipt; a receipt that was rolled
  /// back is no longer finished. A plan of `stages` stages is held only when each stage is applied:
  /// when the latest Apply receipt of the stage, the one with the highest id, is finished. Apply
  /// can resume a plan by sending the stages that have yet to finish. It is then held by the last
  /// stage's receipt.
  public static @Nullable String holdingApply(
      List<Receipt> receipts, String plan, @Nullable Integer stages, @Nullable String server) {
    if (stages == null || stages == 0) {
      String newest = null;
      for (var receipt : receipts)
        if (applyTo(receipt, plan, server)
            && receipt.state().equals("done")
            && (newest == null || receipt.id().compareTo(newest) > 0)) newest = receipt.id();
      return newest;
    }
    var latest = latestStages(receipts, plan, stages, server);
    for (var receipt : latest) if (receipt == null || !receipt.state().equals("done")) return null;
    // The loop above found each stage applied.
    return Objects.requireNonNull(latest[stages - 1]).id();
  }

  /// How many stages of a staged plan are applied on `server`, by the rule of [#holdingApply].
  public static int stagesApplied(
      List<Receipt> receipts, String plan, int stages, @Nullable String server) {
    int applied = 0;
    for (var receipt : latestStages(receipts, plan, stages, server))
      if (receipt != null && receipt.state().equals("done")) applied++;
    return applied;
  }

  private static @Nullable Receipt[] latestStages(
      List<Receipt> receipts, String plan, int stages, @Nullable String server) {
    @Nullable Receipt[] latest = new Receipt[stages];
    for (var receipt : receipts) {
      if (!applyTo(receipt, plan, server) || receipt.stage() == null) continue;
      long stage = receipt.stage();
      if (stage < 0 || stage >= stages) continue;
      var known = latest[(int) stage];
      if (known == null || receipt.id().compareTo(known.id()) > 0) latest[(int) stage] = receipt;
    }
    return latest;
  }

  /// Whether the Engine refuses to roll `receipt` back alone, because a later stage of its plan is
  /// applied on its server. Unknown when a record that could be one can't be read, or a later stage
  /// is still under way.
  public enum LaterStages {
    NONE,
    APPLIED,
    UNKNOWN
  }

  public static LaterStages laterStages(List<Receipt> receipts, Receipt receipt) {
    if (receipt.state().equals("unavailable")) return LaterStages.UNKNOWN;
    if (receipt.stage() == null) return LaterStages.NONE;
    if (receipt.server().isBlank()) return LaterStages.UNKNOWN;
    var later = LaterStages.NONE;
    for (var other : receipts) {
      if (other.state().equals("unavailable")) return LaterStages.UNKNOWN;
      if (!applyTo(other, receipt.planId(), receipt.server())
          || other.stage() == null
          || other.stage() <= receipt.stage()) continue;
      if (other.state().equals("prepared")) return LaterStages.UNKNOWN;
      if (other.state().equals("done")) later = LaterStages.APPLIED;
    }
    return later;
  }

  private static boolean applyTo(Receipt receipt, String plan, @Nullable String server) {
    return receipt.planId().equals(plan)
        && receipt.kind().equals("apply")
        && (server == null || server.equals(receipt.server()));
  }

  /// The manifest time used to associate a plan's cell check with its list row.
  public static Instant planModified(Path root, String id) {
    return modified(root.resolve(".ae/plans").resolve(id).resolve("manifest.json"));
  }

  public static Instant planModified(WorldFormat world, String id) {
    try {
      var plan = WorldPlan.resolve(world, id);
      var time = plan == null ? Instant.EPOCH : modified(plan.manifest());
      world.checkCurrent();
      return time;
    } catch (IOException | IllegalArgumentException | SecurityException unreadable) {
      return Instant.EPOCH;
    }
  }

  private static Plan worldPlan(WorldFormat world, String id) {
    var legacy = world.legacy();
    boolean historical = legacy != null && legacy.plans().containsKey(id);
    try {
      var metadata = WorldPlan.catalogMetadata(world, id);
      var fields = metadata.fields();
      var info = (Map<?, ?>) Objects.requireNonNull(fields.get("info"));
      Integer stages = null;
      if (metadata.files().containsKey("stages.json")) {
        var values = ArtifactJson.parse(metadata.companion("stages.json"));
        PlanCompanionSchema.stages(values);
        var counts = ((Map<?, ?>) Objects.requireNonNull(values)).get("stages");
        stages = ((List<?>) Objects.requireNonNull(counts)).size();
      }
      return new Plan(
          id,
          modified(metadata.plan().manifest()),
          false,
          Boolean.FALSE.equals(fields.get("blocking")),
          digest(info.get("snapshot")),
          digest(metadata.files().get("registry.json")),
          ReceiptSchema.required(fields, "dimension"),
          digest(fields.get("model")),
          stages,
          PlanDesignInputs.inputs(metadata.fingerprint(), fields),
          historical);
    } catch (IOException | IllegalArgumentException | SecurityException unreadable) {
      return new Plan(
          id, Instant.EPOCH, false, false, null, null, null, null, null, null, historical);
    }
  }

  private static Plan plan(Path manifest, String id, boolean applied) {
    var modified = modified(manifest);
    try {
      if (Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS)) {
        String text = ArtifactJson.read(manifest, PlanInspection.MAX_MANIFEST_BYTES);
        if (ArtifactJson.parse(text) instanceof Map<?, ?> map && id.equals(map.get("plan_id")))
          return catalogPlan(manifest, id, applied, modified, text, map);
      }
    } catch (IOException | IllegalArgumentException | SecurityException invalid) {
      // A manifest that cannot be read says nothing of the plan.
    }
    return new Plan(id, modified, applied, false);
  }

  private static Plan catalogPlan(
      Path manifest, String id, boolean applied, Instant modified, String text, Map<?, ?> map) {
    var files = map.get("files") instanceof Map<?, ?> listed ? listed : Map.of();
    var info = map.get("info") instanceof Map<?, ?> recorded ? recorded : Map.of();
    return new Plan(
        id,
        modified,
        applied,
        Boolean.FALSE.equals(map.get("blocking")),
        digest(info.get("snapshot")),
        digest(files.get("registry.json")),
        map.get("dimension") instanceof String dimension ? dimension : null,
        digest(map.get("model")),
        files.containsKey("stages.json") ? stages(manifest.resolveSibling("stages.json")) : null,
        designInputs(text, map));
  }

  private static @Nullable PlanDesignInputs designInputs(String text, Map<?, ?> map) {
    try {
      return PlanDesignInputs.fromManifest(text, map);
    } catch (IllegalArgumentException unsupported) {
      // Browsing still shows the artifact; its dependency list cannot establish freshness.
      return null;
    }
  }

  /// How many stages a plan's `stages.json` lists, or null when it can't be read.
  private static @Nullable Integer stages(Path file) {
    try {
      if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
          && ArtifactJson.parse(ArtifactJson.read(file, PlanLimits.DEFAULT.documentBytes()))
              instanceof Map<?, ?> map
          && map.get("stages") instanceof List<?> stages) return stages.size();
    } catch (IOException | IllegalArgumentException | SecurityException unreadable) {
      // A plan whose stages can't be read is judged as one with none.
    }
    return null;
  }

  /// What a stored world snapshot says of itself: the game tick it was read at and its dimension.
  public record SnapshotFacts(long tick, String dimension) {}

  // Snapshot files are named by the digest of their content, and the content holds these, so what
  // was once read stays true.
  private static final Map<String, SnapshotFacts> FACTS =
      new java.util.concurrent.ConcurrentHashMap<>();
  // A snapshot's members are written in order of their names, so it ends with these three.
  private static final java.util.regex.Pattern TAIL =
      java.util.regex.Pattern.compile(
          "\"dimension\":\"([^\"\\\\]+)\",\"height\":-?\\d+,\"min_y\":-?\\d+,\"tick\":(\\d+)\\}\\s*$");
  private static final int TAIL_BYTES = 512;

  /// The game tick of the stored world snapshot whose file the digest names, or null when Studio
  /// can't read it.
  public static @Nullable Long snapshotTick(Path root, String digest) {
    var facts = snapshotFacts(root, digest);
    return facts == null ? null : facts.tick();
  }

  public static @Nullable Long snapshotTick(WorldFormat world, String digest) {
    var facts = snapshotFacts(world, digest);
    return facts == null ? null : facts.tick();
  }

  /// A world lookup verifies the digest in this store even when another root has the same selector.
  public static @Nullable SnapshotFacts snapshotFacts(WorldFormat world, @Nullable String digest) {
    if (digest == null || !isLowercaseHexDigest(digest, 0)) return null;
    try {
      return WorldSnapshotFacts.read(ArtifactScope.world(world), digest);
    } catch (IOException | IllegalArgumentException | SecurityException unreadable) {
      return null;
    }
  }

  /// The tick and dimension of the stored world snapshot whose file the digest names, or null when
  /// Studio can't read them. A manifest of tiles gives its own; a snapshot ends with them, so only
  /// the end of a large file is read. Call off the event thread.
  public static @Nullable SnapshotFacts snapshotFacts(Path root, @Nullable String digest) {
    if (digest == null || !isLowercaseHexDigest(digest, 0)) return null;
    var known = FACTS.get(digest);
    if (known != null) return known;
    SnapshotFacts facts = null;
    var manifest = root.resolve(".ae/manifests").resolve(digest + ".json");
    var snapshot = root.resolve(".ae/snapshots").resolve(digest + ".json");
    try {
      if (Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS)) {
        if (ArtifactJson.parse(ArtifactJson.read(manifest)) instanceof Map<?, ?> map
            && map.get("tick") instanceof Long tick
            && map.get("dimension") instanceof String dimension)
          facts = new SnapshotFacts(tick, dimension);
      } else if (Files.isRegularFile(snapshot, LinkOption.NOFOLLOW_LINKS)) {
        try (var channel = Files.newByteChannel(snapshot, LinkOption.NOFOLLOW_LINKS)) {
          long size = channel.size();
          var tail = java.nio.ByteBuffer.allocate((int) Math.min(size, TAIL_BYTES));
          channel.position(size - tail.capacity());
          while (tail.hasRemaining() && channel.read(tail) >= 0) {}
          var text =
              new String(tail.array(), 0, tail.position(), java.nio.charset.StandardCharsets.UTF_8);
          var found = TAIL.matcher(text);
          if (found.find())
            facts = new SnapshotFacts(Long.parseLong(found.group(2)), found.group(1));
        }
      }
    } catch (IOException | IllegalArgumentException | SecurityException unreadable) {
      return null;
    }
    if (facts != null) FACTS.put(digest, facts);
    return facts;
  }

  /// The 64 lowercase ASCII hex digits that name the stored file, or null for anything else. A
  /// fingerprint may start with the literal `sha256:` prefix.
  public static @Nullable String digest(@Nullable Object fingerprint) {
    if (!(fingerprint instanceof String text)) return null;
    int start = text.startsWith(SHA256_PREFIX) ? SHA256_PREFIX.length() : 0;
    if (!isLowercaseHexDigest(text, start)) return null;
    return start == 0 ? text : text.substring(start);
  }

  private static boolean isLowercaseHexDigest(String text, int start) {
    if (text.length() - start != 64) return false;
    for (int i = start; i < text.length(); i++) {
      char digit = text.charAt(i);
      if (!(digit >= '0' && digit <= '9') && !(digit >= 'a' && digit <= 'f')) {
        return false;
      }
    }
    return true;
  }

  private static Receipt receipt(Path file, String id, @Nullable WorldFormat world) {
    var modified = modified(file);
    try {
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
        return new Receipt(id, "", "", "unavailable", "", modified);
      // The list says nothing of the cells, so only the receipt is read, an entry at a time.
      var header = RecordReader.header(file, RecordLimits.DEFAULT, world);
      var map = header.members();
      if (!id.equals(map.get("receipt_id")))
        return new Receipt(id, "", "", "unavailable", "", modified);
      return new Receipt(
          id,
          ReceiptSchema.required(map, "plan_id"),
          ReceiptSchema.required(map, "kind"),
          ReceiptSchema.required(map, "state"),
          ReceiptSchema.required(map, "server"),
          modified,
          changedTick(map),
          map.get("dimension") instanceof String dimension ? dimension : null,
          map.get("stage") instanceof Long stage ? stage : null,
          map.get("request") instanceof String request ? request : null,
          header.assembly(),
          (String) map.get("ae_version"));
    } catch (IOException | IllegalArgumentException | SecurityException exception) {
      return new Receipt(id, "", "", "unavailable", "", modified);
    }
  }

  /// The tick by which the receipt's run had finished writing, [Long#MAX_VALUE] while it may still
  /// be writing, or null when it has written nothing. A prepared receipt with a request and no
  /// result is a run under way: its request may reach the server before the result is recorded.
  private static @Nullable Long changedTick(Map<?, ?> receipt) {
    if (receipt.get("result") instanceof Map<?, ?> run)
      return run.get("finished_tick") instanceof Long tick ? tick : Long.MAX_VALUE;
    if ("prepared".equals(receipt.get("state")) && receipt.get("request") != null)
      return Long.MAX_VALUE;
    return null;
  }

  private static Instant modified(Path file) {
    try {
      return Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toInstant();
    } catch (IOException | SecurityException exception) {
      return Instant.EPOCH;
    }
  }
}
