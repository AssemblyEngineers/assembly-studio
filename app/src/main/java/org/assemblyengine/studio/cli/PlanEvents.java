package org.assemblyengine.studio.cli;

import static org.assemblyengine.studio.cli.EventFields.bad;
import static org.assemblyengine.studio.cli.EventFields.keys;
import static org.assemblyengine.studio.cli.EventFields.object;
import static org.assemblyengine.studio.cli.EventFields.requireLines;
import static org.assemblyengine.studio.cli.EventFields.string;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/** Validates the pinned Engine JSON stream for plan, without accepting the resulting artifact. */
public final class PlanEvents {
  private PlanEvents() {}

  /// What a plan that releases an element, with another element's cells all in place, does to those
  /// cells: a renamed element's new name owns none of them.
  public static final String RENAMED =
      "This plan releases an element the design no longer has. If that element was renamed, the"
          + " new name owns none of the cells already in place. After Apply, no element owns them.";

  public sealed interface Result
      permits Finished, Refused, EngineFailure, IoFailure, OpeningFailure, Invalid {}

  /// @param releases whether the plan's manifest releases an element the site no longer has, or
  ///   null when it was not read
  public record Finished(
      String planId, String path, List<EngineFinding> findings, @Nullable Boolean releases)
      implements Result {
    public Finished {
      findings = List.copyOf(findings);
    }

    public Finished(String planId, String path, List<EngineFinding> findings) {
      this(planId, path, findings, null);
    }

    /// The same result, with what the plan's manifest says of releases.
    public Finished released(@Nullable Boolean releases) {
      return new Finished(planId, path, findings, releases);
    }

    /// The findings that need a look. An element already in the world is a result, not a problem,
    /// but only in a plan known to release nothing: with a release, as a rename makes, the warning
    /// is the one place that says the new name owns none of the cells in place.
    public List<EngineFinding> problems() {
      return Boolean.FALSE.equals(releases)
          ? findings.stream().filter(finding -> !finding.alreadyInPlace()).toList()
          : findings;
    }

    /// Whether the plan releases an element while an element's cells are all in place, which is
    /// what a rename of a built element does.
    public boolean renamed() {
      return Boolean.TRUE.equals(releases)
          && findings.stream().anyMatch(EngineFinding::alreadyInPlace);
    }

    /// The names for which this run reported only already-in-place findings. An unnamed or
    /// different finding leaves coverage unproven. The manifest must still confirm these names.
    public Set<String> alreadyInPlaceElements() {
      var names = new HashSet<String>();
      for (var finding : findings) {
        if (!finding.alreadyInPlace() || finding.name() == null) return Set.of();
        names.add(finding.name());
      }
      return Set.copyOf(names);
    }

    /// What the plan's findings come to, in a sentence or two: how many need a look, and how many
    /// elements are already in the world, which is a result and not a problem.
    public String counted() {
      int problems = problems().size();
      long inPlace =
          !Boolean.FALSE.equals(releases)
              ? 0
              : findings.stream()
                  .filter(EngineFinding::alreadyInPlace)
                  .map(finding -> finding.name() == null ? finding.message() : finding.name())
                  .distinct()
                  .count();
      var text = new StringBuilder();
      if (problems > 0 || inPlace == 0)
        text.append(
            problems == 0
                ? "No findings."
                : problems == 1 ? "1 finding." : problems + " findings.");
      if (inPlace > 0)
        text.append(text.isEmpty() ? "" : " ")
            .append(inPlace == 1 ? "1 element is" : inPlace + " elements are")
            .append(" already in the world.");
      if (renamed()) text.append(" ").append(RENAMED);
      return text.toString();
    }
  }

  public record Refused(List<EngineFinding> findings, boolean needsSolve) implements Result {
    public Refused {
      findings = List.copyOf(findings);
    }

    public List<String> solveElements() {
      return findings.stream()
          .filter(f ->
              "AE3005".equals(f.code())
                  && ("stale".equals(f.cause()) || "absent".equals(f.cause())))
          .map(EngineFinding::name)
          .filter(java.util.Objects::nonNull)
          .distinct()
          .toList();
    }

    public String solveNextStep() {
      return PlanEvents.solveNextStep(solveElements());
    }
  }

  public static String solveNextStep(List<String> elements) {
    if (elements.isEmpty()) return "Solve the elements that need it first.";
    return "Solve " + names(elements) + " first.";
  }

  /// The next step when a solve is out of date only because its plan is now in the world, so that
  /// it does not read as a failed apply.
  public static String solveAfterBuild(List<String> elements) {
    return "The build is in the world. Solve "
        + names(elements)
        + " once more before the next plan.";
  }

  private static String names(List<String> elements) {
    return elements.size() == 1
        ? elements.getFirst()
        : String.join(", ", elements.subList(0, elements.size() - 1))
            + " and "
            + elements.getLast();
  }

  public record EngineFailure(String invariant, String message) implements Result {}

  /// Opening the world can fail before the Engine emits the start event.
  public record OpeningFailure(String path, String reason) implements Result {}

  public record IoFailure(String path, String message) implements Result {}

  public record Invalid(String reason) implements Result {}

  /** Validates complete LF-terminated stdout, exit status, and the requested digest prefixes. */
  public static Result parse(String stdout, int exitCode, String snapshot, String registry) {
    return parse(stdout, exitCode, snapshot, registry, null);
  }

  public static Result parse(
      String stdout, int exitCode, String snapshot, String registry, @Nullable WorldFormat world) {
    try {
      String expectedSnapshot = digest(snapshot, true);
      String expectedRegistry = digest(registry, true);
      requireLines(stdout);
      String[] lines = stdout.split("\n", -1);
      if (world != null && lines.length == 2)
        return openingFailure(object(Json.parse(lines[0])), exitCode);
      if (lines.length != 3) throw bad("expected start and terminal event");
      Map<String, @Nullable Object> start = object(Json.parse(lines[0]));
      keys(start, Set.of("event", "command", "snapshot", "registry"), Set.of());
      if (!"started".equals(start.get("event")) || !"plan".equals(start.get("command")))
        throw bad("unexpected start");
      if (!digest(string(start, "snapshot"), false).equals(expectedSnapshot)
          || !digest(string(start, "registry"), false).equals(expectedRegistry))
        throw bad("start does not match request");
      Map<String, @Nullable Object> terminal = object(Json.parse(lines[1]));
      return switch (string(terminal, "event")) {
        case "finished" -> {
          keys(terminal, Set.of("event", "plan_id", "path", "findings"), Set.of());
          if (exitCode != 0) throw bad("finished exit mismatch");
          String id = string(terminal, "plan_id");
          String path = string(terminal, "path");
          if (!id.matches("p-[0-9a-f]{16}")
              || !path.equals((world == null ? ".ae/plans/" : ".ae-world/plans/") + id))
            throw bad("invalid plan identity or path");
          yield new Finished(id, path, findings(terminal, false, world));
        }
        case "refused" -> {
          keys(terminal, Set.of("event", "findings"), Set.of("reason"));
          if (exitCode != 1) throw bad("refused exit mismatch");
          boolean needsSolve =
              terminal.containsKey("reason") && "needs_solve".equals(string(terminal, "reason"));
          yield new Refused(findings(terminal, needsSolve, world), needsSolve);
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

  private static OpeningFailure openingFailure(Map<String, @Nullable Object> event, int exit) {
    keys(event, Set.of("event", "fault"), Set.of());
    if (!"failed".equals(event.get("event")) || exit != 1 && exit != 4)
      throw bad("invalid world opening failure");
    var fault = object(event.get("fault"));
    keys(fault, Set.of("kind", "message", "path"), Set.of());
    var path = string(fault, "path");
    var reason = string(fault, "message");
    if (!"io".equals(fault.get("kind")) || path.isBlank() || reason.isBlank())
      throw bad("invalid world opening fault");
    return new OpeningFailure(path, reason);
  }

  private static String digest(String value, boolean allowPrefix) {
    if (value == null) throw bad("missing digest");
    String digits = allowPrefix && value.startsWith("sha256:") ? value.substring(7) : value;
    if (!digits.matches("[0-9a-f]{1,64}")) throw bad("invalid digest");
    return digits;
  }

  private static List<EngineFinding> findings(
      Map<String, @Nullable Object> event, boolean needsSolve, @Nullable WorldFormat world) {
    if (!(event.get("findings") instanceof List<?> values)) throw bad("invalid findings");
    var findings = new ArrayList<EngineFinding>();
    for (Object value : values) {
      var finding = object(value);
      if (needsSolve
          && finding.containsKey("standing")
          && !"pending".equals(finding.remove("standing"))) throw bad("invalid solve standing");
      var parsed = EngineFinding.parse(finding);
      if (world != null
          && parsed.name() != null
          && (parsed.alreadyInPlace() || needsSolve && parsed.code().equals("AE3005"))
          && !parsed.name().matches(world.assembly() + "\\.[a-z][a-z0-9_]*"))
        throw bad("invalid element identity");
      findings.add(parsed);
    }
    return findings;
  }
}
