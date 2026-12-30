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
import org.assemblyengine.studio.artifacts.RenderInspection.Camera;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/** Validates render events without accepting the resulting artifact. */
public final class RenderEvents {
  private RenderEvents() {}

  public sealed interface Result
      permits Rendered, Unavailable, Refused, EngineFailure, IoFailure, Invalid {}

  public record Rendered(String path) implements Result {}

  public record Unavailable(EngineFinding finding) implements Result {}

  public record Refused(List<EngineFinding> findings) implements Result {
    public Refused {
      findings = List.copyOf(findings);
    }
  }

  public record EngineFailure(String invariant, String message) implements Result {}

  public record IoFailure(String path, String message) implements Result {}

  public record Invalid(String reason) implements Result {}

  public static Result parse(String stdout, int exitCode, String plan, String view, String image) {
    return parse(stdout, exitCode, plan, view, image, null);
  }

  /// Parses a render stream. A moved camera renders into its own slot, so the finished path must
  /// name `<view>.<image>.camera.png`. A null or default camera expects the default image.
  public static Result parse(
      String stdout,
      int exitCode,
      String plan,
      String view,
      String image,
      @Nullable Camera camera) {
    return parse(stdout, exitCode, plan, view, image, camera, ".ae/plans/" + plan + "/renders/");
  }

  static Result parse(
      String stdout,
      int exitCode,
      String plan,
      String view,
      String image,
      @Nullable Camera camera,
      String directory) {
    String slot = camera == null || camera.isDefault() ? "" : ".camera";
    try {
      RenderGeneration.validateRequest(plan, "assets.zip", view, image);
      requireLines(stdout);
      String[] lines = stdout.split("\n", -1);
      if (lines.length != 3) throw bad("expected start and terminal event");
      Map<String, @Nullable Object> start = object(Json.parse(lines[0]));
      keys(start, Set.of("event", "command", "plan_id", "view", "image"), Set.of());
      if (!"started".equals(start.get("event"))
          || !"render".equals(start.get("command"))
          || !plan.equals(string(start, "plan_id"))
          || !view.equals(string(start, "view"))
          || !image.equals(string(start, "image"))) throw bad("start does not match request");
      Map<String, @Nullable Object> terminal = object(Json.parse(lines[1]));
      return switch (string(terminal, "event")) {
        case "finished" -> {
          keys(terminal, Set.of("event", "findings"), Set.of("path"));
          if (exitCode != 0) throw bad("finished exit mismatch");
          var findings = findings(terminal);
          if (terminal.containsKey("path")) {
            String path = string(terminal, "path");
            if (!findings.isEmpty() || !path.equals(directory + view + "." + image + slot + ".png"))
              throw bad("invalid render path or findings");
            yield new Rendered(path);
          }
          if (findings.size() != 1) throw bad("failed view must contain one finding");
          yield new Unavailable(findings.get(0));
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
