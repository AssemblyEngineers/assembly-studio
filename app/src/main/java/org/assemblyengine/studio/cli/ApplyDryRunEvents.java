package org.assemblyengine.studio.cli;

import static org.assemblyengine.studio.cli.EventFields.bad;
import static org.assemblyengine.studio.cli.EventFields.integer;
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

/** Validates events emitted by the pinned apply dry run implementation. */
public final class ApplyDryRunEvents {
  private ApplyDryRunEvents() {}

  public sealed interface Result permits Rehearsed, Refused, Failure, Invalid {
    /// What a sandbox's comparison with its live servers warned of, which says nothing about how
    /// the dry run ended.
    default List<EngineFinding> warnings() {
      return List.of();
    }
  }

  public record Rehearsed(String planId, long cells, List<EngineFinding> warnings)
      implements Result {
    public Rehearsed {
      warnings = List.copyOf(warnings);
    }
  }

  public record Refused(List<EngineFinding> findings, List<EngineFinding> warnings)
      implements Result {
    public Refused {
      findings = List.copyOf(findings);
      warnings = List.copyOf(warnings);
    }
  }

  public record Failure(String kind, String detail, String message, List<EngineFinding> warnings)
      implements Result {
    public Failure {
      warnings = List.copyOf(warnings);
    }
  }

  public record Invalid(String reason) implements Result {}

  public static Result parse(String stdout, int exit, String server, String plan) {
    try {
      validateServer(server);
      validatePlan(plan);
      requireLines(stdout);
      var lines = stdout.split("\n", -1);
      // A sandbox can warn between the two, once.
      if (lines.length != 3 && lines.length != 4) throw bad("expected start and terminal event");
      var start = object(Json.parse(lines[0]));
      keys(start, Set.of("event", "command", "server", "plan_id"), Set.of());
      if (!"started".equals(start.get("event"))
          || !"apply".equals(start.get("command"))
          || !server.equals(string(start, "server"))
          || !plan.equals(string(start, "plan_id"))) throw bad("start does not match request");
      List<EngineFinding> warnings = lines.length == 4 ? warnings(lines[1]) : List.of();
      var terminal = object(Json.parse(lines[lines.length - 2]));
      return switch (string(terminal, "event")) {
        case "finished" -> {
          keys(terminal, Set.of("event", "plan_id", "cells"), Set.of());
          String full = string(terminal, "plan_id");
          if (exit != 0 || !full.matches("p-[0-9a-f]{16}") || !full.startsWith(plan))
            throw bad("invalid plan or exit");
          yield new Rehearsed(full, integer(terminal, "cells"), warnings);
        }
        case "refused" -> {
          if (exit != 1) throw bad("invalid refusal or exit");
          yield new Refused(findings(terminal), warnings);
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
          yield new Failure(kind, string(fault, field), string(fault, "message"), warnings);
        }
        default -> throw bad("unknown terminal event");
      };
    } catch (IllegalArgumentException e) {
      return new Invalid("invalid event stream");
    }
  }

  private static List<EngineFinding> warnings(String line) {
    var event = object(Json.parse(line));
    if (!"warned".equals(event.get("event"))) throw bad("expected a warning");
    return findings(event);
  }

  /// The findings of a `refused` or `warned` event, which holds nothing else.
  private static List<EngineFinding> findings(Map<String, @Nullable Object> event) {
    keys(event, Set.of("event", "findings"), Set.of());
    if (!(event.get("findings") instanceof List<?> list) || list.isEmpty())
      throw bad("invalid findings");
    var findings = new ArrayList<EngineFinding>();
    for (Object item : list) findings.add(EngineFinding.parse(object(item)));
    return findings;
  }

  static void validateServer(String name) {
    if (name == null || !name.matches("[a-z][a-z0-9_-]{0,63}")) throw bad("invalid server name");
  }

  static void validatePlan(String plan) {
    if (plan == null || !plan.matches("p-[0-9a-f]{1,16}")) throw bad("invalid plan prefix");
  }
}
