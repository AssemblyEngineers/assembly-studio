package org.assemblyengine.studio.cli;

import static org.assemblyengine.studio.cli.EventFields.bad;
import static org.assemblyengine.studio.cli.EventFields.keys;
import static org.assemblyengine.studio.cli.EventFields.object;
import static org.assemblyengine.studio.cli.EventFields.requireLines;
import static org.assemblyengine.studio.cli.EventFields.string;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/** Validates events emitted by the pinned snapshot fetch implementation. */
public final class FetchSnapshotEvents {
  private FetchSnapshotEvents() {}

  public sealed interface Result permits Stored, Refused, Failure, Invalid {}

  public record Stored(String path) implements Result {}

  public record Refused(List<EngineFinding> findings) implements Result {
    public Refused {
      findings = List.copyOf(findings);
    }
  }

  public record Failure(String kind, String detail, String message) implements Result {}

  public record Invalid(String reason) implements Result {}

  public static Result parse(String stdout, int exit, String server) {
    return parse(stdout, exit, server, false);
  }

  /// Reads a fetch's events. A tiled fetch (one with regions) reports each tile it stores or reuses
  /// in a progress event, and ends with the path of the manifest that lists them; a fetch of one
  /// box ends with the path of its snapshot.
  public static Result parse(String stdout, int exit, String server, boolean tiled) {
    return parse(stdout, exit, server, tiled, ".ae");
  }

  public static Result parse(String stdout, int exit, String server, boolean tiled, String store) {
    try {
      validateServer(server);
      requireLines(stdout);
      var lines = stdout.split("\n", -1);
      // The trailing line feed leaves an empty item after the terminal event.
      // Progress events are optional, even for a streamed fetch.
      if (lines.length < 3) throw bad("expected start and terminal event");
      var start = object(Json.parse(lines[0]));
      keys(start, Set.of("event", "command", "server"), Set.of());
      if (!"started".equals(start.get("event"))
          || !"fetch snapshot".equals(start.get("command"))
          || !server.equals(string(start, "server"))) throw bad("start does not match request");
      for (int i = 1; i < lines.length - 2; i++)
        progress(object(Json.parse(lines[i])), tiled, store);
      var terminal = object(Json.parse(lines[lines.length - 2]));
      return switch (string(terminal, "event")) {
        case "finished" -> {
          keys(terminal, Set.of("event", "path"), Set.of());
          String path = string(terminal, "path");
          var stored = tiled ? "manifests" : "snapshots";
          if (exit != 0 || !storedPath(path, store, stored))
            throw bad("invalid stored path or exit");
          yield new Stored(path);
        }
        case "refused" -> {
          keys(terminal, Set.of("event", "findings"), Set.of());
          if (exit != 1 || !(terminal.get("findings") instanceof List<?> list) || list.isEmpty())
            throw bad("invalid refusal or exit");
          var findings = new ArrayList<EngineFinding>();
          for (Object item : list) findings.add(EngineFinding.parse(object(item)));
          yield new Refused(findings);
        }
        case "failed" -> {
          keys(terminal, Set.of("event", "fault"), Set.of());
          var fault = object(terminal.get("fault"));
          String kind = string(fault, "kind");
          String field =
              switch (kind) {
                case "engine" -> "invariant";
                case "io" -> "path";
                default -> throw bad("unknown fault");
              };
          keys(fault, Set.of("kind", "message", field), Set.of());
          if (exit != (kind.equals("engine") ? 3 : 4)) throw bad("fault exit mismatch");
          yield new Failure(kind, string(fault, field), string(fault, "message"));
        }
        default -> throw bad("unknown terminal event");
      };
    } catch (IllegalArgumentException e) {
      return new Invalid("invalid event stream");
    }
  }

  /// A progress event carries a count of work done and, when the command knows it, the total.
  private static void progress(Map<String, @Nullable Object> event, boolean tiled, String store) {
    if (!"progress".equals(event.get("event"))) throw bad("expected a progress event");
    // A tile's progress also says which box it is, where it was stored and whether it was reused.
    keys(
        event,
        Set.of("event", "done"),
        tiled ? Set.of("total", "box", "path", "reused") : Set.of("total"));
    if (!(event.get("done") instanceof Number done) || done.longValue() < 0)
      throw bad("invalid progress count");
    if (tiled
        && event.containsKey("path")
        && !storedPath(string(event, "path"), store, "snapshots")) throw bad("invalid tile path");
    var total = event.get("total");
    if (total != null && (!(total instanceof Number n) || n.longValue() < done.longValue()))
      throw bad("invalid progress total");
  }

  static boolean storedPath(String path, String store, String kind) {
    return path.matches(java.util.regex.Pattern.quote(store) + "/" + kind + "/[0-9a-f]{64}\\.json");
  }

  static void validateServer(String name) {
    if (name == null || !name.matches("[a-z][a-z0-9_-]{0,63}")) throw bad("invalid server name");
  }
}
