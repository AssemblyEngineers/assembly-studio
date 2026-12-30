package org.assemblyengine.studio.cli;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.OptionalInt;
import org.jspecify.annotations.Nullable;

/** A safe interpretation of local mutation-run evidence, never confirmation of world state. */
public final class MutationOutcome {
  private MutationOutcome() {}

  public enum Status {
    REVIEW_REFUSED,
    STARTUP_FAILURE,
    TERMINATION_UNCONFIRMED,
    REPORTED_SUCCESS,
    REPORTED_REFUSAL,
    REPORTED_FAULT,
    INTERRUPTED,
    LIMITED,
    INVALID_UTF8,
    DRAIN_TIMEOUT,
    IO_FAILURE,
    /// Studio stopped the command because it started too many processes.
    TOO_MANY_PROCESSES,
    UNKNOWN
  }

  public enum Completeness {
    NONE,
    COMPLETE,
    PARTIAL
  }

  /** Events are claims from the process output; they do not independently confirm artifacts. */
  public record Result(
      Status status,
      Completeness completeness,
      String summary,
      MutationEvents.@Nullable Evidence reportedEvents) {
    /// What a settled run keeps of this reading.
    Result kept() {
      return reportedEvents == null
          ? this
          : new Result(status, completeness, summary, reportedEvents.kept());
    }
  }

  /// The reading of a run whose report Studio failed to read: nothing is established.
  static Result unread(MutationRuns.Observation observation) {
    var process = observation.process();
    boolean running =
        observation.unexpectedFailure() || process != null && process.lifecycle().releaseBlocked();
    return result(
        running ? Status.TERMINATION_UNCONFIRMED : Status.UNKNOWN, Completeness.NONE, null);
  }

  public static Result interpret(
      MutationRuns.@Nullable Observation observation,
      MutationReview.Mode mode,
      String inputFullId,
      String server) {
    return interpret(observation, mode, inputFullId, server, "receipts");
  }

  static Result interpret(
      MutationRuns.@Nullable Observation observation,
      MutationReview.Mode mode,
      String inputFullId,
      String server,
      String records) {
    if (observation == null) return result(Status.UNKNOWN, Completeness.NONE, null);
    if (observation.reviewFailure() != null) {
      return result(Status.REVIEW_REFUSED, Completeness.NONE, null);
    }
    if (observation.unexpectedFailure()) {
      return result(Status.TERMINATION_UNCONFIRMED, Completeness.NONE, null);
    }
    if (observation.process() == null) {
      return result(Status.UNKNOWN, Completeness.NONE, null);
    }

    var process = observation.process();
    if (process instanceof ProcessRunner.StartupFailure) {
      return result(Status.STARTUP_FAILURE, Completeness.NONE, null);
    }
    var output = CapturedOutput.from(process);
    if (process.lifecycle().releaseBlocked())
      return result(
          Status.TERMINATION_UNCONFIRMED,
          Completeness.PARTIAL,
          output.parse(mode, inputFullId, server, false, records));
    if (process instanceof ProcessRunner.Completed || process instanceof ProcessRunner.Nonzero)
      return reported(output.parse(mode, inputFullId, server, true, records), mode);
    return result(
        captureFailure(process),
        Completeness.PARTIAL,
        output.parse(mode, inputFullId, server, false, records));
  }

  private static Status captureFailure(ProcessRunner.Result process) {
    return switch (process) {
      case ProcessRunner.InvalidUtf8 ignored -> Status.INVALID_UTF8;
      case ProcessRunner.Cancelled ignored -> Status.INTERRUPTED;
      case ProcessRunner.LimitExceeded ignored -> Status.LIMITED;
      case ProcessRunner.DrainTimeout ignored -> Status.DRAIN_TIMEOUT;
      case ProcessRunner.IoFailure ignored -> Status.IO_FAILURE;
      case ProcessRunner.TooManyProcesses ignored -> Status.TOO_MANY_PROCESSES;
      default -> Status.UNKNOWN;
    };
  }

  private static Result reported(MutationEvents.Evidence events, MutationReview.Mode mode) {
    Status status =
        switch (events.status()) {
          case COMPLETE_SUCCESS -> Status.REPORTED_SUCCESS;
          case REFUSED -> Status.REPORTED_REFUSAL;
          case FAULT -> Status.REPORTED_FAULT;
          case INCOMPLETE -> Status.UNKNOWN;
        };
    var completeness =
        events.status() == MutationEvents.Status.INCOMPLETE
            ? Completeness.PARTIAL
            : Completeness.COMPLETE;
    if (events.onlyEarlierCellsLeft())
      return new Result(status, completeness, EARLIER_CELLS_LEFT, events);
    // The engine's Check refuses a rollback receipt, so a finished rollback must not lead there.
    if (status == Status.REPORTED_SUCCESS && mode != MutationReview.Mode.APPLY)
      return new Result(status, completeness, ROLLBACK_REPORTED, events);
    return result(status, completeness, events);
  }

  private record CapturedOutput(String stdout, OptionalInt exit) {
    static CapturedOutput from(ProcessRunner.Result process) {
      return switch (process) {
        case ProcessRunner.Completed completed ->
            new CapturedOutput(completed.stdout(), OptionalInt.of(0));
        case ProcessRunner.Nonzero nonzero ->
            new CapturedOutput(nonzero.stdout(), OptionalInt.of(nonzero.exitCode()));
        default -> {
          var raw = CommandSupport.evidence(process);
          yield new CapturedOutput(validUtf8Prefix(raw.stdout()), raw.exitCode());
        }
      };
    }

    MutationEvents.Evidence parse(
        MutationReview.Mode mode,
        String inputFullId,
        String server,
        boolean complete,
        String records) {
      return MutationEvents.parse(stdout, exit, mode, inputFullId, server, complete, records);
    }
  }

  private static String validUtf8Prefix(byte[] bytes) {
    var decoder =
        StandardCharsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
    var input = ByteBuffer.wrap(bytes);
    try {
      return decoder.decode(input).toString();
    } catch (CharacterCodingException ignored) {
      var prefix = ByteBuffer.wrap(bytes, 0, input.position());
      try {
        return StandardCharsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(prefix)
            .toString();
      } catch (CharacterCodingException impossible) {
        return "";
      }
    }
  }

  /// Says nothing of this run having changed the world, and does not warn against another one.
  private static final String EARLIER_CELLS_LEFT =
      "The engine reported cells that an earlier change could not put back, and sent nothing after"
          + " settling that change. This report does not prove the world’s current state.";

  /// The process report can establish completion. A comparison needs saved block samples.
  public static final String ROLLBACK_REPORTED =
      "The engine reported that the rollback finished. Verification needs fresh block samples"
          + " from the reviewed reads and a supported engine. It compares the samples with the"
          + " original block states at recorded rollback positions.";

  private static Result result(
      Status status, Completeness completeness, MutationEvents.@Nullable Evidence events) {
    String summary =
        switch (status) {
          case REVIEW_REFUSED -> "Local review refused the run; no process was launched.";
          case TERMINATION_UNCONFIRMED ->
              "Studio couldn’t confirm that the command had stopped when it collected the result. If it is still running, stop it and its child processes before trying again. Its output cannot prove what changed in the world.";
          case STARTUP_FAILURE -> "Process startup did not complete; outcome is unknown.";
          case REPORTED_SUCCESS ->
              "The engine reported completion. This report does not prove the world’s current state. Fetch a world snapshot and check the applied change.";
          case REPORTED_REFUSAL ->
              "The engine reported a refusal. This report cannot prove that nothing changed in the world. Inspect the saved record before trying again.";
          case REPORTED_FAULT ->
              "The engine reported a failure. Some world changes may already have happened. Inspect the saved record before trying again.";
          case INTERRUPTED -> "The process was interrupted; outcome is unknown.";
          case LIMITED -> "Process output exceeded the capture limit; outcome is unknown.";
          case INVALID_UTF8 -> "Process output contained invalid UTF-8; outcome is unknown.";
          case DRAIN_TIMEOUT -> "Process output could not be fully collected; outcome is unknown.";
          case IO_FAILURE -> "Process output could not be fully read; outcome is unknown.";
          case TOO_MANY_PROCESSES ->
              "Studio stopped the command because it started too many processes. Some world changes may already have happened; outcome is unknown.";
          case UNKNOWN ->
              "Studio couldn’t determine the result. Check and stop the command and its child processes before trying again. Its output does not prove what changed in the world.";
        };
    return new Result(status, completeness, summary, events);
  }
}
