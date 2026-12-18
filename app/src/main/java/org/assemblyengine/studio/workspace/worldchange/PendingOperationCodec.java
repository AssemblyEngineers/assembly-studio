package org.assemblyengine.studio.workspace.worldchange;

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
    root.put("version", 1L);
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

  static State decode(String text, Path site) {
    try {
      var root = Json.object(Json.parse(text));
      if (!Long.valueOf(1).equals(root.get("version")) || !site.equals(path(root, "site")))
        return null;
      var operation = decodeOperation(root, site);
      var phase = Phase.valueOf((String) root.get("phase"));
      var snapshot = (String) root.get("snapshot");
      if (snapshot != null && !snapshot.matches("[0-9a-f]{64}")) return null;
      var unchecked = strings(root.get("unchecked"));
      var differences = strings(root.getOrDefault("differences", List.of()));
      if (!validProgress(operation, phase, snapshot, unchecked, differences)) return null;
      var state =
          new State(
              operation, phase, snapshot, unchecked, differences, "", retryOutcome(root, phase));
      return restoreSnapshot(root, state);
    } catch (RuntimeException unreadable) {
      return null;
    }
  }

  private static State restoreSnapshot(Map<String, Object> root, State state) {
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

  private static Optional<RollbackComparison> retryOutcome(Map<String, Object> root, Phase phase) {
    if (!root.containsKey("comparison_unavailable")) return Optional.empty();
    if (phase != Phase.COMPARISON_FAILED
        || !"unreadable".equals(root.get("comparison_unavailable")))
      throw new IllegalArgumentException("Invalid outcome for a pending comparison");
    return Optional.of(new Unavailable(Reason.UNREADABLE));
  }

  private static Operation decodeOperation(Map<String, Object> root, Path site) {
    var target =
        root.containsKey("engine_digest")
            ? new MutationReview.ReadTarget(
                (String) root.get("engine_digest"), (String) root.get("servers_digest"))
            : null;
    var reads = decodeReads(root.get("reads"), target != null);
    var operation =
        new Operation(
            (Boolean) root.get("apply"),
            (String) root.get("server"),
            reads,
            strings(root.get("receipts")),
            path(root, "executable"),
            site,
            (String) root.get("plan"),
            (String) root.get("baseline"),
            target,
            Json.array(root.getOrDefault("reversals", List.of())).stream()
                .map(PendingOperationCodec::decodeReceipt)
                .toList());
    if (!reads.isEmpty()) operation.readConfiguration();
    return operation;
  }

  private static List<Invocation> decodeReads(Object value, boolean reviewedTarget) {
    return Json.array(value).stream().map(item -> decodeRead(item, reviewedTarget)).toList();
  }

  private static Invocation decodeRead(Object item, boolean reviewedTarget) {
    var fields = Json.object(item);
    var executable = path(fields, "executable");
    return new Invocation(
        executable,
        path(fields, "directory"),
        strings(fields.get("arguments")),
        reviewedTarget ? new Engine(executable) : null);
  }

  private static Receipt decodeReceipt(Object item) {
    var fields = Json.object(item);
    boolean hasRequest = fields.containsKey("request");
    var expected =
        hasRequest
            ? Set.of("receipt_id", "rolls_back", "request")
            : Set.of("receipt_id", "rolls_back");
    if (!fields.keySet().equals(expected)) throw new IllegalArgumentException("Invalid reversal");
    return new Receipt(
        (String) fields.get("receipt_id"),
        (String) fields.get("rolls_back"),
        hasRequest ? Optional.of((String) fields.get("request")) : Optional.empty());
  }

  private static boolean validProgress(
      Operation operation,
      Phase phase,
      String snapshot,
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
      new Query(operation.plan(), operation.server(), snapshot, operation.reversals());
    return true;
  }

  private static Path path(Map<String, Object> fields, String key) {
    return Path.of((String) fields.get(key));
  }

  private static List<String> strings(Object value) {
    return Json.array(value).stream().map(String.class::cast).map(Objects::requireNonNull).toList();
  }
}
