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
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/** Validates the pinned local check command's event stream. */
public final class CheckEvents {
  private CheckEvents() {}

  public sealed interface Result
      permits Landed, Differs, NotChecked, EngineFailure, IoFailure, Invalid {}

  /** How much of the receipt's written-cell scope a landed verdict covers. */
  public enum Coverage {
    FULL,
    PARTIAL,
    NONE
  }

  public record Landed(String planId, @Nullable Long cellsClaimed, @Nullable Long cellsJudged)
      implements Result {
    /**
     * Engine supplies both counts only when a later scoped claim excludes writes. With no counts
     * the whole write scope was covered, including receipts that recorded no writes.
     */
    public Coverage coverage() {
      if (cellsClaimed == null) return Coverage.FULL;
      return Objects.requireNonNull(cellsJudged) == 0 ? Coverage.NONE : Coverage.PARTIAL;
    }
  }

  public record Differs(String planId, String measure, long count) implements Result {
    /// How many cells differ, or empty when the engine counted physical findings instead.
    public OptionalLong cells() {
      return "cells_differing".equals(measure) ? OptionalLong.of(count) : OptionalLong.empty();
    }
  }

  public record NotChecked(List<EngineFinding> findings) implements Result {
    public NotChecked {
      findings = List.copyOf(findings);
    }
  }

  public record EngineFailure(String invariant, String message) implements Result {}

  public record IoFailure(String path, String message) implements Result {}

  public record Invalid(String reason) implements Result {}

  public static Result parse(String stdout, int exit, String receipt, String snapshot) {
    try {
      validateReceipt(receipt);
      String digits = digest(snapshot, true);
      requireLines(stdout);
      String[] lines = stdout.split("\n", -1);
      if (lines.length != 3) throw bad("expected start and terminal event");
      var start = object(Json.parse(lines[0]));
      keys(start, Set.of("event", "command", "receipt_id", "snapshot"), Set.of());
      if (!"started".equals(start.get("event"))
          || !"check".equals(start.get("command"))
          || !receipt.equals(string(start, "receipt_id"))
          || !digits.equals(digest(string(start, "snapshot"), false)))
        throw bad("start does not match request");
      var terminal = object(Json.parse(lines[1]));
      if ("failed".equals(string(terminal, "event"))) return failure(terminal, exit);
      if (!"finished".equals(string(terminal, "event")) || exit != 0)
        throw bad("unexpected terminal or exit mismatch");
      if (!receipt.equals(string(terminal, "receipt_id")))
        throw bad("receipt does not match request");
      return switch (string(terminal, "verdict")) {
        case "landed" -> landed(terminal);
        case "differs" -> differs(terminal);
        case "not_checked" -> {
          keys(terminal, Set.of("event", "receipt_id", "verdict", "findings"), Set.of());
          var findings = findings(terminal, "findings");
          if (findings.isEmpty()) throw bad("not checked requires findings");
          yield new NotChecked(findings);
        }
        default -> throw bad("unknown verdict");
      };
    } catch (IllegalArgumentException e) {
      return new Invalid(CommandSupport.message(e));
    }
  }

  private static Result landed(Map<String, @Nullable Object> terminal) {
    keys(
        terminal,
        Set.of("event", "receipt_id", "verdict", "plan_id", "not_checked"),
        Set.of("cells_claimed", "cells_judged"));
    String plan = plan(terminal);
    if (!findings(terminal, "not_checked").isEmpty()) throw bad("landed has unchecked findings");
    boolean claimed = terminal.containsKey("cells_claimed");
    if (claimed != terminal.containsKey("cells_judged")) throw bad("incomplete claimed counts");
    if (!claimed) return new Landed(plan, null, null);
    long count = integer(terminal, "cells_claimed");
    if (count == 0) throw bad("claimed count must be positive");
    return new Landed(plan, count, integer(terminal, "cells_judged"));
  }

  private static Result differs(Map<String, @Nullable Object> terminal) {
    keys(
        terminal,
        Set.of("event", "receipt_id", "verdict", "plan_id"),
        Set.of("cells_differing", "physical_findings"));
    boolean cells = terminal.containsKey("cells_differing");
    if (cells == terminal.containsKey("physical_findings"))
      throw bad("expected one difference count");
    String measure = cells ? "cells_differing" : "physical_findings";
    long count = integer(terminal, measure);
    if (count == 0) throw bad("difference count must be positive");
    return new Differs(plan(terminal), measure, count);
  }

  private static String plan(Map<String, @Nullable Object> terminal) {
    String value = string(terminal, "plan_id");
    if (!value.matches("p-[0-9a-f]{16}")) throw bad("invalid plan id");
    return value;
  }

  private static Result failure(Map<String, @Nullable Object> terminal, int exit) {
    keys(terminal, Set.of("event", "fault"), Set.of());
    var fault = object(terminal.get("fault"));
    return switch (string(fault, "kind")) {
      case "engine" -> {
        keys(fault, Set.of("kind", "message", "invariant"), Set.of());
        if (exit != 3) throw bad("engine fault exit mismatch");
        yield new EngineFailure(string(fault, "invariant"), string(fault, "message"));
      }
      case "io" -> {
        keys(fault, Set.of("kind", "message", "path"), Set.of());
        if (exit != 4) throw bad("I/O fault exit mismatch");
        yield new IoFailure(string(fault, "path"), string(fault, "message"));
      }
      default -> throw bad("unknown fault");
    };
  }

  private static List<EngineFinding> findings(Map<String, @Nullable Object> event, String key) {
    if (!(event.get(key) instanceof List<?> values)) throw bad("invalid findings");
    var result = new ArrayList<EngineFinding>();
    for (Object value : values) result.add(EngineFinding.parse(object(value)));
    return result;
  }

  static void validateReceipt(String receipt) {
    if (receipt == null || !receipt.matches("r-[0-9]{12}"))
      throw bad("receipt must be r- followed by 12 decimal digits.");
  }

  static String digest(String value, boolean allowPrefix) {
    if (value == null) throw bad("missing snapshot digest");
    String digits = allowPrefix && value.startsWith("sha256:") ? value.substring(7) : value;
    if (!digits.matches("[0-9a-f]{1,64}"))
      throw bad(
          "snapshot must be 1 to 64 lowercase hexadecimal digits, optionally prefixed sha256:.");
    return digits;
  }
}
