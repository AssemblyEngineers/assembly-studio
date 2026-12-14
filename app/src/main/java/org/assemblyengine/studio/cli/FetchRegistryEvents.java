package org.assemblyengine.studio.cli;

import static org.assemblyengine.studio.cli.EventFields.bad;
import static org.assemblyengine.studio.cli.EventFields.keys;
import static org.assemblyengine.studio.cli.EventFields.object;
import static org.assemblyengine.studio.cli.EventFields.requireLines;
import static org.assemblyengine.studio.cli.EventFields.string;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.json.Json;

/** Validates events emitted by the pinned registry fetch implementation. */
public final class FetchRegistryEvents {
  private FetchRegistryEvents() {}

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
    try {
      validateServer(server);
      requireLines(stdout);
      var lines = stdout.split("\n", -1);
      if (lines.length != 3) throw bad("expected start and terminal event");
      var start = object(Json.parse(lines[0]));
      keys(start, Set.of("event", "command", "server"), Set.of());
      if (!"started".equals(start.get("event"))
          || !"fetch registry".equals(start.get("command"))
          || !server.equals(string(start, "server"))) throw bad("start does not match request");
      var terminal = object(Json.parse(lines[1]));
      return switch (string(terminal, "event")) {
        case "finished" -> {
          keys(terminal, Set.of("event", "path"), Set.of());
          String path = string(terminal, "path");
          if (exit != 0 || !path.matches("\\.ae/registry/[0-9a-f]{64}\\.json"))
            throw bad("invalid stored path or exit");
          yield new Stored(path);
        }
        case "refused" -> {
          keys(terminal, Set.of("event", "findings"), Set.of());
          if (exit != 1 || !(terminal.get("findings") instanceof List<?> list) || list.isEmpty())
            throw bad("invalid refusal or exit");
          var findings = new ArrayList<EngineFinding>();
          for (Object item : list) {
            var finding = object(item);
            keys(finding, Set.of("code", "cause", "message"), Set.of("path", "name"));
            findings.add(EngineFinding.parse(finding));
          }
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

  static void validateServer(String name) {
    if (name == null || !name.matches("[a-z][a-z0-9_-]{0,63}")) throw bad("invalid server name");
  }
}
