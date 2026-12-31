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
import java.util.function.BiFunction;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// What the commands that stream their events share: running one off the event thread and reading
/// its last event, which is a refusal or a failure for each of them.
final class Streamed {
  private Streamed() {}

  /// Runs `invocation`, hands its lines to `listener` as they arrive, and reads the whole stream
  /// with `parse` once the command ends.
  ///
  /// @param parse reads the stdout and the exit status, and throws [IllegalArgumentException] for
  ///   events that are not the contract's
  static <T> EngineOutcome<T> run(
      StreamingRunner runner,
      Invocation invocation,
      StreamingRunner.Listener listener,
      BiFunction<String, Integer, EngineOutcome<T>> parse) {
    return run(runner::run, invocation, listener, parse);
  }

  /// Only the validated fetch adapters may request a fresh world inspection before launch.
  static <T> EngineOutcome<T> fetch(
      StreamingRunner runner,
      Invocation invocation,
      StreamingRunner.Listener listener,
      BiFunction<String, Integer, EngineOutcome<T>> parse) {
    return run(runner::fetch, invocation, listener, parse);
  }

  private static <T> EngineOutcome<T> run(
      BiFunction<Invocation, StreamingRunner.Listener, ProcessRunner.Result> launch,
      Invocation invocation,
      StreamingRunner.Listener listener,
      BiFunction<String, Integer, EngineOutcome<T>> parse) {
    if (SwingUtilities.isEventDispatchThread()) {
      return new EngineOutcome.NotRun<>("A command does not run on the event thread.");
    }
    var pathError = CommandSupport.validatePaths(invocation);
    if (pathError != null) {
      return new EngineOutcome.NotRun<>("Studio can’t run this command: " + pathError);
    }
    var result = launch.apply(invocation, listener);
    if (result.lifecycle().releaseBlocked()) {
      return EngineOutcome.NotRun.terminationUnconfirmed();
    }
    String stdout;
    String stderr;
    int exit;
    switch (result) {
      case ProcessRunner.Completed completed -> {
        stdout = completed.stdout();
        stderr = completed.stderr();
        exit = 0;
      }
      case ProcessRunner.Nonzero nonzero -> {
        stdout = nonzero.stdout();
        stderr = nonzero.stderr();
        exit = nonzero.exitCode();
      }
      case ProcessRunner.StartupFailure failure -> {
        return new EngineOutcome.NotRun<>(
            "The command could not start.", CommandSupport.message(failure.cause()));
      }
      case ProcessRunner.Cancelled cancelled -> {
        return new EngineOutcome.NotRun<>("The command was cancelled.");
      }
      case ProcessRunner.LimitExceeded limit -> {
        return new EngineOutcome.NotRun<>("The command wrote more output than Studio keeps.");
      }
      case ProcessRunner.TooManyProcesses stopped -> {
        return new EngineOutcome.NotRun<>(
            "Studio stopped the command because it started too many processes.");
      }
      default -> {
        return new EngineOutcome.NotRun<>("The command did not finish cleanly.");
      }
    }
    if (CommandSupport.stoppedSilently(exit, stdout)) {
      return new EngineOutcome.Stopped<>(exit, stderr);
    }
    EngineOutcome<T> outcome;
    try {
      outcome = parse.apply(stdout, exit);
    } catch (IllegalArgumentException unreadable) {
      outcome = new EngineOutcome.Invalid<>(CommandSupport.message(unreadable));
    }
    return outcome instanceof EngineOutcome.Invalid<T> invalid
        ? new EngineOutcome.Invalid<>(invalid.reason(), CommandSupport.exitDetails(exit, stderr))
        : outcome;
  }

  /// Splits a stream into its events: a `started` event, whatever comes between, and the last
  /// event.
  ///
  /// @throws IllegalArgumentException when the stream is not LF-terminated lines of JSON objects
  static List<Map<String, @Nullable Object>> events(String stdout) {
    requireLines(stdout);
    var events = new ArrayList<Map<String, @Nullable Object>>();
    for (var line : stdout.split("\n", -1)) {
      if (!line.isEmpty()) events.add(object(Json.parse(line)));
    }
    if (events.size() < 2) throw bad("expected start and terminal event");
    return events;
  }

  /// Reads a `refused` or `failed` event against the exit status the contract gives it.
  ///
  /// @return null when the event is neither
  /// @throws IllegalArgumentException when it is one of them and breaks its shape
  static <T> @Nullable EngineOutcome<T> ended(Map<String, @Nullable Object> terminal, int exit) {
    return switch (string(terminal, "event")) {
      case "refused" -> {
        keys(terminal, Set.of("event", "findings"), Set.of());
        if (exit != 1 || !(terminal.get("findings") instanceof List<?> list) || list.isEmpty()) {
          throw bad("invalid refusal or exit");
        }
        var findings = new ArrayList<EngineFinding>();
        for (Object item : list) findings.add(EngineFinding.parse(object(item)));
        yield new EngineOutcome.Refused<>(findings);
      }
      case "failed" -> {
        keys(terminal, Set.of("event", "fault"), Set.of());
        var fault = object(terminal.get("fault"));
        String kind = string(fault, "kind");
        String field =
            switch (kind) {
              case "engine" -> "invariant";
              case "io" -> "path";
              default -> throw bad("unknown fault");
            };
        keys(fault, Set.of("kind", "message", field), Set.of());
        if (exit != (kind.equals("engine") ? 3 : 4)) throw bad("fault exit mismatch");
        yield new EngineOutcome.Failed<>(kind, string(fault, field), string(fault, "message"));
      }
      default -> null;
    };
  }
}
