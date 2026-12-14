package org.assemblyengine.studio.cli;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.OptionalInt;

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
      MutationEvents.Evidence reportedEvents) {}

  public static Result interpret(
      MutationRuns.Observation observation,
      MutationReview.Mode mode,
      String inputFullId,
      String server) {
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
    if (process.lifecycle().releaseBlocked()) {
      String output;
      OptionalInt exit;
      if (process instanceof ProcessRunner.Completed completed) {
        output = completed.stdout();
        exit = OptionalInt.of(0);
      } else if (process instanceof ProcessRunner.Nonzero nonzero) {
        output = nonzero.stdout();
        exit = OptionalInt.of(nonzero.exitCode());
      } else {
        var raw = CommandSupport.evidence(process);
        output = validUtf8Prefix(raw.stdout());
        exit = raw.exitCode();
      }
      return result(
          Status.TERMINATION_UNCONFIRMED,
          Completeness.PARTIAL,
          parse(output, exit, false, mode, inputFullId, server));
    }
    if (process instanceof ProcessRunner.StartupFailure) {
      return result(Status.STARTUP_FAILURE, Completeness.NONE, null);
    }
    if (process instanceof ProcessRunner.Completed completed) {
      return reported(
          completed.stdout(), OptionalInt.of(0), true, Status.UNKNOWN, mode, inputFullId, server);
    }
    if (process instanceof ProcessRunner.Nonzero nonzero) {
      return reported(
          nonzero.stdout(),
          OptionalInt.of(nonzero.exitCode()),
          true,
          Status.UNKNOWN,
          mode,
          inputFullId,
          server);
    }

    ProcessRunner.Evidence raw;
    Status failureStatus;
    if (process instanceof ProcessRunner.InvalidUtf8 invalid) {
      raw = invalid.evidence();
      failureStatus = Status.INVALID_UTF8;
    } else if (process instanceof ProcessRunner.Cancelled cancelled) {
      raw = cancelled.evidence();
      failureStatus = Status.INTERRUPTED;
    } else if (process instanceof ProcessRunner.LimitExceeded limited) {
      raw = limited.evidence();
      failureStatus = Status.LIMITED;
    } else if (process instanceof ProcessRunner.DrainTimeout timeout) {
      raw = timeout.evidence();
      failureStatus = Status.DRAIN_TIMEOUT;
    } else if (process instanceof ProcessRunner.IoFailure io) {
      raw = io.evidence();
      failureStatus = Status.IO_FAILURE;
    } else {
      return result(Status.UNKNOWN, Completeness.NONE, null);
    }

    String prefix = validUtf8Prefix(raw.stdout());
    MutationEvents.Evidence events =
        parse(prefix, raw.exitCode(), false, mode, inputFullId, server);
    return result(failureStatus, Completeness.PARTIAL, events);
  }

  private static Result reported(
      String stdout,
      OptionalInt exit,
      boolean captureComplete,
      Status fallback,
      MutationReview.Mode mode,
      String inputFullId,
      String server) {
    var events = parse(stdout, exit, captureComplete, mode, inputFullId, server);
    Status status =
        switch (events.status()) {
          case COMPLETE_SUCCESS -> Status.REPORTED_SUCCESS;
          case REFUSED -> Status.REPORTED_REFUSAL;
          case FAULT -> Status.REPORTED_FAULT;
          case INCOMPLETE -> fallback;
        };
    var completeness =
        events.status() == MutationEvents.Status.INCOMPLETE
            ? Completeness.PARTIAL
            : Completeness.COMPLETE;
    // The engine's Check refuses a rollback receipt, so a finished rollback must not lead there.
    if (status == Status.REPORTED_SUCCESS && mode != MutationReview.Mode.APPLY)
      return new Result(status, completeness, ROLLBACK_REPORTED, events);
    return result(status, completeness, events);
  }

  private static MutationEvents.Evidence parse(
      String stdout,
      OptionalInt exit,
      boolean captureComplete,
      MutationReview.Mode mode,
      String inputFullId,
      String server) {
    return MutationEvents.parse(stdout, exit, mode, inputFullId, server, captureComplete);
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

  /// What a finished rollback leads to: Check takes an Apply receipt only, so the restored blocks
  /// are compared through a fetched snapshot.
  public static final String ROLLBACK_REPORTED =
      "The engine reported that the rollback finished. This report does not prove the world's"
          + " current state. Check takes Apply receipts only, so fetch a world snapshot and compare"
          + " it with the snapshot from before the Apply.";

  private static Result result(
      Status status, Completeness completeness, MutationEvents.Evidence events) {
    String summary =
        switch (status) {
          case REVIEW_REFUSED -> "Local review refused the run; no process was launched.";
          case TERMINATION_UNCONFIRMED ->
              "The command may still be running. Check and stop it and its child processes outside Studio before trying again. This site stays blocked in this Studio session. Its output cannot prove what changed in the world.";
          case STARTUP_FAILURE -> "Process startup did not complete; outcome is unknown.";
          case REPORTED_SUCCESS ->
              "The engine reported completion. This report does not prove the world's current state. Fetch a world snapshot and check the receipt.";
          case REPORTED_REFUSAL ->
              "The engine reported a refusal. This report cannot prove that nothing changed in the world. Inspect the receipt before trying again.";
          case REPORTED_FAULT ->
              "The engine reported a failure. Some world changes may already have happened. Inspect the receipt before trying again.";
          case INTERRUPTED -> "The process was interrupted; outcome is unknown.";
          case LIMITED -> "Process output exceeded the capture limit; outcome is unknown.";
          case INVALID_UTF8 -> "Process output contained invalid UTF-8; outcome is unknown.";
          case DRAIN_TIMEOUT -> "Process output could not be fully collected; outcome is unknown.";
          case IO_FAILURE -> "Process output could not be fully read; outcome is unknown.";
          case UNKNOWN ->
              "Studio could not determine the result. Check and stop the command and its child processes before trying again. Its output does not prove what changed in the world.";
        };
    return new Result(status, completeness, summary, events);
  }
}
