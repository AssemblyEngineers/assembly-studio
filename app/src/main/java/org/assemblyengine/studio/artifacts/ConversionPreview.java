package org.assemblyengine.studio.artifacts;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// The original canonical preview is the complete display data, including the inventory, ordered
/// moves, output paths, plan and undo limit. Only that object is fingerprinted.
public record ConversionPreview(
    String canonical,
    String fingerprint,
    @Nullable String world,
    @Nullable String assembly,
    @Nullable String dimension,
    @Nullable Long archiveBytes,
    @Nullable Long freeBytes,
    @Nullable List<String> servers,
    List<Finding> warnings,
    List<Finding> refusals) {

  public record Finding(String path, String reason) {}

  public enum Operation {
    CONVERT,
    UNDO
  }

  public record Report(String status, String reason) {}

  public static ConversionPreview read(
      String stdout, int exit, Path root, Operation operation, String assembly) {
    var envelope =
        reply(stdout, "preview", "fingerprint", "free_bytes", "server", "client_refusals");
    if (!List.of().equals(envelope.get("client_refusals"))) throw malformed();
    var fields =
        object(
            envelope.get("preview"),
            "format",
            "operation",
            "root",
            "world",
            "assembly",
            "dimension",
            "inputs",
            "moves",
            "create",
            "remove",
            "unchanged",
            "archive",
            "outputs",
            "names",
            "plan",
            "warnings",
            "refusals",
            "undo",
            "block_writes",
            "server_changes");
    var canonical = CanonicalJson.encode(fields);
    var digest = ArtifactSha256.fingerprint(canonical.getBytes(StandardCharsets.UTF_8));
    if (!digest.equals(envelope.get("fingerprint"))) throw malformed();
    requireScope(fields, root, operation);
    var refusals = findings(fields.get("refusals"));
    boolean blocked = !refusals.isEmpty();
    if (exit != (blocked ? 1 : 0)) throw malformed();
    var selected = optional(fields.get("assembly"));
    if (!assembly.equals(selected) && !(blocked && operation == Operation.UNDO && selected == null))
      throw malformed();
    var world = optional(fields.get("world"));
    var dimension = optional(fields.get("dimension"));
    var archive = object(fields.get("archive"), "bytes", "path");
    string(archive.get("path"));
    var bytes = number(archive.get("bytes"));
    if (!blocked) requireIdentity(world, dimension, bytes);
    changes(fields, blocked);
    plan(fields.get("plan"));
    var servers = envelope.get("server");
    return new ConversionPreview(
        canonical,
        digest,
        world,
        selected,
        dimension,
        bytes,
        number(envelope.get("free_bytes")),
        servers == null ? null : strings(servers),
        findings(fields.get("warnings")),
        refusals);
  }

  private static void requireScope(Map<?, ?> fields, Path root, Operation operation) {
    if (!Long.valueOf(2).equals(fields.get("format"))
        || !root.isAbsolute()
        || !root.equals(root.normalize())
        || !root.toString().equals(fields.get("root"))
        || !(operation == Operation.CONVERT ? "convert" : "undo").equals(fields.get("operation"))
        || !Long.valueOf(0).equals(fields.get("block_writes"))
        || !Boolean.FALSE.equals(fields.get("server_changes"))) throw malformed();
  }

  private static void requireIdentity(
      @Nullable String world, @Nullable String dimension, @Nullable Long bytes) {
    if (world == null
        || !world.matches(WorldFormat.NAME)
        || dimension == null
        || !dimension.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")
        || bytes == null) throw malformed();
  }

  /// A result is a process report. The caller must inspect the root again before opening it.
  public static Report report(String stdout, int exit, String success) {
    var fields = reply(stdout, "status", "reason");
    var status = string(fields.get("status"));
    if (!(exit == 1 && status.equals("refused")
        || exit == 0
            && (status.equals(success) || success.equals("recovered") && status.equals("settled"))))
      throw malformed();
    return new Report(status, string(fields.get("reason")));
  }

  private static Map<?, ?> reply(String stdout, String... keys) {
    if (!stdout.endsWith("\n")) throw malformed();
    return object(ArtifactJson.parse(stdout.substring(0, stdout.length() - 1)), keys);
  }

  private static void changes(Map<?, ?> fields, boolean blocked) {
    if (!(fields.get("inputs") instanceof Map<?, ?> inputs)
        || !(fields.get("names") instanceof Map<?, ?> names)
        || !(fields.get("moves") instanceof List<?> moves)) throw malformed();
    for (var entry : inputs.entrySet()) {
      string(entry.getKey());
      if (entry.getValue() != null && !string(entry.getValue()).matches("sha256:[0-9a-f]{64}"))
        throw malformed();
    }
    for (var name : names.values()) string(name);
    String previous = "";
    for (var move : moves) {
      if (!(move instanceof List<?> pair) || pair.size() != 2) throw malformed();
      var source = string(pair.getFirst());
      if (CanonicalJson.compareCodePoints(previous, source) >= 0) throw malformed();
      previous = source;
      string(pair.getLast());
    }
    strings(fields.get("create"));
    strings(fields.get("remove"));
    strings(fields.get("unchanged"));
    string(fields.get("undo"));
    var outputs = fields.get("outputs");
    if (blocked && Map.of().equals(outputs)) return;
    for (var path :
        object(outputs, "plans", "receipts", "snapshots", "reviews", "solves", "ownership")
            .values()) string(path);
  }

  private static void plan(@Nullable Object value) {
    var plan = object(value, "status", "writes", "confirmations", "releases", "disowned");
    var status = string(plan.get("status"));
    boolean unavailable = status.equals("unavailable");
    if (!unavailable && !status.equals("planned") && !status.equals("blocked")) throw malformed();
    for (var key : List.of("writes", "confirmations", "disowned")) {
      if ((number(plan.get(key)) == null) != unavailable) throw malformed();
    }
    if (unavailable) {
      if (plan.get("releases") != null) throw malformed();
    } else strings(plan.get("releases"));
  }

  private static List<Finding> findings(@Nullable Object value) {
    if (!(value instanceof List<?> list)) throw malformed();
    var findings = new ArrayList<Finding>();
    for (var item : list) {
      var fields = object(item, "path", "reason");
      findings.add(new Finding(string(fields.get("path")), string(fields.get("reason"))));
    }
    return List.copyOf(findings);
  }

  private static List<String> strings(@Nullable Object value) {
    if (!(value instanceof List<?> list)) throw malformed();
    var strings = new ArrayList<String>();
    String previous = "";
    for (var item : list) {
      var text = string(item);
      if (CanonicalJson.compareCodePoints(previous, text) >= 0) throw malformed();
      strings.add(text);
      previous = text;
    }
    return List.copyOf(strings);
  }

  private static Map<?, ?> object(@Nullable Object value, String... keys) {
    if (!(value instanceof Map<?, ?> fields) || !fields.keySet().equals(Set.of(keys)))
      throw malformed();
    return fields;
  }

  private static @Nullable Long number(@Nullable Object value) {
    if (value == null) return null;
    if (value instanceof Long number && number >= 0) return number;
    throw malformed();
  }

  private static @Nullable String optional(@Nullable Object value) {
    return value == null ? null : string(value);
  }

  private static String string(@Nullable Object value) {
    if (value instanceof String text && !text.isEmpty()) return text;
    throw malformed();
  }

  private static IllegalArgumentException malformed() {
    return new IllegalArgumentException("Invalid world conversion reply.");
  }
}
