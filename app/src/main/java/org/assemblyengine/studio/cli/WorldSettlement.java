package org.assemblyengine.studio.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.json.Json;

/// One confirmed settlement, as a local command under the site's ordinary command lease. The
/// pending path and operation shown to the user must still match at launch. A finish event alone
/// cannot clear the workspace's settlement notice.
public final class WorldSettlement {
  private final ProcessRunner runner = new ProcessRunner(ProcessRunner.EVENTS_LIMIT);
  private final WorldInspect inspect = new WorldInspect();
  private volatile boolean cancelled;
  private final Invocation invocation;
  private final WorldInspection.World expected;
  private final WorldInspection.Pending pending;
  private final Path config;
  private final MutationReview.SettlementInputs inputs;

  public WorldSettlement(Engine engine, WorldInspection.World world, Path config)
      throws IOException {
    expected = world;
    this.config = config;
    var operation = world.pending();
    if (operation == null)
      throw new IllegalArgumentException("This world has no pending operation.");
    pending = operation;
    var root = world.format().root();
    if (!config.isAbsolute() || !config.normalize().equals(config) || config.startsWith(root))
      throw new IllegalArgumentException("Choose a servers file outside the world.");
    invocation =
        new Invocation(
                engine.executable(),
                root,
                List.of("--json", "world", "settle", "--servers", config.toString()),
                engine)
            .inWorld(world);
    world.checkCurrent();
    inputs = MutationReview.SettlementInputs.capture(invocation, config, pending.path());
  }

  public Invocation invocation() {
    return invocation;
  }

  public String effect() {
    return "Finish "
        + pending.operation()
        + " at "
        + pending.path()
        + " in world "
        + expected.format().world()
        + ", assembly "
        + expected.format().assembly()
        + ". The engine may contact the recorded server and update world history and ownership.";
  }

  /// A refusal or interruption can leave different work pending. Only a fresh, matching inspection
  /// can update the notice, independently of whether the command reported success.
  public static WorldInspection.Read inspectAgain(Engine engine, WorldInspection.World expected)
      throws IOException {
    var read =
        new Invocation(
            engine.executable(),
            expected.format().root(),
            List.of("world", "inspect", "--json"),
            engine);
    return inspect(read, expected, false);
  }

  private static WorldInspection.Read inspect(
      Invocation invocation, WorldInspection.World expected, boolean requireSettled)
      throws IOException {
    long started = System.nanoTime();
    var world =
        PlanGeneration.inspectWorld(new WorldInspect(), invocation, expected, requireSettled);
    return new WorldInspection.Read(world, started, System.nanoTime());
  }

  public void cancel() {
    cancelled = true;
    inspect.cancel();
    runner.cancel();
  }

  public CommandReport run(Invocation confirmed) {
    if (!invocation.equals(confirmed) || javax.swing.SwingUtilities.isEventDispatchThread())
      return refused("Review this settlement again.");
    ProcessRunner.Result result = null;
    try {
      if (!inputs.matches(invocation, config, pending.path()))
        return refused("Settlement inputs changed. Review the command again.");
      var current = PlanGeneration.inspectWorld(inspect, invocation, expected, false);
      if (!pending.equals(current.pending()) || !inputs.matches(invocation, config, pending.path()))
        return refused("The pending operation changed. Inspect the world again.");
      result = runner.scoped(invocation, current, null);
      var report = CommandSupport.report(result, this::report);
      if (report.observation() instanceof CommandReport.Settled) return report;
      if (result instanceof ProcessRunner.Completed) CommandLog.unverified(invocation);
      return CommandSupport.uncertainWrites(report, "Inspect the world again before retrying.");
    } catch (IOException | SecurityException | IllegalArgumentException failure) {
      CommandLog.failed(invocation, result, failure, cancelled);
      return new CommandReport(CommandSupport.message(failure), "", "");
    }
  }

  /// For a reason in Studio's own words, which the log can take as it is.
  private CommandReport refused(String reason) {
    CommandLog.refused(invocation, reason);
    return new CommandReport(reason, "", "");
  }

  private CommandReport report(String stdout, int exit) {
    try {
      EventFields.requireLines(stdout);
      var lines = stdout.split("\n", -1);
      if (exit != 0 || lines.length != 3) throw EventFields.bad("Settlement did not finish.");
      var start = EventFields.object(Json.parse(lines[0]));
      var finish = EventFields.object(Json.parse(lines[1]));
      EventFields.keys(start, Set.of("event", "command"), Set.of());
      EventFields.keys(finish, Set.of("event"), Set.of());
      if (!"started".equals(start.get("event"))
          || !"world settle".equals(start.get("command"))
          || !"finished".equals(finish.get("event")))
        throw EventFields.bad("Unexpected settlement events.");
      var current = inspect(invocation, expected, true);
      return new CommandReport(
          "World settled.",
          stdout,
          "",
          ProcessRunner.Lifecycle.notLaunched(),
          new CommandReport.Settled(current));
    } catch (IOException | SecurityException | IllegalArgumentException failure) {
      return new CommandReport(
          "Settlement could not be confirmed. " + CommandSupport.message(failure), stdout, "");
    }
  }
}
