package org.assemblyengine.studio.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.OptionalInt;
import java.util.function.BiFunction;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.jspecify.annotations.Nullable;

final class CommandSupport {
  private CommandSupport() {}

  static @Nullable String validatePaths(Invocation invocation) {
    Path executable = invocation.executable();
    if (!executable.isAbsolute()
        || !Files.isRegularFile(executable)
        || !Files.isExecutable(executable)
        || !Files.isReadable(executable))
      return "executable must be an absolute regular executable file.";
    Path directory = invocation.directory();
    if (!directory.isAbsolute() || !Files.isDirectory(directory) || !Files.isReadable(directory))
      return "working directory must be an absolute directory.";
    return null;
  }

  /// What Studio says of a command that stopped with an error before it reported anything. Every
  /// surface that says it has a Details disclosure with the exit code and standard error.
  static final String STOPPED_FACT = CommandReport.Stopped.FACT;

  /// What Studio says of it where Details sit beside the sentence.
  static final String STOPPED = CommandReport.Stopped.HEADLINE;

  /// Whether a command stopped with an error before it reported anything: it exited with a status
  /// other than 0 and printed nothing on standard output. Every command's first event says it
  /// started, so such a command failed before it began, and its standard error says why. It is not
  /// output Studio could not read. Every way Studio runs an engine command asks this before it
  /// reads the events.
  static boolean stoppedSilently(int exit, String stdout) {
    return exit != 0 && (stdout == null || stdout.isBlank());
  }

  /// The exit code and standard error of a command as details show them, one under the other, or
  /// null when there is neither. An exit code of 0 is not shown.
  static @Nullable String exitDetails(int exit, String stderr) {
    var text = new StringBuilder();
    if (exit != 0) text.append("Exit code ").append(exit);
    if (stderr != null && !stderr.isBlank()) {
      if (!text.isEmpty()) text.append('\n');
      text.append(stderr.strip());
    }
    return text.isEmpty() ? null : text.toString();
  }

  static CommandReport withStderr(CommandReport report, String stderr) {
    return new CommandReport(
        report.summary(),
        report.stdout(),
        stderr,
        report.lifecycle(),
        report.observation(),
        report.headline());
  }

  static CommandReport uncertainWrites(CommandReport report, String guidance) {
    // A command that stopped before it started wrote nothing, so there is nothing to inspect.
    if (report.observation() instanceof CommandReport.Stopped) return report;
    return new CommandReport(
        report.summary() + " " + guidance,
        report.stdout(),
        report.stderr(),
        report.lifecycle(),
        report.observation(),
        report.headline());
  }

  /// The process line of a command that ended and left nothing running that Studio saw.
  static final String FINISHED =
      "The command finished. Studio saw none of its processes still running.";

  static CommandReport report(
      ProcessRunner.Result result, BiFunction<String, Integer, CommandReport> events) {
    var lifecycle = result.lifecycle();
    CommandReport report;
    if (lifecycle.releaseBlocked()) {
      var captured =
          result instanceof ProcessRunner.Completed c
              ? new CommandReport("Process output was captured.", c.stdout(), c.stderr())
              : result instanceof ProcessRunner.Nonzero n
                  ? new CommandReport(
                      "Process output was captured"
                          + exitSuffix(OptionalInt.of(n.exitCode()))
                          + ".",
                      n.stdout(),
                      n.stderr())
                  : rawReport(result, events);
      String lost =
          "The command may still be running. Check and stop it and its child processes outside Studio"
              + " before trying again. Its output does not prove what changed in the world.";
      report =
          new CommandReport(
              lost + " " + captured.summary(),
              captured.stdout(),
              captured.stderr(),
              lifecycle,
              null,
              lost);
    } else {
      report = rawReport(result, events);
    }
    // A command Studio saw finish, with nothing it started left running, is told in plain words:
    // the caveats about processes Studio could not see belong only where it lost track of one.
    String state =
        lifecycle.launch() == ProcessRunner.Launch.NOT_LAUNCHED
            ? "No process was launched."
            : !lifecycle.releaseBlocked()
                ? FINISHED
                : (lifecycle.direct() == ProcessRunner.DirectTermination.EXIT_OBSERVED
                        ? "The main process exited. "
                        : "The main process may still be running. ")
                    + switch (lifecycle.descendants()) {
                      case NONE_OBSERVED -> "Studio didn’t find child processes. ";
                      case OBSERVED_EXITED -> "The child processes Studio found have exited. ";
                      case OBSERVED_ALIVE_OR_UNKNOWN -> "Child processes may still be running. ";
                      case NOT_APPLICABLE -> "";
                    }
                    + "Other child processes may still be running outside Studio’s tracking.";
    return new CommandReport(
        report.summary() + "\n" + state,
        report.stdout(),
        report.stderr(),
        lifecycle,
        report.observation(),
        report.headline());
  }

  private static CommandReport rawReport(
      ProcessRunner.Result result, BiFunction<String, Integer, CommandReport> events) {
    String stdout = "";
    String stderr = "";
    if (result instanceof ProcessRunner.Completed completed) {
      stdout = completed.stdout();
      stderr = completed.stderr();
      return withStderr(events.apply(stdout, 0), stderr);
    }
    if (result instanceof ProcessRunner.Nonzero nonzero) {
      stdout = nonzero.stdout();
      stderr = nonzero.stderr();
      if (stoppedSilently(nonzero.exitCode(), stdout)) {
        // No started event, so the command changed nothing and there are no events to read.
        return new CommandReport(
            STOPPED + "\nExit code " + nonzero.exitCode() + ".",
            stdout,
            stderr,
            result.lifecycle(),
            new CommandReport.Stopped(nonzero.exitCode()),
            STOPPED);
      }
      return withStderr(events.apply(stdout, nonzero.exitCode()), stderr);
    }
    if (result instanceof ProcessRunner.StartupFailure failure
        && failure.cause() instanceof NewerWorld.Refused)
      return new CommandReport(
          NewerWorld.TEXT, "", "", result.lifecycle(), null, NewerWorld.TITLE + ".");
    if (result instanceof ProcessRunner.StartupFailure failure)
      return new CommandReport(
          "Startup failure: " + message(failure.cause()) + exitSuffix(OptionalInt.empty()),
          "",
          "",
          result.lifecycle(),
          null,
          "The command could not start.");

    ProcessRunner.Evidence evidence = evidence(result);
    stdout = readable(evidence.stdout());
    stderr = readable(evidence.stderr());
    String summary;
    String headline;
    if (result instanceof ProcessRunner.IoFailure failure) {
      summary = "I/O failure: " + message(failure.cause());
      headline = "Studio couldn’t read the command output.";
    } else if (result instanceof ProcessRunner.LimitExceeded) {
      summary = "Output limit exceeded; captured output is incomplete.";
      headline = "The command produced more output than Studio can keep.";
    } else if (result instanceof ProcessRunner.InvalidUtf8 failure) {
      summary =
          "Invalid UTF-8 output: "
              + message(failure.cause())
              + "; displayed with replacement characters; raw stdout base64="
              + Base64.getEncoder().encodeToString(evidence.stdout())
              + ", raw stderr base64="
              + Base64.getEncoder().encodeToString(evidence.stderr())
              + ".";
      headline = "Studio couldn’t read the command output.";
    } else if (result instanceof ProcessRunner.Cancelled) {
      summary = "Cancelled; captured output may be incomplete.";
      headline = "The command was cancelled.";
    } else if (result instanceof ProcessRunner.DrainTimeout) {
      summary = "Output drain timed out; captured output may be incomplete.";
      headline = "Studio stopped waiting for the command output.";
    } else if (result instanceof ProcessRunner.TooManyProcesses stopped) {
      summary =
          "Studio stopped the command because it started more than "
              + stopped.limit()
              + " processes. Captured output may be incomplete.";
      headline = "Studio stopped the command: it started too many processes.";
    } else {
      summary = "Invalid: unsupported process result.";
      headline = "Studio couldn’t read the command result.";
    }
    // The exit code of a command Studio stopped is the signal Studio sent, not the command's own.
    boolean studioStopped = result instanceof ProcessRunner.TooManyProcesses;
    return new CommandReport(
        studioStopped ? summary : summary + exitSuffix(evidence.exitCode()),
        stdout,
        stderr,
        result.lifecycle(),
        null,
        headline);
  }

  static ProcessRunner.Evidence evidence(ProcessRunner.Result result) {
    if (result instanceof ProcessRunner.IoFailure failure) return failure.evidence();
    if (result instanceof ProcessRunner.LimitExceeded failure) return failure.evidence();
    if (result instanceof ProcessRunner.InvalidUtf8 failure) return failure.evidence();
    if (result instanceof ProcessRunner.Cancelled failure) return failure.evidence();
    if (result instanceof ProcessRunner.DrainTimeout failure) return failure.evidence();
    if (result instanceof ProcessRunner.TooManyProcesses stopped) return stopped.evidence();
    return new ProcessRunner.Evidence(OptionalInt.empty(), new byte[0], new byte[0]);
  }

  static String exitSuffix(OptionalInt exitCode) {
    return exitCode.isPresent() ? " (exit " + exitCode.getAsInt() + ")" : " (exit unknown)";
  }

  static String readable(byte[] bytes) {
    return new String(bytes, StandardCharsets.UTF_8);
  }

  static String message(Throwable cause) {
    return cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
  }

  static String quoted(String value) {
    var out = new StringBuilder("\"");
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      switch (c) {
        case '\\' -> out.append("\\\\");
        case '"' -> out.append("\\\"");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (Character.isISOControl(c)) out.append(String.format("\\u%04x", (int) c));
          else out.append(c);
        }
      }
    }
    return out.append('"').toString();
  }

  static void appendFindings(StringBuilder text, List<EngineFinding> findings) {
    for (var finding : findings) {
      text.append("\n")
          .append(finding.code())
          .append(" (cause: ")
          .append(finding.cause())
          .append("): ")
          .append(finding.message());
      if (finding.path() != null) text.append(" at ").append(finding.path());
      if (finding.line() != null)
        text.append(":").append(finding.line()).append(":").append(finding.column());
      if (finding.name() != null) text.append(" [").append(finding.name()).append("]");
    }
  }
}
