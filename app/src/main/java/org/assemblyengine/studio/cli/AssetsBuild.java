package org.assemblyengine.studio.cli;

import static org.assemblyengine.studio.cli.EventFields.bad;
import static org.assemblyengine.studio.cli.EventFields.integer;
import static org.assemblyengine.studio.cli.EventFields.keys;
import static org.assemblyengine.studio.cli.EventFields.string;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Runs `ae assets build`, which merges a game's client jar, a server's mods and any resource packs
/// into the archive the 3D view draws with.
///
/// The command reads only the files it is given and writes only the archive, so it reaches no
/// server and changes no world. Studio shows it before it runs it all the same.
public final class AssetsBuild {
  private final StreamingRunner runner = new StreamingRunner(1024 * 1024);

  /// What a finished build made.
  ///
  /// @param entries how many entries the archive holds
  /// @param path the archive, as the command line gave it
  /// @param sha256 the archive's fingerprint
  public record Built(long entries, String path, String sha256) {}

  /// The command that builds `out` for `game` from `client`, the client jar of that version, with
  /// the jars of `mods`, a folder, when it is given. It runs in `site`.
  public static Invocation invocation(
      Path executable, Path site, String game, Path client, Path out, @Nullable Path mods) {
    var arguments = new ArrayList<>(List.of("--json", "assets", "build"));
    arguments.addAll(List.of("--game", game, "--client", absolute(client, "client jar")));
    if (mods != null) arguments.addAll(List.of("--mods", absolute(mods, "mods folder")));
    arguments.addAll(List.of("--out", absolute(out, "archive")));
    return new Invocation(executable, site, arguments);
  }

  /// The command, run by the engine.
  public static Invocation invocation(
      Engine engine, Path site, String game, Path client, Path out, @Nullable Path mods) {
    var invocation = invocation(engine.executable(), site, game, client, out, mods);
    return invocation.with(engine);
  }

  private static String absolute(Path path, String what) {
    if (path == null || !path.isAbsolute()) {
      throw new IllegalArgumentException("the " + what + " path must be absolute");
    }
    return path.normalize().toString();
  }

  /// Ends the process, which a run on another thread reports as not run.
  public void cancel() {
    runner.cancel();
  }

  /// Runs the command, off the event thread, handing each line to `listener` as it arrives.
  public EngineOutcome<Built> run(Invocation invocation, StreamingRunner.Listener listener) {
    var args = invocation.arguments();
    if (args.size() < 8 || !args.get(1).equals("assets") || !args.get(2).equals("build")) {
      return new EngineOutcome.NotRun<>("This is not the ae assets build command.");
    }
    if (invocation.world() == null)
      return Streamed.run(runner, invocation, listener, AssetsBuild::parse);
    if (!reviewedBuild(invocation))
      return new EngineOutcome.NotRun<>("This is not the reviewed asset build command.");
    return Streamed.fetch(runner, invocation, listener, AssetsBuild::parse);
  }

  private static boolean reviewedBuild(Invocation command) {
    var args = command.arguments();
    var engine = command.engine();
    if (engine == null || (args.size() != 9 && args.size() != 11)) return false;
    try {
      var mods = args.size() == 11 ? Path.of(args.get(8)) : null;
      var expected =
          invocation(
              engine,
              command.directory(),
              args.get(4),
              Path.of(args.get(6)),
              Path.of(args.getLast()),
              mods);
      return command.equals(expected.inWorld(command.world()));
    } catch (IllegalArgumentException invalid) {
      return false;
    }
  }

  /// Reads the whole stream of an `ae assets build` run.
  ///
  /// @throws IllegalArgumentException when the events are not the contract's
  static EngineOutcome<Built> parse(String stdout, int exit) {
    var events = Streamed.events(stdout);
    var start = events.get(0);
    keys(start, Set.of("event", "command", "game", "out"), Set.of());
    if (!"started".equals(start.get("event")) || !"assets build".equals(start.get("command"))) {
      throw bad("start does not match request");
    }
    for (var progress : events.subList(1, events.size() - 1)) {
      keys(progress, Set.of("event", "done", "total"), Set.of());
      if (!"progress".equals(progress.get("event"))) throw bad("expected a progress event");
    }
    var terminal = events.get(events.size() - 1);
    var ended = Streamed.<Built>ended(terminal, exit);
    if (ended != null) return ended;
    if (!"finished".equals(string(terminal, "event")) || exit != 0) throw bad("unknown end");
    keys(terminal, Set.of("event", "entries", "path", "sha256"), Set.of());
    return new EngineOutcome.Done<>(
        new Built(
            integer(terminal, "entries"), string(terminal, "path"), string(terminal, "sha256")));
  }
}
