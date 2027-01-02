package org.assemblyengine.studio.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.jspecify.annotations.Nullable;

/** Runs the requested local plan command through the bounded process adapter. */
public final class PlanGeneration {
  private static final String UNCERTAIN =
      "Local plan files or protections may have been partially changed. Inspect them before retrying.";
  private final ProcessRunner runner = new ProcessRunner(ProcessRunner.EVENTS_LIMIT);

  private final WorldInspection.@Nullable World inspection;
  private final WorldInspect inspect = new WorldInspect();
  private volatile boolean cancelled;

  public PlanGeneration() {
    this(null);
  }

  public PlanGeneration(WorldInspection.@Nullable World inspection) {
    this.inspection = inspection;
  }

  public static Invocation invocation(
      Path executable, Path site, String snapshot, String registry, String stage) {
    return invocation(executable, site, snapshot, registry, stage, null);
  }

  public static Invocation invocation(
      Path executable,
      Path site,
      String snapshot,
      String registry,
      String stage,
      @Nullable WorldFormat world) {
    validateDigest(snapshot);
    validateDigest(registry);
    validateStage(stage);
    var args =
        new ArrayList<>(List.of("--json", "plan", "--snapshot", snapshot, "--registry", registry));
    if (world != null) {
      if (!world.root().equals(site)) throw new IllegalArgumentException("World root mismatch");
      args.add("--assembly");
      args.add(world.assembly());
    }
    if (!stage.isBlank()) {
      args.add("--stage");
      args.add(stage);
    }
    return new Invocation(executable, site, args);
  }

  public void cancel() {
    cancelled = true;
    runner.cancel();
    inspect.cancel();
  }

  public CommandReport run(Invocation invocation) {
    if (SwingUtilities.isEventDispatchThread())
      return invalid("run must not execute on the event dispatch thread.");
    if (invocation == null) return invalid("Choose a command before running.");
    List<String> args = invocation.arguments();
    var world = inspection == null ? null : inspection.format();
    int stage = world == null ? 6 : 8;
    if (!matches(invocation, world, stage))
      return refused(invocation, "arguments must match the fixed plan command.");
    try {
      validateDigest(args.get(3));
      validateDigest(args.get(5));
      if (args.size() == stage + 2) {
        validateStage(args.get(stage + 1));
        if (args.get(stage + 1).isBlank()) throw new IllegalArgumentException("stage is blank");
      }
    } catch (IllegalArgumentException e) {
      CommandLog.refused(invocation, "an argument is not valid.");
      return invalid(e.getMessage());
    }
    String invalid = CommandSupport.validatePaths(invocation);
    if (invalid != null) return refused(invocation, invalid);
    ProcessRunner.Result result;
    try {
      if (inspection == null) {
        NewerWorld.requireOlderForm(invocation.directory());
        result = runner.run(invocation);
      } else {
        result = runner.plan(invocation, inspectWorld(inspect, invocation, inspection, true));
      }
    } catch (IOException | SecurityException | IllegalArgumentException failure) {
      CommandLog.failed(invocation, null, failure, cancelled);
      return invalid(CommandSupport.message(failure));
    }
    return report(result, args.get(3), args.get(5), invocation.directory(), world);
  }

  /// A workspace's last settlement notice may be older than the files on disk. Inspect with the
  /// exact executable and environment of the frozen command before permitting a write.
  static WorldInspection.World inspectWorld(
      WorldInspect inspect,
      Invocation invocation,
      WorldInspection.World expected,
      boolean requireSettled)
      throws IOException {
    var engine = invocation.engine();
    if (engine == null || !engine.equals(Engine.of(invocation.executable())))
      throw new IOException("Choose the Engine for this world again.");
    if (!expected.format().root().equals(invocation.directory()))
      throw new IOException("World root mismatch.");
    expected.checkCurrent();
    var result = inspect.read(engine, invocation.directory());
    if (result instanceof WorldInspection.Invalid invalid)
      throw new IOException(invalid.path() + ": " + invalid.reason());
    if (!(result instanceof WorldInspection.World current) || !expected.sameScope(current))
      throw new IOException("The inspected world or assembly changed. Reopen the world.");
    var pending = current.pending();
    if (requireSettled && pending != null)
      throw new IOException(
          "Finish "
              + pending.operation()
              + " at "
              + pending.path()
              + " with "
              + pending.settlement()
              + " first.");
    return current;
  }

  static boolean matches(Invocation invocation, @Nullable WorldFormat world, int stage) {
    var args = invocation.arguments();
    if (args.size() != stage && args.size() != stage + 2) return false;
    if (!args.get(0).equals("--json")
        || !args.get(1).equals("plan")
        || !args.get(2).equals("--snapshot")
        || !args.get(4).equals("--registry")) return false;
    if (world != null
        && (!world.root().equals(invocation.directory())
            || !args.get(6).equals("--assembly")
            || !args.get(7).equals(world.assembly()))) return false;
    return args.size() == stage || args.get(stage).equals("--stage");
  }

  static CommandReport report(ProcessRunner.Result result, String snapshot, String registry) {
    return report(result, snapshot, registry, null);
  }

  /// @param site the site the plan was made in, whose manifest says whether the plan releases an
  ///   element, or null when it is not to be read
  static CommandReport report(
      ProcessRunner.Result result,
      String snapshot,
      String registry,
      java.nio.file.@Nullable Path site) {
    return report(result, snapshot, registry, site, null);
  }

  private static CommandReport report(
      ProcessRunner.Result result,
      String snapshot,
      String registry,
      @Nullable Path site,
      @Nullable WorldFormat world) {
    var report =
        CommandSupport.report(
            result, (stdout, exit) -> fromEvents(stdout, exit, snapshot, registry, site, world));
    return !result.lifecycle().releaseBlocked()
            && (result instanceof ProcessRunner.Completed
                || result instanceof ProcessRunner.Nonzero)
        ? report
        : CommandSupport.uncertainWrites(report, UNCERTAIN);
  }

  private static CommandReport fromEvents(
      String stdout,
      int exit,
      String snapshot,
      String registry,
      @Nullable Path site,
      @Nullable WorldFormat world) {
    var parsed = PlanEvents.parse(stdout, exit, snapshot, registry, world);
    // Whether an element already in the world is a result or a warning to read depends on whether
    // the plan releases an element, which only its manifest says.
    if (parsed instanceof PlanEvents.Finished finished && site != null)
      parsed =
          finished.released(
              world == null
                  ? PlanInspection.releases(site, finished.planId())
                  : PlanInspection.releases(world, finished.planId()));
    String summary;
    if (parsed instanceof PlanEvents.Finished finished) {
      var text =
          new StringBuilder("Plan ")
              .append(finished.planId())
              .append(" created. ")
              .append(finished.counted());
      CommandSupport.appendFindings(text, finished.findings());
      summary = text.toString();
    } else if (parsed instanceof PlanEvents.Refused refused) {
      var text = new StringBuilder();
      if (refused.needsSolve()) {
        text.append(refused.solveNextStep());
      } else {
        text.append("Planning refused: ").append(refused.findings().size()).append(" findings.");
      }
      CommandSupport.appendFindings(text, refused.findings());
      summary = text.toString();
    } else if (parsed instanceof PlanEvents.EngineFailure failure)
      summary = "Engine error (" + failure.invariant() + "): " + failure.message();
    else if (parsed instanceof PlanEvents.OpeningFailure failure)
      summary = "Could not open the world at " + failure.path() + ": " + failure.reason();
    else if (parsed instanceof PlanEvents.IoFailure failure)
      summary = "File error at " + failure.path() + ": " + failure.message();
    else if (parsed instanceof PlanEvents.Invalid invalid)
      summary = "The engine returned an unreadable result: " + invalid.reason();
    else summary = "Invalid: unsupported planning event result.";
    var report =
        new CommandReport(
            summary + CommandSupport.exitSuffix(OptionalInt.of(exit)),
            stdout,
            "",
            ProcessRunner.Lifecycle.notLaunched(),
            new CommandReport.Plan(parsed));
    return parsed instanceof PlanEvents.Finished
            || parsed instanceof PlanEvents.OpeningFailure
            || parsed instanceof PlanEvents.Refused refused && refused.needsSolve()
        ? report
        : CommandSupport.uncertainWrites(report, UNCERTAIN);
  }

  /// For a reason in Studio's own words, which the log can take as it is.
  private static CommandReport refused(Invocation invocation, String reason) {
    CommandLog.refused(invocation, reason);
    return invalid(reason);
  }

  private static CommandReport invalid(@Nullable String message) {
    return new CommandReport("Invalid: " + message, "", "");
  }

  private static void validateDigest(String value) {
    if (value == null || !value.matches("(?:sha256:)?[0-9a-f]{1,64}"))
      throw new IllegalArgumentException(
          "digest must be 1 to 64 lowercase hexadecimal digits, optionally prefixed sha256:.");
  }

  private static void validateStage(String value) {
    if (value == null
        || (!value.isBlank()
            && (!value.matches("[1-9][0-9]{0,6}") || Long.parseLong(value) > 2000000)))
      throw new IllegalArgumentException(
          "stage must be blank or a canonical decimal from 1 to 2000000.");
  }
}
