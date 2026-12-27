package org.assemblyengine.studio.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.studio.proposal.SolverAcceptance;
import org.assemblyengine.studio.serve.GuardedReview;
import org.assemblyengine.studio.serve.JobClient;

/// The Engine's read-only check runs on the acceptance file thread with the site lock held.
public final class CheckSolve {
  private static final String UNAVAILABLE =
      "Studio couldn’t verify these conditions. Use an engine that supports check-solve.";

  private CheckSolve() {}

  public static Invocation invocation(Engine engine, Path site, String snapshot, String registry) {
    var args = new ArrayList<>(List.of("--json", "check-solve"));
    StaleSolve.addInputs(args, snapshot, registry);
    return new Invocation(engine.executable(), site, args, engine);
  }

  /// Keep the selectors the standalone command actually used, including an omitted selection.
  public static Invocation forBatch(Invocation solve) {
    var args = solve.arguments();
    if (solve.engine() == null
        || args.size() < 3
        || !args.subList(0, 3).equals(List.of("--json", "solve", "--stale"))) return null;
    var check = new ArrayList<>(List.of("--json", "check-solve"));
    check.addAll(args.subList(3, args.size()));
    return new Invocation(solve.executable(), solve.directory(), check, solve.engine());
  }

  /// A null return means the Engine approved this exact review. Every uncertain outcome refuses.
  public static String refusal(
      Invocation invocation,
      List<JobClient.Result> results,
      Map<String, SolverAcceptance.Buffer> buffers) {
    try {
      var expected = GuardedReview.fingerprint(results);
      var open = new TreeMap<String, Object>();
      buffers.forEach((path, buffer) ->
          open.put(path, Map.of("text", buffer.text(), "version", buffer.version())));
      var request = GuardedReview.request(results, open);
      var process =
          new ProcessRunner(1024 * 1024)
              .runWithInput(invocation, request.getBytes(StandardCharsets.UTF_8));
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
