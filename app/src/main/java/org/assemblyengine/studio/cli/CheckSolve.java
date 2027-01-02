package org.assemblyengine.studio.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.serve.GuardedReview;
import org.assemblyengine.studio.serve.JobClient;
import org.jspecify.annotations.Nullable;

/// The Engine's read-only check runs on the acceptance file thread with the site lock held.
public final class CheckSolve {
  private static final String UNAVAILABLE =
      "Studio couldn’t verify these conditions. Use an engine that supports check-solve.";

  private CheckSolve() {}

  public static Invocation invocation(
      Engine engine, Path site, @Nullable String snapshot, @Nullable String registry) {
    var args = new ArrayList<>(List.of("--json", "check-solve"));
    StaleSolve.addInputs(args, snapshot, registry);
    return new Invocation(engine.executable(), site, args, engine);
  }

  /// Keep the selectors the standalone command actually used, including an omitted selection.
  public static @Nullable Invocation forBatch(Invocation solve) {
    var args = solve.arguments();
    if (solve.engine() == null || !StaleSolve.matches(solve)) return null;
    var check = new ArrayList<>(List.of("--json", "check-solve"));
    // check-solve takes the assembly from the guarded results, under the world's site lock.
    check.addAll(args.subList(StaleSolve.inputStart(solve), args.size()));
    return new Invocation(solve.executable(), solve.directory(), check, solve.engine());
  }

  /// A null return means the Engine approved this exact review. Every uncertain outcome refuses.
  public static @Nullable String refusal(
      Invocation invocation, List<JobClient.Result> results, Map<String, ?> open) {
    return refusal(invocation, results, open, null);
  }

  public static @Nullable String refusal(
      Invocation invocation,
      List<JobClient.Result> results,
      Map<String, ?> open,
      @Nullable WorldFormat world) {
    try {
      var expected = GuardedReview.fingerprint(results);
      var request = GuardedReview.request(results, open);
      var process =
          new ProcessRunner(ProcessRunner.EVENTS_LIMIT)
              .runWithInput(invocation, request.getBytes(StandardCharsets.UTF_8), world);
      if (process.lifecycle().releaseBlocked()) return UNAVAILABLE;
      return switch (process) {
        case ProcessRunner.Completed done -> GuardedReview.refusal(done.stdout(), 0, expected);
        case ProcessRunner.Nonzero failed ->
            GuardedReview.refusal(failed.stdout(), failed.exitCode(), expected);
        default -> UNAVAILABLE;
      };
    } catch (IllegalArgumentException | IllegalStateException | NullPointerException bad) {
      return UNAVAILABLE;
    }
  }
}
