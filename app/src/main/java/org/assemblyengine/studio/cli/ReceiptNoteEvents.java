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

/**
 * Validates the pinned Engine JSON stream for receipt note, without accepting the resulting
 * artifact.
 */
public final class ReceiptNoteEvents {
  private ReceiptNoteEvents() {}

  public sealed interface Result permits Finished, Refused, EngineFailure, IoFailure, Invalid {}

  public record Finished(String planId, String path) implements Result {}

  public record Refused(List<EngineFinding> findings) implements Result {
    public Refused {
      findings = List.copyOf(findings);
    }
  }

  public record EngineFailure(String invariant, String message) implements Result {}

  public record IoFailure(String path, String message) implements Result {}

  public record Invalid(String reason) implements Result {}

  /** Validates complete LF-terminated stdout, exit status, and the requested plan identity. */
  public static Result parse(String stdout, int exitCode, String plan) {
    return parse(stdout, exitCode, plan, false);
  }

  public static Result parse(String stdout, int exitCode, String plan, boolean rollback) {
    return parse(stdout, exitCode, plan, rollback, ".ae");
  }

  static Result parse(String stdout, int exitCode, String plan, boolean rollback, String store) {
    try {
      if (plan == null || !plan.matches("p-[0-9a-f]{16}")) throw bad("invalid plan");
      requireLines(stdout);
      String[] lines = stdout.split("\n", -1);
      if (lines.length != 3) throw bad("expected start and terminal event");
      Map<String, @Nullable Object> start = object(Json.parse(lines[0]));
      keys(start, Set.of("event", "command", "plan_id"), Set.of());
      if (!"started".equals(start.get("event"))
          || !"receipt note".equals(start.get("command"))
          || !plan.equals(string(start, "plan_id"))) throw bad("start does not match request");
      Map<String, @Nullable Object> terminal = object(Json.parse(lines[1]));
      return switch (string(terminal, "event")) {
        case "finished" -> {
          keys(terminal, Set.of("event", "plan_id", "path"), Set.of());
          if (exitCode != 0) throw bad("finished exit mismatch");
          String id = string(terminal, "plan_id");
          String path = string(terminal, "path");
          if (!id.equals(plan)
              || !path.equals(store + "/reviews/" + plan + (rollback ? ".rollback.json" : ".json")))
            throw bad("invalid plan identity or path");
          yield new Finished(id, path);
        }
        case "refused" -> {
          keys(terminal, Set.of("event", "findings"), Set.of());
          if (exitCode != 1) throw bad("refused exit mismatch");
          yield new Refused(findings(terminal));
        }
        case "failed" -> {
          keys(terminal, Set.of("event", "fault"), Set.of());
          Map<String, @Nullable Object> fault = object(terminal.get("fault"));
          yield switch (string(fault, "kind")) {
            case "engine" -> {
              keys(fault, Set.of("kind", "message", "invariant"), Set.of());
              if (exitCode != 3) throw bad("engine fault exit mismatch");
              yield new EngineFailure(string(fault, "invariant"), string(fault, "message"));
            }
            case "io" -> {
              keys(fault, Set.of("kind", "message", "path"), Set.of());
              if (exitCode != 4) throw bad("I/O fault exit mismatch");
              yield new IoFailure(string(fault, "path"), string(fault, "message"));
            }
            default -> throw bad("unknown fault");
          };
        }
        default -> throw bad("unexpected terminal event");
      };
    } catch (IllegalArgumentException e) {
      return new Invalid(CommandSupport.message(e));
    }
  }

  private static List<EngineFinding> findings(Map<String, @Nullable Object> event) {
    if (!(event.get("findings") instanceof List<?> values)) throw bad("invalid findings");
    var findings = new ArrayList<EngineFinding>();
    for (Object value : values) findings.add(EngineFinding.parse(object(value)));
    return findings;
  }
}
