package org.assemblyengine.studio.cli;

import static org.assemblyengine.studio.cli.EventFields.bad;
import static org.assemblyengine.studio.cli.EventFields.keys;
import static org.assemblyengine.studio.cli.EventFields.object;
import static org.assemblyengine.studio.cli.EventFields.string;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.assemblyengine.studio.artifacts.WorldInspection;

/// Runs `ae info`, which asks a server for the dimensions it has.
///
/// The command reaches a server with one request and writes nothing. Like every command that
/// reaches a server, Studio shows it before it runs it.
public final class ServerInfo {
  private final StreamingRunner runner = new StreamingRunner(1024 * 1024);

  /// What a server reported.
  ///
  /// @param game the game version, such as `1.20.1`
  /// @param mod the sync mod's version
  /// @param protocol the sync protocol's version
  /// @param dimensions the dimensions in the order the server lists them
  public record Info(String game, String mod, String protocol, List<Dimension> dimensions) {
    public Info {
      dimensions = List.copyOf(dimensions);
    }
  }

  /// One dimension of a server.
  ///
  /// @param id the dimension's id, such as `minecraft:overworld`
  /// @param minY the lowest block level
  /// @param height how many block levels it spans
  public record Dimension(String id, int minY, int height) {}

  /// The command for a server. The site's folder is where it runs, and `servers` is the file the
  /// server is read from.
  public static Invocation invocation(Path executable, Path site, Path servers, String server) {
    FetchSnapshotEvents.validateServer(server);
    if (servers == null || !servers.isAbsolute()) {
      throw new IllegalArgumentException("configuration path must be absolute");
    }
    return new Invocation(
        executable,
        site,
        List.of("--json", "info", "--servers", servers.normalize().toString(), "--server", server));
  }

  /// The command, run by the engine.
  public static Invocation invocation(Engine engine, Path site, Path servers, String server) {
    var invocation = invocation(engine.executable(), site, servers, server);
    return invocation.with(engine);
  }

  /// Ends the process, which a run on another thread reports as not run.
  public void cancel() {
    runner.cancel();
  }

  /// Runs the command, off the event thread, handing each line to `listener` as it arrives.
  public EngineOutcome<Info> run(Invocation invocation, StreamingRunner.Listener listener) {
    var args = invocation.arguments();
    if (args.size() != 6 || !args.get(1).equals("info")) {
      return new EngineOutcome.NotRun<>("This is not the ae info command.");
    }
    var server = args.get(5);
    if (invocation.world() == null)
      return Streamed.run(runner, invocation, listener, (out, exit) -> parse(out, exit, server));
    if (!reviewedInfo(invocation))
      return new EngineOutcome.NotRun<>("This is not the reviewed world’s info command.");
    return Streamed.fetch(runner, invocation, listener, (out, exit) -> parse(out, exit, server));
  }

  private static boolean reviewedInfo(Invocation command) {
    var args = command.arguments();
    var engine = command.engine();
    if (engine == null) return false;
    try {
      var expected = invocation(engine, command.directory(), Path.of(args.get(3)), args.get(5));
      return command.equals(expected.inWorld(command.world()));
    } catch (IllegalArgumentException invalid) {
      return false;
    }
  }

  /// Reads the whole stream of an `ae info` run.
  ///
  /// @throws IllegalArgumentException when the events are not the contract's
  static EngineOutcome<Info> parse(String stdout, int exit, String server) {
    var events = Streamed.events(stdout);
    if (events.size() != 2) throw bad("an info run has a start and one end");
    var start = events.get(0);
    keys(start, Set.of("event", "command", "server"), Set.of());
    if (!"started".equals(start.get("event"))
        || !"info".equals(start.get("command"))
        || !server.equals(string(start, "server"))) throw bad("start does not match request");
    var terminal = events.get(1);
    var ended = Streamed.<Info>ended(terminal, exit);
    if (ended != null) return ended;
    if (!"finished".equals(string(terminal, "event")) || exit != 0) throw bad("unknown end");
    keys(terminal, Set.of("event", "dimensions", "game", "mod", "protocol"), Set.of());
    if (!(terminal.get("dimensions") instanceof List<?> listed)) throw bad("dimensions");
    var dimensions = new ArrayList<Dimension>();
    for (Object item : listed) {
      var dimension = object(item);
      keys(dimension, Set.of("height", "id", "min_y"), Set.of());
      if (!(dimension.get("min_y") instanceof Long minY)
          || !(dimension.get("height") instanceof Long height)
          || height < 1
          || Math.abs(minY) > Integer.MAX_VALUE
          || height > Integer.MAX_VALUE) throw bad("dimension numbers");
      var id = string(dimension, "id");
      WorldInspection.checkDimension(id);
      dimensions.add(new Dimension(id, minY.intValue(), height.intValue()));
    }
    return new EngineOutcome.Done<>(
        new Info(
            string(terminal, "game"),
            string(terminal, "mod"),
            string(terminal, "protocol"),
            dimensions));
  }
}
