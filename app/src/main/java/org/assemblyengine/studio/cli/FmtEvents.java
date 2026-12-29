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

/** Validates the pinned Engine JSON stream for formatting. */
public final class FmtEvents {
  private FmtEvents() {}

  public sealed interface Result permits Finished, Refused, EngineFailure, IoFailure, Invalid {}

  public enum Mode {
    CHECK,
    REWRITE
  }

  public record Finished(long files, List<String> rewritten) implements Result {
    public Finished {
      rewritten = List.copyOf(rewritten);
    }
  }

  public record Refused(List<EngineFinding> findings) implements Result {
    public Refused {
      findings = List.copyOf(findings);
    }
  }

  public record EngineFailure(String invariant, String message) implements Result {}

  public record IoFailure(String path, String message) implements Result {}

  public record Invalid(String reason) implements Result {}

  /** Validates complete LF-terminated stdout and the process exit status. */
  public static Result parse(String stdout, int exitCode) {
    return parse(stdout, exitCode, Mode.CHECK);
  }

  public static Result parse(String stdout, int exitCode, Mode mode) {
    try {
      if (mode == null) throw bad("missing formatting mode");
      requireLines(stdout);
      String[] lines = stdout.split("\n", -1);
      if (lines.length < 3) throw bad("missing terminal event");
      Map<String, @Nullable Object> started = object(Json.parse(lines[0]));
      keys(started, Set.of("event", "command", "mode"), Set.of());
      if (!"started".equals(started.get("event"))
          || !"fmt".equals(started.get("command"))
          || !(mode == Mode.CHECK ? "check" : "rewrite").equals(started.get("mode")))
        throw bad("unexpected start");
      Result terminal = null;
      for (int i = 1; i < lines.length - 1; i++) {
        if (terminal != null) throw bad("event after terminal");
        Map<String, @Nullable Object> event = object(Json.parse(lines[i]));
        String kind = string(event, "event");
        switch (kind) {
          case "progress" -> {
            keys(event, Set.of("event", "done", "total"), Set.of());
            integer(event, "done");
            integer(event, "total");
          }
          case "finished" -> {
            keys(event, Set.of("event", "files", "rewritten"), Set.of());
            long files = integer(event, "files");
            if (!(event.get("rewritten") instanceof List<?> rewritten))
              throw bad("invalid rewritten files");
            var paths = new ArrayList<String>();
            for (Object path : rewritten) {
              if (!(path instanceof String text)) throw bad("invalid rewritten path");
              paths.add(text);
            }
            if (mode == Mode.CHECK && !paths.isEmpty()) throw bad("check rewrote files");
            if (exitCode != 0) throw bad("finished exit mismatch");
            terminal = new Finished(files, paths);
          }
          case "refused" -> {
            keys(event, Set.of("event", "findings"), Set.of());
            if (exitCode != 1) throw bad("refused exit mismatch");
            if (!(event.get("findings") instanceof List<?> findings)) throw bad("invalid findings");
            var parsed = new ArrayList<EngineFinding>();
            for (Object value : findings) parsed.add(EngineFinding.parse(object(value)));
            terminal = new Refused(parsed);
          }
          case "failed" -> {
            keys(event, Set.of("event", "fault"), Set.of());
            Map<String, @Nullable Object> fault = object(event.get("fault"));
            String type = string(fault, "kind");

            if (type.equals("engine")) {
              keys(fault, Set.of("kind", "message", "invariant"), Set.of());
              if (exitCode != 3) throw bad("engine fault exit mismatch");
              terminal = new EngineFailure(string(fault, "invariant"), string(fault, "message"));
            } else if (type.equals("io")) {
              keys(fault, Set.of("kind", "message", "path"), Set.of());
              if (exitCode != 4) throw bad("I/O fault exit mismatch");
              terminal = new IoFailure(string(fault, "path"), string(fault, "message"));
            } else throw bad("unknown fault");
          }
          default -> throw bad("unknown event");
        }
      }
      if (terminal == null) throw bad("missing terminal event");
      return terminal;
    } catch (IllegalArgumentException e) {
      return new Invalid(CommandSupport.message(e));
    }
  }
}
