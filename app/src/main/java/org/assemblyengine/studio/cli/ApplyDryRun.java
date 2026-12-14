package org.assemblyengine.studio.cli;

import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;
import javax.swing.SwingUtilities;

/** Runs only the fixed apply dry-run command; it does not authorize apply. */
public final class ApplyDryRun {
  private final ProcessRunner runner = new ProcessRunner(1024 * 1024);

  public static Invocation invocation(
      Path executable, Path site, Path config, String server, String plan) {
    ApplyDryRunEvents.validateServer(server);
    ApplyDryRunEvents.validatePlan(plan);
    if (config == null || !config.isAbsolute())
      throw new IllegalArgumentException("configuration path must be absolute");
    return new Invocation(
        executable,
        site,
        List.of(
            "--json",
            "apply",
            plan,
            "--dry-run",
            "--server",
            server,
            "--servers",
            config.normalize().toString()));
  }

  public static Invocation invocation(
      Engine engine, Path site, Path config, String server, String plan) {
    var invocation = invocation(engine.executable(), site, config, server, plan);
    return invocation.with(engine);
  }

  public void cancel() {
    runner.cancel();
  }

  public CommandReport run(Invocation invocation) {
    if (SwingUtilities.isEventDispatchThread())
      return invalid("run must not execute on the event dispatch thread.");
    if (invocation == null) return invalid("Choose a command before running.");
    var args = invocation.arguments();
    if (args.size() != 8
        || !args.get(0).equals("--json")
        || !args.get(1).equals("apply")
        || !args.get(3).equals("--dry-run")
        || !args.get(4).equals("--server")
        || !args.get(6).equals("--servers"))
      return invalid("arguments must match the fixed apply dry-run command.");
    try {
      ApplyDryRunEvents.validatePlan(args.get(2));
      ApplyDryRunEvents.validateServer(args.get(5));
      if (!Path.of(args.get(7)).isAbsolute())
        return invalid("configuration path must be absolute.");
    } catch (IllegalArgumentException e) {
      return invalid("invalid plan prefix, server name, or configuration path.");
    }
    String pathError = CommandSupport.validatePaths(invocation);
    if (pathError != null) return invalid(pathError);
    String requested = args.get(2);
    String plan = requested;
    if (requested.length() < 18) {
      var matches =
          org.assemblyengine.studio.artifacts.PlanInspection.discover(invocation.directory())
              .planIds()
              .stream()
              .filter(id -> id.startsWith(requested))
              .limit(2)
              .toList();
      plan = matches.size() == 1 ? matches.getFirst() : null;
    }
    final String reviewedPlan = plan;
    var before = DryRunScope.of(invocation.directory(), reviewedPlan, args.get(5));
    var processResult = runner.run(invocation);
    var report =
        CommandSupport.report(
            processResult,
            (stdout, exit) -> {
              var result = ApplyDryRunEvents.parse(stdout, exit, args.get(5), args.get(2));
              var connectionFailure = connectionFailure(result);
              String summary;
              DryRunScope scope = null;
              if (result instanceof ApplyDryRunEvents.Rehearsed done) {
                var after = DryRunScope.of(invocation.directory(), done.planId(), args.get(5));
                scope =
                    done.planId().equals(reviewedPlan) && before.equals(after)
                        ? before
                        : new DryRunScope.Unknown();
                summary = "Dry run completed: " + done.planId() + "; plan cells: " + done.cells();
              } else if (result instanceof ApplyDryRunEvents.Refused refused) {
                var text =
                    new StringBuilder("Dry run refused: ")
                        .append(refused.findings().size())
                        .append(" findings.");
                CommandSupport.appendFindings(text, refused.findings());
                summary = text.toString();
              } else if (result instanceof ApplyDryRunEvents.Failure failure)
                summary = "Dry run failed (" + failure.kind() + "): " + failure.message();
              else summary = "Invalid dry run event stream.";
              return new CommandReport(
                  summary + CommandSupport.exitSuffix(OptionalInt.of(exit)),
                  stdout,
                  "",
                  ProcessRunner.Lifecycle.notLaunched(),
                  result instanceof ApplyDryRunEvents.Rehearsed done
                      ? new CommandReport.DryRun(done.cells())
                      : connectionFailure,
                  switch (result) {
                    case ApplyDryRunEvents.Rehearsed done ->
                        DryRunScope.passed(done.cells(), scope);
                    case ApplyDryRunEvents.Refused ignored -> "The engine refused the dry run.";
                    case ApplyDryRunEvents.Failure failure when connectionFailure != null ->
                        connectionMessage(failure, args.get(5), connectionFailure);
                    case ApplyDryRunEvents.Failure ignored -> "The dry run failed.";
                    default -> "Studio could not read the dry run result.";
                  });
            });
    return report;
  }

  private static String connectionMessage(
      ApplyDryRunEvents.Failure failure, String server, CommandReport.DryRunFailure reason) {
    String step = " during the dry run";
    try {
      if ("/v1/info".equals(java.net.URI.create(failure.detail()).getPath()))
        step = " while getting server information";
    } catch (IllegalArgumentException ignored) {
      // The engine may report a file path instead of a URL.
    }
    return "Couldn’t reach the server "
        + server
        + (reason == CommandReport.DryRunFailure.CONNECTION_TIMEOUT
            ? ": the connection timed out"
            : ": the connection could not be opened")
        + step
        + ". Check that the server is running and its address in your servers file, then retry.";
  }

  private static CommandReport.DryRunFailure connectionFailure(ApplyDryRunEvents.Result result) {
    if (!(result instanceof ApplyDryRunEvents.Failure failure) || !failure.kind().equals("io"))
      return null;
    return switch (failure.message()) {
      case "requesting the server failed: HttpConnectTimeoutException" ->
          CommandReport.DryRunFailure.CONNECTION_TIMEOUT;
      case "requesting the server failed: ConnectException" ->
          CommandReport.DryRunFailure.CONNECTION_FAILED;
      default -> null;
    };
  }

  private static CommandReport invalid(String message) {
    return new CommandReport("Invalid: " + message, "", "");
  }
}
