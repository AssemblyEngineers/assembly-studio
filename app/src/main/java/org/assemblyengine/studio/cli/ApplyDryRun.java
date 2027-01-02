package org.assemblyengine.studio.cli;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;
import java.util.stream.Collectors;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.MutationArtifactInspection;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.jspecify.annotations.Nullable;

/** Runs only the fixed apply dry-run command; it does not authorize apply. */
public final class ApplyDryRun {
  private final ProcessRunner runner = new ProcessRunner(ProcessRunner.EVENTS_LIMIT);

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

  private final WorldInspect inspect = new WorldInspect();
  private volatile boolean cancelled;

  public void cancel() {
    cancelled = true;
    inspect.cancel();
    runner.cancel();
  }

  public CommandReport run(Invocation invocation) {
    String error = validateInvocation(invocation);
    if (error != null) {
      // Every reason validation gives is in Studio's own words.
      if (invocation != null) CommandLog.refused(invocation, error);
      return invalid(error);
    }
    var args = invocation.arguments();
    var expected = invocation.world();
    if (expected == null) {
      var observation =
          DryRunObservation.before(invocation.directory(), args.get(5), args.get(2), null);
      return CommandSupport.report(runner.run(invocation), observation::report);
    }
    ProcessRunner.Result result = null;
    try {
      var current = PlanGeneration.inspectWorld(inspect, invocation, expected, true);
      var world = current.format();
      var observation =
          DryRunObservation.before(invocation.directory(), args.get(5), args.get(2), world);
      var plan = observation.reviewedPlan();
      var metadata = plan == null ? null : MutationArtifactInspection.plan(world, plan).metadata();
      if (metadata == null
          || metadata.blocking()
          || !metadata.dimension().equals(current.assembly().dimension())
          || Path.of(args.get(7)).normalize().startsWith(world.root()))
        return refused(invocation, "Choose a complete, current plan in this world.");
      var store = ReceiptStoreInspection.inspect(world);
      if (store.acceptedReceipts().isEmpty()
          || store.pendingIndex()
          || !store.reconciliation().isEmpty())
        return refused(invocation, "Check the world history and settle unfinished work first.");
      result = runner.scoped(invocation, current, null);
      return CommandSupport.report(result, observation::report);
    } catch (IOException | SecurityException | IllegalArgumentException failure) {
      CommandLog.failed(invocation, result, failure, cancelled);
      return invalid(CommandSupport.message(failure));
    }
  }

  private static @Nullable String validateInvocation(Invocation invocation) {
    if (SwingUtilities.isEventDispatchThread())
      return "run must not execute on the event dispatch thread.";
    if (invocation == null) return "Choose a command before running.";
    var args = invocation.arguments();
    if (args.size() != 8
        || !args.get(0).equals("--json")
        || !args.get(1).equals("apply")
        || !args.get(3).equals("--dry-run")
        || !args.get(4).equals("--server")
        || !args.get(6).equals("--servers"))
      return "arguments must match the fixed apply dry-run command.";
    try {
      ApplyDryRunEvents.validatePlan(args.get(2));
      ApplyDryRunEvents.validateServer(args.get(5));
      if (!Path.of(args.get(7)).isAbsolute()) return "configuration path must be absolute.";
    } catch (IllegalArgumentException e) {
      return "invalid plan prefix, server name, or configuration path.";
    }
    return CommandSupport.validatePaths(invocation);
  }

  private record DryRunObservation(
      Path site,
      String server,
      String requestedPlan,
      @Nullable String reviewedPlan,
      DryRunScope scope,
      @Nullable WorldFormat world) {
    static DryRunObservation before(
        Path site, String server, String requestedPlan, @Nullable WorldFormat world) {
      String plan = world == null ? resolvePlan(site, requestedPlan) : requestedPlan;
      return new DryRunObservation(
          site, server, requestedPlan, plan, DryRunScope.of(site, plan, server, world), world);
    }

    private static @Nullable String resolvePlan(Path site, String requested) {
      if (requested.length() >= 18) return requested;
      var matches =
          PlanInspection.discover(site).planIds().stream()
              .filter(id -> id.startsWith(requested))
              .limit(2)
              .toList();
      return matches.size() == 1 ? matches.getFirst() : null;
    }

    CommandReport report(String stdout, int exit) {
      var result = ApplyDryRunEvents.parse(stdout, exit, server, requestedPlan);
      var connectionFailure = connectionFailure(result);
      var summary =
          summary(result)
              + warned(result.warnings())
              + CommandSupport.exitSuffix(OptionalInt.of(exit));
      var headline =
          switch (result) {
            case ApplyDryRunEvents.Rehearsed done ->
                DryRunScope.passed(done.cells(), confirmedScope(done));
            case ApplyDryRunEvents.Refused ignored -> "The engine refused the dry run.";
            case ApplyDryRunEvents.Failure failure when connectionFailure != null ->
                connectionMessage(failure, server, connectionFailure);
            case ApplyDryRunEvents.Failure ignored -> "The dry run failed.";
            default -> "Studio couldn’t read the dry run result.";
          };
      return new CommandReport(
          summary,
          stdout,
          "",
          ProcessRunner.Lifecycle.notLaunched(),
          result instanceof ApplyDryRunEvents.Rehearsed done
              ? new CommandReport.DryRun(done.cells())
              : connectionFailure,
          headline + warned(result.warnings()));
    }

    private DryRunScope confirmedScope(ApplyDryRunEvents.Rehearsed done) {
      var after = DryRunScope.of(site, done.planId(), server, world);
      // The stage claim is usable only when the resolved plan and its scope survived the run.
      return done.planId().equals(reviewedPlan) && scope.equals(after)
          ? scope
          : new DryRunScope.Unknown();
    }
  }

  /// The warnings as lines after what the dry run came to, or nothing when there are none.
  private static String warned(List<EngineFinding> warnings) {
    return warnings.stream()
        .map(warning -> "\nEngine warning: " + warning.message())
        .collect(Collectors.joining());
  }

  private static String summary(ApplyDryRunEvents.Result result) {
    return switch (result) {
      case ApplyDryRunEvents.Rehearsed done ->
          "Dry run completed: " + done.planId() + "; plan cells: " + done.cells();
      case ApplyDryRunEvents.Refused refused -> {
        var text =
            new StringBuilder("Dry run refused: ")
                .append(refused.findings().size())
                .append(" findings.");
        CommandSupport.appendFindings(text, refused.findings());
        yield text.toString();
      }
      case ApplyDryRunEvents.Failure failure ->
          "Dry run failed (" + failure.kind() + "): " + failure.message();
      default -> "Invalid dry run event stream.";
    };
  }

  private static String connectionMessage(
      ApplyDryRunEvents.Failure failure, String server, CommandReport.DryRunFailure reason) {
    String step = " during the dry run";
    try {
      if ("/v1/info".equals(URI.create(failure.detail()).getPath()))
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

  private static CommandReport.@Nullable DryRunFailure connectionFailure(
      ApplyDryRunEvents.Result result) {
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

  /// For a reason in Studio's own words, which the log can take as it is.
  private static CommandReport refused(Invocation invocation, String reason) {
    CommandLog.refused(invocation, reason);
    return invalid(reason);
  }

  private static CommandReport invalid(String message) {
    return new CommandReport("Invalid: " + message, "", "");
  }
}
