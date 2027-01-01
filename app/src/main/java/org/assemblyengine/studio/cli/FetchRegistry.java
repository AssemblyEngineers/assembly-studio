package org.assemblyengine.studio.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;
import javax.swing.SwingUtilities;

/** Runs the fixed registry fetch command through the bounded process adapter. */
public final class FetchRegistry {
  private final ProcessRunner runner = new ProcessRunner(1024 * 1024);

  public static Invocation invocation(Path executable, Path site, Path config, String server) {
    FetchRegistryEvents.validateServer(server);
    if (config == null || !config.isAbsolute())
      throw new IllegalArgumentException("configuration path must be absolute");
    return new Invocation(
        executable,
        site,
        List.of(
            "--json",
            "fetch",
            "registry",
            "--servers",
            config.normalize().toString(),
            "--server",
            server));
  }

  public static Invocation invocation(Engine engine, Path site, Path config, String server) {
    var invocation = invocation(engine.executable(), site, config, server);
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
    if (args.size() != 7
        || !args.get(0).equals("--json")
        || !args.get(1).equals("fetch")
        || !args.get(2).equals("registry")
        || !args.get(3).equals("--servers")
        || !args.get(5).equals("--server"))
      return refused(invocation, "arguments must match the fixed fetch registry command.");
    try {
      if (!Path.of(args.get(4)).isAbsolute())
        return refused(invocation, "configuration path must be absolute.");
      FetchRegistryEvents.validateServer(args.get(6));
    } catch (IllegalArgumentException e) {
      return refused(invocation, "invalid configuration path or server name.");
    }
    String pathError = CommandSupport.validatePaths(invocation);
    if (pathError != null) return refused(invocation, pathError);
    var expected = invocation.world();
    ProcessRunner.Result processResult;
    try {
      processResult =
          expected == null
              ? runner.run(invocation)
              : runner.scoped(
                  invocation,
                  PlanGeneration.inspectWorld(new WorldInspect(), invocation, expected, true),
                  null);
    } catch (IOException | SecurityException | IllegalArgumentException failure) {
      CommandLog.failed(invocation, null, failure, false);
      return invalid(CommandSupport.message(failure));
    }
    return CommandSupport.report(
        processResult, (stdout, exit) -> fromEvents(stdout, exit, args.get(6), invocation.store()));
  }

  private static CommandReport fromEvents(String stdout, int exit, String server, String store) {
    var result = FetchRegistryEvents.parse(stdout, exit, server, store);
    String summary;
    if (result instanceof FetchRegistryEvents.Stored stored)
      summary = "Block list saved: " + stored.path();
    else if (result instanceof FetchRegistryEvents.Refused refused) {
      var text =
          new StringBuilder("Block list fetch refused: ")
              .append(refused.findings().size())
              .append(" finding(s).");
      CommandSupport.appendFindings(text, refused.findings());
      summary = text.toString();
    } else if (result instanceof FetchRegistryEvents.Failure failure)
      summary = "Block list fetch failed (" + failure.kind() + "): " + failure.message();
    else summary = "The engine returned an unreadable block list result.";
    return new CommandReport(summary + CommandSupport.exitSuffix(OptionalInt.of(exit)), stdout, "");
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
