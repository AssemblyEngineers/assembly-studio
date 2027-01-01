package org.assemblyengine.studio.cli;

import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import org.assemblyengine.studio.diagnostics.TraceOnly;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

/// The one line a command that was refused or did not complete leaves in the log. Arguments name
/// servers, sites and files, and the output can quote them, so the line holds only words from a
/// fixed list.
final class CommandLog {
  private static final Logger LOG = LoggerFactory.getLogger(CommandLog.class);

  /// The commands Studio runs, each with the words that may follow it. A word that is not listed is
  /// an argument as far as the log can tell.
  private static final Map<String, Set<String>> COMMANDS =
      Map.ofEntries(
          Map.entry("apply", Set.of()),
          Map.entry("assets", Set.of("build")),
          Map.entry("check", Set.of()),
          Map.entry("check-solve", Set.of()),
          Map.entry("fetch", Set.of("registry", "snapshot")),
          Map.entry("fmt", Set.of()),
          Map.entry("info", Set.of()),
          Map.entry("plan", Set.of()),
          Map.entry("receipt", Set.of("note")),
          Map.entry("render", Set.of()),
          Map.entry("rollback", Set.of()),
          Map.entry("serve", Set.of()),
          Map.entry("solve", Set.of()),
          Map.entry(
              "world",
              Set.of("convert", "create", "inspect", "recover", "settle", "undo-conversion")));

  private CommandLog() {}

  /// Returns the result it was given, so that a command is logged where its result is decided.
  static ProcessRunner.Result note(Invocation invocation, ProcessRunner.Result result) {
    return note(invocation, result, null);
  }

  /// @param why what to add to the line: a phrase of Studio's own, or the system's reason for not
  ///   starting the process. Nothing that can quote an argument or a file.
  static ProcessRunner.Result note(
      Invocation invocation, ProcessRunner.Result result, @Nullable String why) {
    if (result instanceof ProcessRunner.Completed) return result;
    // Exit code 1 is the ordinary answer of a refusal or of findings.
    var ordinary =
        result instanceof ProcessRunner.Cancelled
            || result instanceof ProcessRunner.Nonzero nonzero && nonzero.exitCode() == 1;
    var exit = exitCode(result);
    var entry = LOG.atLevel(ordinary ? Level.INFO : Level.WARN);
    var cause = cause(result);
    if (cause != null) entry = entry.setCause(TraceOnly.of(cause));
    entry.log(
        "ae {} ended with {}{}{}",
        words(invocation.arguments()),
        result.getClass().getSimpleName(),
        exit.isPresent() ? ", exit code " + exit.getAsInt() : "",
        why == null ? "" : ": " + why);
    return result;
  }

  /// A command Studio turned down before a process could run.
  ///
  /// @param reason a phrase of Studio's own, never an exception's message
  static void refused(Invocation invocation, String reason) {
    refused(invocation.arguments(), reason, null);
  }

  static void refused(
      List<String> arguments, @Nullable String reason, @Nullable Throwable failure) {
    var entry = LOG.atWarn();
    if (failure != null) entry = entry.setCause(TraceOnly.of(failure));
    entry.log(
        "ae {} was refused by Studio{}", words(arguments), reason == null ? "" : ": " + reason);
  }

  /// A command that ended in an exception. A `result` other than completed was logged by the runner
  /// that made it.
  static void failed(
      Invocation invocation,
      ProcessRunner.@Nullable Result result,
      Exception failure,
      boolean cancelled) {
    if (result == null && cancelled)
      LOG.info("ae {} was cancelled before it started", words(invocation.arguments()));
    else if (result == null) refused(invocation.arguments(), null, failure);
    else if (result instanceof ProcessRunner.Completed)
      LOG.warn(
          "ae {} completed, but Studio could not use the result",
          words(invocation.arguments()),
          TraceOnly.of(failure));
  }

  /// A command that completed without leaving what it should have.
  static void unverified(Invocation invocation) {
    LOG.warn(
        "ae {} completed, but Studio could not verify the outcome", words(invocation.arguments()));
  }

  static String words(List<String> arguments) {
    // Options of the program itself, which take no value.
    if (arguments.equals(List.of("--help")) || arguments.equals(List.of("--version")))
      return arguments.getFirst();
    int start = !arguments.isEmpty() && arguments.getFirst().equals("--json") ? 1 : 0;
    var command = start < arguments.size() ? arguments.get(start) : "";
    var followers = COMMANDS.get(command);
    if (followers == null) return "(unrecognized command)";
    if (start + 1 < arguments.size() && followers.contains(arguments.get(start + 1)))
      return command + " " + arguments.get(start + 1);
    return command;
  }

  private static OptionalInt exitCode(ProcessRunner.Result result) {
    return switch (result) {
      case ProcessRunner.Completed completed -> OptionalInt.of(0);
      case ProcessRunner.Nonzero nonzero -> OptionalInt.of(nonzero.exitCode());
      case ProcessRunner.StartupFailure failure -> OptionalInt.empty();
      case ProcessRunner.IoFailure failure -> failure.evidence().exitCode();
      case ProcessRunner.LimitExceeded limit -> limit.evidence().exitCode();
      case ProcessRunner.InvalidUtf8 invalid -> invalid.evidence().exitCode();
      case ProcessRunner.Cancelled cancelled -> cancelled.evidence().exitCode();
      case ProcessRunner.DrainTimeout timeout -> timeout.evidence().exitCode();
      case ProcessRunner.TooManyProcesses many -> many.evidence().exitCode();
    };
  }

  private static @Nullable Throwable cause(ProcessRunner.Result result) {
    return switch (result) {
      case ProcessRunner.StartupFailure failure -> failure.cause();
      case ProcessRunner.IoFailure failure -> failure.cause();
      case ProcessRunner.InvalidUtf8 invalid -> invalid.cause();
      default -> null;
    };
  }
}
