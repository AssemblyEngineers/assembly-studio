package org.assemblyengine.studio.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.jspecify.annotations.Nullable;

/// Runs `ae --json solve --stale`, which solves every element that is out of date in the order of
/// their digest reads and saves the results as one review set. It writes only under the job store.
/// Accepting the set is Studio's own step.
public final class StaleSolve {
  // A result names its files, so a large set can be long; the bound only guards a runaway stream.
  private static final int OUTPUT_LIMIT = 64 * 1024 * 1024;
  private volatile boolean cancelled;
  private final StreamingRunner runner = new StreamingRunner(OUTPUT_LIMIT);

  /// The command for a site, compiled against the same world snapshot and block list the design
  /// checks use, so the solve sees the ground the builder sees.
  ///
  /// @param snapshot the selected snapshot's digest, or null for none
  /// @param registry the selected block list's digest, or null for none
  /// @param world the inspected world and assembly, or null for a legacy site
  public static Invocation invocation(
      Path executable,
      Path site,
      @Nullable String snapshot,
      @Nullable String registry,
      WorldInspection.@Nullable World world) {
    var args = new ArrayList<>(List.of("--json", "solve", "--stale"));
    if (world != null) {
      args.add("--assembly");
      args.add(world.format().assembly());
    }
    addInputs(args, snapshot, registry);
    return new Invocation(executable, site, args).inWorld(world);
  }

  /// The command as the builder reads it.
  public static String shown(Invocation invocation) {
    return "ae " + String.join(" ", invocation.arguments());
  }

  /// Stops the run and its worker. The engine offers no orderly cancel of this command from another
  /// process, so this ends it as a forced stop does; [#run] then returns
  /// [StaleSolveEvents.Cancelled]. May come from any thread.
  public void cancel() {
    cancelled = true;
    runner.cancel();
  }

  /// Whether [#cancel] has been called, even when the run had already ended by then.
  public boolean cancelled() {
    return cancelled;
  }

  /// Runs the command off the event thread and reads how it ended.
  public StaleSolveEvents.Outcome run(Invocation invocation) {
    return run(invocation, progress -> {});
  }

  /// As [#run(Invocation)], telling `progress` on the event thread where the run is as each of its
  /// events arrives.
  public StaleSolveEvents.Outcome run(
      Invocation invocation, Consumer<StaleSolveEvents.Progress> progress) {
    if (SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("A solve runs off the event thread.");
    var listener =
        new StreamingRunner.Listener() {
          private StaleSolveEvents.@Nullable Progress now;

          @Override
          public void event(StreamingRunner.Event event) {
            var next = StaleSolveEvents.progress(now, event.fields());
            if (next != null && !next.equals(now)) progress.accept(next);
            now = next;
          }
        };
    var result = runner.staleSolve(invocation, listener);
    return switch (result) {
      case ProcessRunner.Completed done -> ended(done.stdout(), 0, done.stderr());
      case ProcessRunner.Nonzero ended -> ended(ended.stdout(), ended.exitCode(), ended.stderr());
      case ProcessRunner.StartupFailure failure ->
          new StaleSolveEvents.Failed(
              "Studio couldn’t start the engine: " + failure.cause().getMessage());
      case ProcessRunner.Cancelled stopped -> stopped(stopped);
      case ProcessRunner.TooManyProcesses ignored ->
          new StaleSolveEvents.Failed(
              "Studio stopped the engine because it started too many processes.");
      default ->
          new StaleSolveEvents.Invalid(
              "the engine’s output could not be read: "
                  + result.getClass().getSimpleName()
                  + stderr(result));
    };
  }

  /// Only the exact reviewed command can use the scoped launch. In particular, a second selector
  /// must never override the assembly checked against the world.
  static boolean matches(Invocation invocation) {
    var args = invocation.arguments();
    if (args.size() < 3 || !args.subList(0, 3).equals(List.of("--json", "solve", "--stale")))
      return false;
    int next = inputStart(invocation);
    var world = invocation.world();
    if (world != null) {
      if (args.size() < 5
          || !args.get(3).equals("--assembly")
          || !args.get(4).equals(world.format().assembly())) return false;
    }
    for (var flag : List.of("--snapshot", "--registry")) {
      if (next < args.size() && args.get(next).equals(flag)) {
        if (next + 1 >= args.size() || !args.get(next + 1).matches("[0-9a-f]{1,64}")) return false;
        next += 2;
      }
    }
    return next == args.size();
  }

  static int inputStart(Invocation invocation) {
    return invocation.world() == null ? 3 : 5;
  }

  /// Reads a run that ended. One that stopped with an error before it reported anything failed, and
  /// its exit code and standard error say why; output that is not the contract's keeps them too.
  private static StaleSolveEvents.Outcome ended(String stdout, int exit, String stderr) {
    var details = CommandSupport.exitDetails(exit, stderr);
    if (CommandSupport.stoppedSilently(exit, stdout))
      return new StaleSolveEvents.Failed(
          CommandSupport.STOPPED_FACT + (details == null ? "" : "\n" + details));
    var outcome = StaleSolveEvents.parse(stdout, exit);
    return outcome instanceof StaleSolveEvents.Invalid invalid && details != null
        ? new StaleSolveEvents.Invalid(invalid.reason() + "\n" + details)
        : outcome;
  }

  /// A stop can land after the command wrote its last event; then its review set is whole and its
  /// jobs finished, and saying they were left unfinished would be wrong.
  private static StaleSolveEvents.Outcome stopped(ProcessRunner.Cancelled stopped) {
    var stdout = new String(stopped.evidence().stdout(), StandardCharsets.UTF_8);
    if (StaleSolveEvents.parse(stdout, 0) instanceof StaleSolveEvents.ReviewSet set)
      return new StaleSolveEvents.Cancelled(set.jobs(), true);
    return new StaleSolveEvents.Cancelled(StaleSolveEvents.started(stdout), false);
  }

  private static String stderr(ProcessRunner.Result result) {
    var evidence =
        switch (result) {
          case ProcessRunner.IoFailure f -> f.evidence();
          case ProcessRunner.LimitExceeded f -> f.evidence();
          case ProcessRunner.InvalidUtf8 f -> f.evidence();
          case ProcessRunner.DrainTimeout f -> f.evidence();
          default -> null;
        };
    return evidence == null ? "" : " " + new String(evidence.stderr(), StandardCharsets.UTF_8);
  }

  /// Adds the flags for the selected world snapshot and block list, which every solve takes.
  static void addInputs(List<String> args, @Nullable String snapshot, @Nullable String registry) {
    if (snapshot != null) {
      args.add("--snapshot");
      args.add(digest(snapshot));
    }
    if (registry != null) {
      args.add("--registry");
      args.add(digest(registry));
    }
  }

  private static String digest(String value) {
    var digits = value.startsWith("sha256:") ? value.substring(7) : value;
    if (!digits.matches("[0-9a-f]{1,64}"))
      throw new IllegalArgumentException("A digest is 1 to 64 lowercase hexadecimal digits.");
    return digits;
  }
}
