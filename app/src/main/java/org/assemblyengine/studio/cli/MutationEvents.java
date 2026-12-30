package org.assemblyengine.studio.cli;

import static org.assemblyengine.studio.cli.EventFields.bad;
import static org.assemblyengine.studio.cli.EventFields.integer;
import static org.assemblyengine.studio.cli.EventFields.keys;
import static org.assemblyengine.studio.cli.EventFields.object;
import static org.assemblyengine.studio.cli.EventFields.string;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;
import org.assemblyengine.studio.artifacts.RecordLimits;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.contracts.RollbackLeft;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/** Parses reported mutation events without asserting artifact integrity or world state. */
public final class MutationEvents {
  private MutationEvents() {}

  public enum Status {
    COMPLETE_SUCCESS,
    REFUSED,
    FAULT,
    INCOMPLETE
  }

  /// The most findings of one kind that a settled run keeps.
  static final int KEPT_FINDINGS = 200;

  /// What a rollback reported leaving in place. As parsed it lists every cell, which the saved
  /// records are compared with. A settled run keeps the count for each cause and a few cells of
  /// each, which is all the window reads.
  public record Left(RollbackLeft listed, Map<RollbackLeft.Cause, Long> counts) {
    /// How many cells of each cause a settled run keeps.
    public static final int KEPT = 2;

    public static final Left NONE = new Left(RollbackLeft.NONE, Map.of());

    public Left {
      Objects.requireNonNull(listed);
      counts = Map.copyOf(counts);
    }

    public static Left of(RollbackLeft left) {
      var counts = new EnumMap<RollbackLeft.Cause, Long>(RollbackLeft.Cause.class);
      for (var cell : left.cells()) counts.merge(cell.cause(), 1L, Long::sum);
      return new Left(left, counts);
    }

    /// The cells listed here, which after [#kept] are fewer than [#total].
    public List<RollbackLeft.Cell> cells() {
      return listed.cells();
    }

    public long total() {
      return counts.values().stream().mapToLong(Long::longValue).sum();
    }

    public boolean isEmpty() {
      return counts.isEmpty();
    }

    Left kept() {
      var taken = new EnumMap<RollbackLeft.Cause, Integer>(RollbackLeft.Cause.class);
      var few = new ArrayList<RollbackLeft.Cell>();
      for (var cell : listed.cells()) {
        if (taken.merge(cell.cause(), 1, Integer::sum) <= KEPT) few.add(cell);
        if (few.size() == KEPT * counts.size()) break;
      }
      return new Left(new RollbackLeft(few), counts);
    }
  }

  /// For rollback, `cells` is the size of the reversal request, zero when no request was sent.
  public record Stage(
      long stage,
      String receiptId,
      String path,
      @Nullable String planId,
      @Nullable String rollsBack,
      long cells,
      Left left) {
    public Stage {
      Objects.requireNonNull(left);
    }

    public Stage(
        long stage,
        String receiptId,
        String path,
        @Nullable String planId,
        @Nullable String rollsBack,
        long cells) {
      this(stage, receiptId, path, planId, rollsBack, cells, Left.NONE);
    }
  }

  /// The staged rollback terminal totals the stage request counts. Each stage event owns its left
  /// cells.
  public record Terminal(
      String event,
      @Nullable String receiptId,
      @Nullable String path,
      @Nullable String planId,
      @Nullable String rollsBack,
      @Nullable Long cells,
      List<EngineFinding> findings,
      @Nullable String faultKind,
      @Nullable String faultDetail,
      @Nullable String faultMessage,
      Left left) {
    public Terminal {
      findings = List.copyOf(findings);
      Objects.requireNonNull(left);
    }

    public Terminal(
        String event,
        @Nullable String receiptId,
        @Nullable String path,
        @Nullable String planId,
        @Nullable String rollsBack,
        @Nullable Long cells,
        List<EngineFinding> findings,
        @Nullable String faultKind,
        @Nullable String faultDetail,
        @Nullable String faultMessage) {
      this(
          event,
          receiptId,
          path,
          planId,
          rollsBack,
          cells,
          findings,
          faultKind,
          faultDetail,
          faultMessage,
          Left.NONE);
    }
  }

  /// @param warnings what the engine warned of on the way, which says nothing about how the command
  ///   ended
  /// @param omittedFindings how many warnings and findings a settled run didn't keep
  public record Evidence(
      Status status,
      List<EngineFinding> warnings,
      List<Stage> reportedStages,
      @Nullable Terminal reportedTerminal,
      String reason,
      int omittedFindings,
      String blockers) {
    public Evidence(
        Status status,
        List<EngineFinding> warnings,
        List<Stage> reportedStages,
        @Nullable Terminal reportedTerminal,
        String reason,
        int omittedFindings) {
      this(status, warnings, reportedStages, reportedTerminal, reason, omittedFindings, "");
    }

    public Evidence {
      warnings = List.copyOf(warnings);
      reportedStages = List.copyOf(reportedStages);
    }

    /// The part a settled run keeps: every stage, with a count and a few of the cells it left, and
    /// the first findings.
    Evidence kept() {
      var stages =
          reportedStages.stream()
              .map(s ->
                  new Stage(
                      s.stage(),
                      s.receiptId(),
                      s.path(),
                      s.planId(),
                      s.rollsBack(),
                      s.cells(),
                      s.left().kept()))
              .toList();
      var warned = keptFindings(warnings);
      int omitted = omittedFindings + warnings.size() - warned.size();
      var last = reportedTerminal;
      if (last != null) {
        var findings = keptFindings(last.findings());
        omitted += last.findings().size() - findings.size();
        last =
            new Terminal(
                last.event(),
                last.receiptId(),
                last.path(),
                last.planId(),
                last.rollsBack(),
                last.cells(),
                findings,
                last.faultKind(),
                last.faultDetail(),
                last.faultMessage(),
                last.left().kept());
      }
      return new Evidence(status, warned, stages, last, reason, omitted, blockers);
    }

    /// The first findings. If any of the rest is about something other than cells that could not be
    /// put back, one of those stays, so that [#onlyEarlierCellsLeft] answers as it did.
    private static List<EngineFinding> keptFindings(List<EngineFinding> findings) {
      if (findings.size() <= KEPT_FINDINGS) return findings;
      var kept = new ArrayList<>(findings.subList(0, KEPT_FINDINGS));
      if (kept.stream().allMatch(EngineFinding::notPutBack))
        findings.stream()
            .filter(finding -> !finding.notPutBack())
            .findFirst()
            .ifPresent(other -> kept.set(KEPT_FINDINGS - 1, other));
      return kept;
    }

    /// Whether the command was refused only for cells that an earlier change left behind. The
    /// engine says so alone when it settles a change that was cut off, then sends nothing more and
    /// goes on at the next run. A transaction of this command that fails is reported with its own
    /// finding first.
    public boolean onlyEarlierCellsLeft() {
      return status == Status.REFUSED
          && reportedStages.isEmpty()
          // Only a terminal line reports a refusal.
          && Objects.requireNonNull(reportedTerminal).findings().stream()
              .allMatch(EngineFinding::notPutBack);
    }
  }

  public static Evidence parse(
      String stdout,
      OptionalInt exit,
      MutationReview.Mode mode,
      String inputFullId,
      String server,
      boolean captureComplete) {
    return parse(stdout, exit, mode, inputFullId, server, captureComplete, "receipts");
  }

  static Evidence parse(
      String stdout,
      OptionalInt exit,
      MutationReview.Mode mode,
      String inputFullId,
      String server,
      boolean captureComplete,
      String records) {
    var stream = new Report(mode, inputFullId, records);
    try {
      if (mode == null
          || exit == null
          || server == null
          || !server.matches("[a-z][a-z0-9_-]{0,63}")) throw bad("invalid request");
      if (stdout == null) throw bad("stream unavailable");
      if (stdout.length() > MAX_CAPTURE) {
        stdout = stdout.substring(0, MAX_CAPTURE);
        captureComplete = false;
      }
      stream.read(stdout, server);
      if (!captureComplete || exit.isEmpty()) throw bad("incomplete capture");
      return stream.complete(exit.getAsInt());
    } catch (IllegalArgumentException invalid) {
      return stream.incomplete();
    }
  }

  private static final int MAX_CAPTURE = RecordLimits.DEFAULT.outputBytes();

  /// A malformed suffix makes the outcome unknown. Keep the validated prefix so recovery can still
  /// show the receipts the process reported before it stopped.
  private static final class Report {
    private final MutationReview.Mode mode;
    private final String inputFullId;
    private final boolean apply;
    private final List<Stage> stages = new ArrayList<>();
    private final Set<String> receipts = new HashSet<>();
    private final Set<String> originals = new HashSet<>();
    private final List<EngineFinding> warnings = new ArrayList<>();

    /// Whether a warning has come that no finished stage followed yet.
    private boolean warnedSinceStage;

    private long sum;
    private long previous;
    private @Nullable Terminal terminal;

    private final String records;
    private String blockers = "";

    Report(MutationReview.Mode mode, String inputFullId, String records) {
      this.records = records;
      this.mode = mode;
      this.inputFullId = inputFullId;
      apply = mode == MutationReview.Mode.APPLY;
      previous = apply ? -1 : Long.MAX_VALUE;
    }

    private String path(Map<String, @Nullable Object> event, String receipt) {
      String value = string(event, "path");
      if (!value.equals(records + "/" + receipt)) throw bad("invalid receipt path");
      return value;
    }

    void read(String stdout, String server) {
      if (inputFullId == null || !inputFullId.matches(apply ? "p-[0-9a-f]{16}" : "r-[0-9]{12}"))
        throw bad("invalid input identity");
      // Leave any excess as one unterminated line, preserving the valid stages before it.
      // The most stages come with a warning each, a start, a terminal line and what follows its
      // newline. The warnings of a live rollback's retries share that room.
      String[] lines = stdout.split("\n", 2 * MutationRecovery.MAX_STAGES + 3);
      if (lines.length < 2) throw bad("invalid stream length");
      if (!apply && !records.equals("receipts") && lines.length == 2 && lines[1].isEmpty()) {
        var failure = failed(object(Json.parse(lines[0])));
        if (!"io".equals(failure.faultKind())) throw bad("invalid world opening fault");
        terminal = failure;
        return;
      }
      start(object(Json.parse(lines[0])), server);
      for (int i = 1; i < lines.length - 1; i++) {
        if (lines[i].isEmpty()) throw bad("empty line");
        if (terminal != null) throw bad("event after terminal");
        accept(object(Json.parse(lines[i])), i == 1);
      }
      if (!lines[lines.length - 1].isEmpty()) throw bad("truncated line");
    }

    private void start(Map<String, @Nullable Object> start, String server) {
      String idKey = apply ? "plan_id" : "receipt_id";
      keys(start, Set.of("event", "command", "server", idKey), Set.of());
      if (!"started".equals(string(start, "event"))
          || !(apply ? "apply" : "rollback").equals(string(start, "command"))
          || !server.equals(string(start, "server"))
          || !inputFullId.equals(string(start, idKey))) throw bad("start mismatch");
    }

    private void accept(Map<String, @Nullable Object> event, boolean afterStart) {
      switch (string(event, "event")) {
        case "warned" -> warned(event, afterStart);
        case "stage_finished" -> stageFinished(event);
        case "finished" -> terminal = finished(event);
        case "refused" -> {
          if (!apply && !records.equals("receipts") && event.containsKey("blockers")) {
            blockers = RollbackBlockers.read(event);
            event =
                Map.of(
                    "event", "refused", "findings", Objects.requireNonNull(event.get("findings")));
          }
          terminal = refused(event);
        }
        case "failed" -> terminal = failed(event);
        default -> throw bad("unexpected event");
      }
    }

    /// An apply warns once, directly after it starts. A rollback warns when it has to expect
    /// exactly what it read, before the outcome of each stage that does, and a live rollback warns
    /// again each time it sends a retry. The stream doesn't bound the retries.
    private void warned(Map<String, @Nullable Object> event, boolean afterStart) {
      if (apply && !afterStart) throw bad("unexpected warning");
      warnings.addAll(findings(event));
      warnedSinceStage = true;
    }

    /// Apply reports increasing stage numbers. Staged rollback unwinds them in reverse.
    private void stageFinished(Map<String, @Nullable Object> event) {
      if (mode == MutationReview.Mode.ROLLBACK) throw bad("unexpected stage");
      if (stages.size() == MutationRecovery.MAX_STAGES) throw bad("too many stages");
      Stage stage = readStage(event);
      boolean ordered = apply ? stage.stage() > previous : stage.stage() < previous;
      if (!ordered) throw bad("stage order");
      if (!receipts.add(stage.receiptId()) || (!apply && !originals.add(stage.rollsBack())))
        throw bad("duplicate receipt");
      try {
        sum = Math.addExact(sum, stage.cells());
      } catch (ArithmeticException e) {
        throw bad("cell sum overflow");
      }
      stages.add(stage);
      previous = stage.stage();
      warnedSinceStage = false;
    }

    private Stage readStage(Map<String, @Nullable Object> event) {
      keys(
          event,
          apply
              ? Set.of("event", "stage", "receipt_id", "path", "plan_id", "cells")
              : Set.of("event", "stage", "receipt_id", "path", "rolls_back", "cells"),
          apply ? Set.of() : Set.of("left"));
      long stage = integer(event, "stage");
      if (stage > Integer.MAX_VALUE) throw bad("stage out of range");
      String receipt = receipt(event, "receipt_id");
      String path = path(event, receipt);
      String plan = apply ? string(event, "plan_id") : null;
      String original = apply ? null : receipt(event, "rolls_back");
      if (apply && !inputFullId.equals(plan)) throw bad("stage plan mismatch");
      long cells = integer(event, "cells");
      var left = Left.of(RollbackLeft.fromJson(event));
      return new Stage(stage, receipt, path, plan, original, cells, left);
    }

    private Terminal finished(Map<String, @Nullable Object> event) {
      long cells = integer(event, "cells");
      return switch (mode) {
        case APPLY -> applied(event, cells);
        case ROLLBACK -> rolledBack(event, cells);
        case ROLLBACK_STAGED -> stagesRolledBack(event, cells);
      };
    }

    private Terminal applied(Map<String, @Nullable Object> event, long cells) {
      String plan = string(event, "plan_id");
      if (!inputFullId.equals(plan)) throw bad("terminal plan mismatch");
      if (event.containsKey("receipt_id")) {
        keys(event, Set.of("event", "plan_id", "receipt_id", "path", "cells"), Set.of());
        if (!stages.isEmpty()) throw bad("individual terminal after stages");
        String id = receipt(event, "receipt_id");
        return new Terminal(
            "finished", id, path(event, id), plan, null, cells, List.of(), null, null, null);
      }
      keys(event, Set.of("event", "plan_id", "cells"), Set.of());
      if (sum != cells) throw bad("stage sum mismatch");
      return new Terminal("finished", null, null, plan, null, cells, List.of(), null, null, null);
    }

    private Terminal rolledBack(Map<String, @Nullable Object> event, long cells) {
      keys(event, Set.of("event", "receipt_id", "rolls_back", "path", "cells"), Set.of("left"));
      String id = receipt(event, "receipt_id");
      if (!inputFullId.equals(receipt(event, "rolls_back")))
        throw bad("rollback identity mismatch");
      return new Terminal(
          "finished",
          id,
          path(event, id),
          null,
          inputFullId,
          cells,
          List.of(),
          null,
          null,
          null,
          Left.of(RollbackLeft.fromJson(event)));
    }

    private Terminal stagesRolledBack(Map<String, @Nullable Object> event, long cells) {
      keys(event, Set.of("event", "rolls_back", "cells"), Set.of());
      // A stage that warned and went well is reported before the run's end.
      if (warnedSinceStage) throw bad("warning without its stage");
      if (!inputFullId.equals(receipt(event, "rolls_back")) || sum != cells)
        throw bad("rollback aggregate mismatch");
      return new Terminal(
          "finished", null, null, null, inputFullId, cells, List.of(), null, null, null);
    }

    Evidence complete(int exit) {
      if (terminal == null) throw bad("missing terminal");
      return switch (terminal.event()) {
        case "finished" -> verifiedExit(exit, 0, Status.COMPLETE_SUCCESS);
        case "refused" -> verifiedExit(exit, 1, Status.REFUSED);
        case "failed" ->
            verifiedExit(exit, "engine".equals(terminal.faultKind()) ? 3 : 4, Status.FAULT);
        default -> throw bad("unexpected terminal");
      };
    }

    private Evidence verifiedExit(int exit, int expected, Status status) {
      if (exit != expected) throw bad("exit mismatch");
      return new Evidence(
          status,
          warnings,
          stages,
          terminal,
          "These events describe what the engine reported, not the world’s current state.",
          0,
          blockers);
    }

    Evidence incomplete() {
      return new Evidence(
          Status.INCOMPLETE,
          warnings,
          stages,
          terminal,
          "Incomplete or invalid reported event stream; outcome is unknown.",
          0);
    }
  }

  private static Terminal refused(Map<String, @Nullable Object> event) {
    return new Terminal("refused", null, null, null, null, null, findings(event), null, null, null);
  }

  /// The findings of a `refused` or `warned` event, which holds nothing else.
  private static List<EngineFinding> findings(Map<String, @Nullable Object> event) {
    keys(event, Set.of("event", "findings"), Set.of());
    if (!(event.get("findings") instanceof List<?> findings) || findings.isEmpty())
      throw bad("invalid findings");
    var parsed = new ArrayList<EngineFinding>();
    for (Object finding : findings) parsed.add(EngineFinding.parse(object(finding)));
    return parsed;
  }

  private static Terminal failed(Map<String, @Nullable Object> event) {
    keys(event, Set.of("event", "fault"), Set.of());
    var fault = object(event.get("fault"));
    String faultKind = string(fault, "kind");
    String detail =
        switch (faultKind) {
          case "engine" -> "invariant";
          case "io" -> "path";
          default -> throw bad("unknown fault");
        };
    keys(fault, Set.of("kind", "message", detail), Set.of());
    return new Terminal(
        "failed",
        null,
        null,
        null,
        null,
        null,
        List.of(),
        faultKind,
        string(fault, detail),
        string(fault, "message"));
  }

  private static String receipt(Map<String, @Nullable Object> event, String key) {
    String id = string(event, key);
    if (!id.matches("r-[0-9]{12}")) throw bad("invalid receipt");
    return id;
  }
}
