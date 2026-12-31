package org.assemblyengine.studio.cli;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/// Runs the fetches a new world starts with: `ae fetch snapshot --region`, which stores the tiles
/// of a region and the manifest that lists them, and `ae fetch registry`.
///
/// Both read from the server and store the result locally. Each streams its events to a listener
/// while it runs, and Studio shows each before it runs.
public final class FetchTiles {
  private static final Pattern REGION = Pattern.compile("-?[0-9]+,-?[0-9]+,[0-9]+,[0-9]+");
  private static final Pattern STORED =
      Pattern.compile("\\.ae(?:-world)?/(?:snapshots|manifests|registry)/([0-9a-f]{64})\\.json");

  private final StreamingRunner runner;

  public FetchTiles() {
    // A tiled fetch reports each of up to 4,096 tiles, so the bound is larger than a single run's.
    this(new StreamingRunner(8 * 1024 * 1024));
  }

  FetchTiles(StreamingRunner runner) {
    this.runner = Objects.requireNonNull(runner);
  }

  /// The fetch of `regions`, each as `cx,cz,count-x,count-z`, in `dimension`. It runs in `site`,
  /// and the server is read from `servers`.
  public static Invocation snapshot(
      Path executable,
      Path site,
      Path servers,
      String server,
      String dimension,
      List<String> regions) {
    FetchSnapshotEvents.validateServer(server);
    if (servers == null || !servers.isAbsolute()) {
      throw new IllegalArgumentException("configuration path must be absolute");
    }
    if (regions.isEmpty() || !regions.stream().allMatch(r -> REGION.matcher(r).matches())) {
      throw new IllegalArgumentException("a region is four whole numbers");
    }
    var arguments =
        new ArrayList<>(
            List.of(
                "--json",
                "fetch",
                "snapshot",
                "--servers",
                servers.normalize().toString(),
                "--server",
                server,
                "--dimension",
                dimension));
    for (var region : regions) arguments.addAll(List.of("--region", region));
    return new Invocation(executable, site, arguments);
  }

  /// The fetch, run by the engine.
  public static Invocation snapshot(
      Engine engine,
      Path site,
      Path servers,
      String server,
      String dimension,
      List<String> regions) {
    var invocation = snapshot(engine.executable(), site, servers, server, dimension, regions);
    return invocation.with(engine);
  }

  /// Ends the process, which a run on another thread reports as not run.
  public void cancel() {
    runner.cancel();
  }

  /// Runs a fetch built by [#snapshot], off the event thread. A finished run's value is the path of
  /// the manifest, relative to the site.
  public EngineOutcome<String> runSnapshot(
      Invocation invocation, StreamingRunner.Listener listener) {
    var args = invocation.arguments();
    if (args.size() < 11
        || !args.get(1).equals("fetch")
        || !args.get(2).equals("snapshot")
        || (invocation.world() != null && !FetchWorld.isSnapshot(args))) {
      return new EngineOutcome.NotRun<>("This is not the ae fetch snapshot command.");
    }
    var server = args.get(6);
    return Streamed.fetch(
        runner,
        invocation,
        listener,
        (out, exit) ->
            outcome(FetchSnapshotEvents.parse(out, exit, server, true, invocation.store())));
  }

  /// Runs `ae fetch registry`, built by [FetchRegistry#invocation], off the event thread. A
  /// finished run's value is the path of the registry dump, relative to the site.
  public EngineOutcome<String> runRegistry(
      Invocation invocation, StreamingRunner.Listener listener) {
    var args = invocation.arguments();
    if (args.size() != 7
        || !args.get(1).equals("fetch")
        || !args.get(2).equals("registry")
        || (invocation.world() != null && !FetchWorld.isRegistry(args))) {
      return new EngineOutcome.NotRun<>("This is not the ae fetch registry command.");
    }
    var server = args.get(6);
    return Streamed.fetch(
        runner,
        invocation,
        listener,
        (out, exit) -> {
          var result = FetchRegistryEvents.parse(out, exit, server, invocation.store());
          return switch (result) {
            case FetchRegistryEvents.Stored stored -> new EngineOutcome.Done<>(stored.path());
            case FetchRegistryEvents.Refused refused ->
                new EngineOutcome.Refused<>(refused.findings());
            case FetchRegistryEvents.Failure failure ->
                new EngineOutcome.Failed<>(failure.kind(), failure.detail(), failure.message());
            case FetchRegistryEvents.Invalid invalid ->
                new EngineOutcome.Invalid<>(invalid.reason());
          };
        });
  }

  private static EngineOutcome<String> outcome(FetchSnapshotEvents.Result result) {
    return switch (result) {
      case FetchSnapshotEvents.Stored stored -> new EngineOutcome.Done<>(stored.path());
      case FetchSnapshotEvents.Refused refused -> new EngineOutcome.Refused<>(refused.findings());
      case FetchSnapshotEvents.Failure failure ->
          new EngineOutcome.Failed<>(failure.kind(), failure.detail(), failure.message());
      case FetchSnapshotEvents.Invalid invalid -> new EngineOutcome.Invalid<>(invalid.reason());
    };
  }

  /// The digest a stored path names, such as the 64 digits of `.ae/manifests/<digest>.json`, or
  /// null for a path that is not one.
  public static @Nullable String digest(String storedPath) {
    var match = STORED.matcher(storedPath);
    return match.matches() ? match.group(1) : null;
  }
}
