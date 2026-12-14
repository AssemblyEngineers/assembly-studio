package org.assemblyengine.studio.cli;

import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;
import javax.swing.SwingUtilities;

/// Runs the fixed snapshot fetch command through the bounded process adapter, handing its events to
/// a listener as they arrive when it is given one.
public final class FetchSnapshot {
  private final StreamingRunner runner = new StreamingRunner(1024 * 1024);

  public static Invocation invocation(
      Path executable,
      Path site,
      Path config,
      String server,
      String dimension,
      int cx,
      int cz,
      int countX,
      int countZ) {
    FetchSnapshotEvents.validateServer(server);
    if (config == null || !config.isAbsolute())
      throw new IllegalArgumentException("configuration path must be absolute");
    return new Invocation(
        executable,
        site,
        List.of(
            "--json",
            "fetch",
            "snapshot",
            "--count-z",
            Integer.toString(countZ),
            "--count-x",
            Integer.toString(countX),
            "--cz",
            Integer.toString(cz),
            "--cx",
            Integer.toString(cx),
            "--dimension",
            dimension,
            "--server",
            server,
            "--servers",
            config.normalize().toString()));
  }

  public static Invocation invocation(
      Engine engine,
      Path site,
      Path config,
      String server,
      String dimension,
      int cx,
      int cz,
      int countX,
      int countZ) {
    var invocation =
        invocation(engine.executable(), site, config, server, dimension, cx, cz, countX, countZ);
    return invocation.with(engine);
  }

  public void cancel() {
    runner.cancel();
  }

  public CommandReport run(Invocation invocation) {
    return run(invocation, null);
  }

  /// Runs the command. The report is the same with or without a listener: it is parsed from the
  /// whole stream once the command ends.
  ///
  /// @param listener told of each event line on the event thread, or null
  public CommandReport run(Invocation invocation, StreamingRunner.Listener listener) {
    if (SwingUtilities.isEventDispatchThread())
      return invalid("run must not execute on the event dispatch thread.");
    if (invocation == null) return invalid("Choose a command before running.");
    var args = invocation.arguments();
    if (args.size() != 17
        || !args.get(0).equals("--json")
        || !args.get(1).equals("fetch")
        || !args.get(2).equals("snapshot")
        || !args.get(3).equals("--count-z")
        || !args.get(5).equals("--count-x")
        || !args.get(7).equals("--cz")
        || !args.get(9).equals("--cx")
        || !args.get(11).equals("--dimension")
        || !args.get(13).equals("--server")
        || !args.get(15).equals("--servers"))
      return invalid("arguments must match the fixed fetch snapshot command.");
    try {
      if (!Path.of(args.get(16)).isAbsolute())
        return invalid("configuration path must be absolute.");
      FetchSnapshotEvents.validateServer(args.get(14));
      for (int i : new int[] {4, 6, 8, 10}) Integer.parseInt(args.get(i));
    } catch (IllegalArgumentException e) {
      return invalid("invalid configuration path, server name, or box integer.");
    }
    String pathError = CommandSupport.validatePaths(invocation);
    if (pathError != null) return invalid(pathError);
    var processResult = runner.run(invocation, listener);
    var report =
        CommandSupport.report(
            processResult,
            (stdout, exit) -> {
              var result = FetchSnapshotEvents.parse(stdout, exit, args.get(14));
              String summary;
              if (result instanceof FetchSnapshotEvents.Stored stored)
                summary = "World snapshot saved: " + stored.path();
              else if (result instanceof FetchSnapshotEvents.Refused refused) {
                var text =
                    new StringBuilder("World snapshot fetch refused: ")
                        .append(refused.findings().size())
                        .append(" finding(s).");
                CommandSupport.appendFindings(text, refused.findings());
                summary = text.toString();
              } else if (result instanceof FetchSnapshotEvents.Failure failure)
                summary =
                    "World snapshot fetch failed (" + failure.kind() + "): " + failure.message();
              else summary = "The engine returned an unreadable world snapshot result.";
              return new CommandReport(
                  summary + CommandSupport.exitSuffix(OptionalInt.of(exit)), stdout, "");
            });
    return report;
  }

  private static CommandReport invalid(String message) {
    return new CommandReport("Invalid: " + message, "", "");
  }
}
