package org.assemblyengine.studio.cli;

import java.util.List;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.jspecify.annotations.Nullable;

/// How an `ae` command that streams its events ended, with what a finished one produced.
///
/// @param <T> what the command's `finished` event holds
public sealed interface EngineOutcome<T> {
  /// The command finished.
  record Done<T>(T value) implements EngineOutcome<T> {}

  /// The Engine refused the command and said why in findings. Nothing was changed.
  record Refused<T>(List<EngineFinding> findings) implements EngineOutcome<T> {
    public Refused {
      findings = List.copyOf(findings);
    }

    /// Whether one of the findings is `code` with `cause`.
    public boolean has(String code, String cause) {
      return findings.stream()
          .anyMatch(finding -> finding.code().equals(code) && finding.cause().equals(cause));
    }
  }

  /// The command failed after it began: a server that could not be reached, a file that could not
  /// be written, or a broken invariant.
  ///
  /// @param kind `io` or `engine`
  /// @param detail the path of an I/O failure or the invariant of an engine fault
  /// @param message the Engine's sentence
  record Failed<T>(String kind, String detail, String message) implements EngineOutcome<T> {}

  /// Studio could not run the command to completion or confirm how it ended.
  record NotRun<T>(String problem, @Nullable String details) implements EngineOutcome<T> {
    public NotRun(String problem) {
      this(problem, null);
    }

    /// The outcome stays unknown even if Studio confirms termination later.
    public static <T> NotRun<T> terminationUnconfirmed() {
      return new NotRun<>("Studio couldn’t confirm the command’s outcome.");
    }
  }

  /// The command stopped with an error before it reported anything: it exited with a status other
  /// than 0 and printed no events, such as an engine launcher that could not start the engine.
  ///
  /// @param exitCode the status it exited with
  /// @param stderr what it wrote on standard error, which says why
  record Stopped<T>(int exitCode, String stderr) implements EngineOutcome<T> {
    /// What Studio says of it, in a sentence.
    public String problem() {
      return CommandSupport.STOPPED;
    }

    /// The exit code and standard error, one under the other.
    public @Nullable String details() {
      return CommandSupport.exitDetails(exitCode, stderr);
    }
  }

  /// The command ran and its events were not the ones the contract gives.
  ///
  /// @param reason what was wrong with the events
  /// @param details the exit code and standard error of the command, or null when there is neither
  record Invalid<T>(String reason, @Nullable String details) implements EngineOutcome<T> {
    public Invalid(String reason) {
      this(reason, null);
    }
  }
}
