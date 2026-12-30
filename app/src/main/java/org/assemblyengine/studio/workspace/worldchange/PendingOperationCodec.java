package org.assemblyengine.studio.workspace.worldchange;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.RollbackComparison;
import org.assemblyengine.studio.serve.RollbackComparison.Query;
import org.assemblyengine.studio.serve.RollbackComparison.Reason;
import org.assemblyengine.studio.serve.RollbackComparison.Receipt;
import org.assemblyengine.studio.serve.RollbackComparison.Unavailable;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Phase;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;
import org.jspecify.annotations.Nullable;

/// Persists the frozen inputs still needed for a retry. Earlier records have no reversal pairs.
final class PendingOperationCodec {
  private PendingOperationCodec() {}

  static String encode(State state) {
    var root = fields(state);
    if (canBindSnapshot(state)) root.put("snapshot_binding", snapshotBinding(root));
    return Json.encode(root) + "\n";
  }

  private static Map<String, Object> fields(State state) {
    var operation = state.operation();
    var root = new LinkedHashMap<String, Object>();
    var world = operation.reads().isEmpty() ? null : operation.reads().getFirst().world();
    root.put("version", world == null ? 1L : 2L);
    if (world != null) root.put("world", encodeWorld(world));
    root.put("phase", state.phase().name());
    root.put("apply", operation.apply());
    root.put("server", operation.server());
    root.put("executable", operation.executable().toString());
    root.put("site", operation.site().toString());
    root.put("receipts", operation.receipts());
    root.put("reads", operation.reads().stream().map(PendingOperationCodec::encodeRead).toList());
    if (operation.plan() != null) root.put("plan", operation.plan());
    if (operation.baseline() != null) root.put("baseline", operation.baseline());
    if (operation.target() != null) {
      root.put("engine_digest", operation.target().executableDigest());
      root.put("servers_digest", operation.target().configurationDigest());
    }
    if (!operation.reversals().isEmpty())
      root.put(
          "reversals",
          operation.reversals().stream().map(PendingOperationCodec::encodeReceipt).toList());
    if (state.snapshot() != null) root.put("snapshot", state.snapshot());
    if (state.phase() == Phase.COMPARISON_FAILED
        && state.restoration().orElse(null) instanceof Unavailable unavailable
        && unavailable.reason() == Reason.UNREADABLE)
      root.put("comparison_unavailable", "unreadable");
    root.put("unchecked", state.unchecked());
    root.put("differences", state.differences());
    return root;
  }

  private static Map<String, Object> encodeWorld(WorldInspection.World world) {
    var assembly = world.assembly();
    // The rollback checksum includes this object's JSON member order across JVM restarts.
    var fields = new LinkedHashMap<String, Object>();
    fields.put("name", world.format().world());
    fields.put("assembly", assembly.name());
    fields.put("dimension", assembly.dimension());
    fields.put("format", world.format().declarationFingerprint());
    fields.put("min", point(assembly.min()));
    fields.put("max", point(assembly.max()));
    return fields;
  }

  private static List<Long> point(WorldInspection.Point point) {
    return List.of(point.x(), point.y(), point.z());
  }

  private static Map<String, Object> encodeRead(Invocation read) {
    var fields = new LinkedHashMap<String, Object>();
    fields.put("executable", read.executable().toString());
    fields.put("directory", read.directory().toString());
    fields.put("arguments", read.arguments());
    return fields;
  }

  private static Map<String, String> encodeReceipt(Receipt receipt) {
    var fields = new LinkedHashMap<String, String>();
    fields.put("receipt_id", receipt.id());
    fields.put("rolls_back", receipt.rollsBack());
    receipt.request().ifPresent(request -> fields.put("request", request));
    return fields;
  }

  static @Nullable State decode(String text, Path site) {
    try {
      // A record that lacks a required member throws here and is reported as unreadable.
      var root = Json.object(Objects.requireNonNull(Json.parse(text)));
      var version = root.get("version");
      if (!(Long.valueOf(1).equals(version) || Long.valueOf(2).equals(version))
          || Long.valueOf(2).equals(version) != root.containsKey("world")
          || !site.equals(path(root, "site"))) return null;
      var operation = decodeOperation(root, site);
      var phase = Phase.valueOf(text(root, "phase"));
      var snapshot = (String) root.get("snapshot");
      if (snapshot != null && !snapshot.matches("[0-9a-f]{64}")) return null;
      var unchecked = strings(Objects.requireNonNull(root.get("unchecked")));
      var differences =
          strings(Objects.requireNonNull(root.getOrDefault("differences", List.of())));
      if (!validProgress(operation, phase, snapshot, unchecked, differences)) return null;
      var state =
          new State(
              operation, phase, snapshot, unchecked, differences, "", retryOutcome(root, phase));
      return restoreSnapshot(root, state);
    } catch (IOException | RuntimeException unreadable) {
      return null;
    }
  }

  private static State restoreSnapshot(Map<String, @Nullable Object> root, State state) {
    if (state.operation().apply() || state.snapshot() == null) return state;
    if (canBindSnapshot(state)
        && snapshotBinding(fields(state)).equals(root.get("snapshot_binding"))) return state;
    // Keep the operation for recovery when the binding is missing or no longer matches. A read
    // retry must review the whole pair again, and a comparison retry has no observation to use.
    return new State(
        state.operation(),
        state.phase(),
        null,
        state.unchecked(),
        state.differences(),
        "",
        state.restoration());
  }

  private static boolean canBindSnapshot(State state) {
    return !state.operation().apply()
        && state.snapshot() != null
        && state.operation().target() != null
        && !state.operation().reads().isEmpty();
  }

  /// Binds Studio's recorded observation to its operation, review and retry stage. This detects
  /// mixed saved inputs. It is a checksum of local progress, with no authentication of the site
  /// files or the source of the samples. Field order comes from [#fields] and its encoders.
  private static String snapshotBinding(Map<String, Object> fields) {
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of()
          .formatHex(digest.digest(Json.encode(fields).getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException unavailable) {
      throw new IllegalStateException("SHA-256 is part of every Java runtime", unavailable);
    }
  }

  private static Optional<RollbackComparison> retryOutcome(
      Map<String, @Nullable Object> root, Phase phase) {
    if (!root.containsKey("comparison_unavailable")) return Optional.empty();
    if (phase != Phase.COMPARISON_FAILED
        || !"unreadable".equals(root.get("comparison_unavailable")))
      throw new IllegalArgumentException("Invalid outcome for a pending comparison");
    return Optional.of(new Unavailable(Reason.UNREADABLE));
  }

  private static Operation decodeOperation(Map<String, @Nullable Object> root, Path site)
      throws IOException {
    var target =
        root.containsKey("engine_digest")
            ? new MutationReview.ReadTarget(
                text(root, "engine_digest"), text(root, "servers_digest"))
            : null;
    var reads = decodeReads(Objects.requireNonNull(root.get("reads")), target != null);
    if (root.containsKey("world")) {
      if (reads.isEmpty() || target == null)
        throw new IllegalArgumentException("Missing reviewed world reads");
      var world = decodeWorld(site, Json.object(Objects.requireNonNull(root.get("world"))));
      reads = reads.stream().map(read -> read.inWorld(world)).toList();
    }
    var operation =
        new Operation(
            (Boolean) Objects.requireNonNull(root.get("apply")),
            text(root, "server"),
            reads,
            strings(Objects.requireNonNull(root.get("receipts"))),
            path(root, "executable"),
            site,
            (String) root.get("plan"),
            (String) root.get("baseline"),
            target,
            Json.array(Objects.requireNonNull(root.getOrDefault("reversals", List.of()))).stream()
                .map(PendingOperationCodec::decodeReceipt)
                .toList());
    if (!reads.isEmpty()) operation.readConfiguration();
    return operation;
  }

  private static WorldInspection.World decodeWorld(Path site, Map<String, @Nullable Object> fields)
      throws IOException {
    var format = WorldFormat.read(site, text(fields, "name"), text(fields, "assembly"));
    var assembly =
        new WorldInspection.Assembly(
            format.assembly(),
            text(fields, "dimension"),
            point(fields.get("min")),
            point(fields.get("max")));
    var world = new WorldInspection.World(format, assembly, null);
    if (!encodeWorld(world).equals(fields)) throw new IOException("The reviewed world changed.");
    world.checkCurrent();
    return world;
  }

  private static WorldInspection.Point point(@Nullable Object value) {
    var coordinates = Json.array(Objects.requireNonNull(value));
    return new WorldInspection.Point(
        (Long) Objects.requireNonNull(coordinates.get(0)),
        (Long) Objects.requireNonNull(coordinates.get(1)),
        (Long) Objects.requireNonNull(coordinates.get(2)));
  }

  private static List<Invocation> decodeReads(Object value, boolean reviewedTarget) {
    return Json.array(value).stream().map(item -> decodeRead(item, reviewedTarget)).toList();
  }

  private static Invocation decodeRead(@Nullable Object item, boolean reviewedTarget) {
    var fields = Json.object(Objects.requireNonNull(item));
    var executable = path(fields, "executable");
    return new Invocation(
        executable,
        path(fields, "directory"),
        strings(Objects.requireNonNull(fields.get("arguments"))),
        reviewedTarget ? new Engine(executable) : null);
  }

  private static Receipt decodeReceipt(@Nullable Object item) {
    var fields = Json.object(Objects.requireNonNull(item));
    boolean hasRequest = fields.containsKey("request");
    var expected =
        hasRequest
            ? Set.of("receipt_id", "rolls_back", "request")
            : Set.of("receipt_id", "rolls_back");
    if (!fields.keySet().equals(expected)) throw new IllegalArgumentException("Invalid reversal");
    return new Receipt(
        text(fields, "receipt_id"),
        text(fields, "rolls_back"),
        hasRequest ? Optional.of(text(fields, "request")) : Optional.empty());
  }

  private static boolean validProgress(
      Operation operation,
      Phase phase,
      @Nullable String snapshot,
      List<String> unchecked,
      List<String> differences) {
    if (operation.apply()) {
      return phase != Phase.COMPARISON_FAILED
          && operation.receipts().containsAll(unchecked)
          && operation.receipts().containsAll(differences)
          && Collections.disjoint(unchecked, differences);
    }
    if (!unchecked.isEmpty() || !differences.isEmpty()) return false;
    if (phase == Phase.COMPARISON_FAILED && snapshot == null) return false;
    if (snapshot != null && !operation.reversals().isEmpty())
      new Query(
          Objects.requireNonNull(operation.plan()),
          operation.server(),
          snapshot,
          operation.reversals());
    return true;
  }

  private static Path path(Map<String, @Nullable Object> fields, String key) {
    return Path.of(text(fields, key));
  }

  private static String text(Map<String, @Nullable Object> fields, String key) {
    return (String) Objects.requireNonNull(fields.get(key));
  }

  private static List<String> strings(Object value) {
    return Json.array(value).stream().map(String.class::cast).map(Objects::requireNonNull).toList();
  }
}
