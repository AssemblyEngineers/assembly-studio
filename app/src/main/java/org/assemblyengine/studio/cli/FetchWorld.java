package org.assemblyengine.studio.cli;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import javax.swing.SwingUtilities;
import org.jspecify.annotations.Nullable;

/// The two reads that bring a world into a site: the snapshot of a region, then the registry. Both
/// reach the server and write only into the selected store, and the second is not started when the
/// first does not store its file.
public final class FetchWorld {
  private static final Pattern REGION = Pattern.compile("-?[0-9]+,-?[0-9]+,[0-9]+,[0-9]+");
  private static final int LIMIT = 8 * 1024 * 1024;
  static final String TARGET_CHANGED =
      "The engine or servers file has changed. Open Fetch world to review the current target.";

  @FunctionalInterface
  public interface Progress {
    /// Reports the current command and its tile count, or a zero total when the engine has none.
    void update(boolean snapshot, long completed, long total);
  }

  // A runner serves one process, so each fetch gets its own and a cancel reaches the current one.
  private @Nullable StreamingRunner runner;
  private final List<Invocation> invocations;
  private boolean cancelled;
  private boolean started;

  public FetchWorld(List<Invocation> invocations) {
    this.invocations = List.copyOf(invocations);
    validate(this.invocations);
  }

  /// The snapshot of `region` (`cx,cz,count-x,count-z`) and then the registry of `server`.
  public static List<Invocation> invocations(
      Engine engine, Path site, Path servers, String server, String dimension, String region) {
    return List.of(
        FetchTiles.snapshot(engine, site, servers, server, dimension, List.of(region)),
        FetchRegistry.invocation(engine, site, servers, server));
  }

  /// Refuses anything but the pair [#invocations] builds, sharing one engine, site, file and
  /// server. In particular, the snapshot command excludes `--resume` because saved tiles do not
  /// carry their source server.
  public static void validate(List<Invocation> invocations) {
    if (invocations.size() != 2) throw new IllegalArgumentException("Expected two commands.");
    var snapshot = invocations.get(0);
    var registry = invocations.get(1);
    var a = snapshot.arguments();
    var b = registry.arguments();
    if (!isSnapshot(a)
        || !isRegistry(b)
        || !a.get(4).equals(b.get(4))
        || !a.get(6).equals(b.get(6))
        || !Objects.equals(snapshot.world(), registry.world())
        || !Objects.equals(snapshot.engine(), registry.engine())
        || !Objects.equals(snapshot.readTarget(), registry.readTarget())
        || !snapshot.executable().equals(registry.executable())
        || !snapshot.directory().equals(registry.directory()))
      throw new IllegalArgumentException("Commands must be one snapshot then one registry fetch.");
    FetchSnapshotEvents.validateServer(a.get(6));
    if (!Path.of(a.get(4)).isAbsolute())
      throw new IllegalArgumentException("configuration path must be absolute");
  }

  /// The configuration named by a fresh pair for the reviewed operation.
  public static Path reviewedConfiguration(
      List<Invocation> invocations, Path executable, Path site, String server) {
    return Path.of(reviewedSnapshot(invocations, executable, site, server).arguments().get(4));
  }

  /// The snapshot dimension in the form used by rollback comparison replies. The pair must match
  /// the reviewed operation's executable, site and server.
  public static String reviewedDimension(
      List<Invocation> invocations, Path executable, Path site, String server) {
    var dimension = reviewedSnapshot(invocations, executable, site, server).arguments().get(8);
    // Legacy reads may omit the game's default namespace. Keep the frozen argv as reviewed.
    return dimension.contains(":") ? dimension : "minecraft:" + dimension;
  }

  private static Invocation reviewedSnapshot(
      List<Invocation> invocations, Path executable, Path site, String server) {
    validate(invocations);
    var snapshot = invocations.getFirst();
    if (!snapshot.executable().equals(executable)
        || !snapshot.directory().equals(site)
        || !snapshot.arguments().get(6).equals(server))
      throw new IllegalArgumentException("The reads must match the reviewed operation’s target.");
    return snapshot;
  }

  static boolean isSnapshot(List<String> args) {
    return args.size() == 11
        && fetchPrefix(args, "snapshot")
        && args.get(7).equals("--dimension")
        && args.get(9).equals("--region")
        && REGION.matcher(args.get(10)).matches();
  }

  static boolean isRegistry(List<String> args) {
    return args.size() == 7 && fetchPrefix(args, "registry");
  }

  private static boolean fetchPrefix(List<String> args, String command) {
    return args.subList(0, 3).equals(List.of("--json", "fetch", command))
        && args.get(3).equals("--servers")
        && args.get(5).equals("--server");
  }

  public List<Invocation> invocations() {
    return invocations;
  }

  public void cancel() {
    StreamingRunner current;
    synchronized (this) {
      cancelled = true;
      current = runner;
    }
    if (current != null) current.cancel();
  }

  /// Runs in order and stops after the first command that does not store its file. A finished
  /// command is `RENDERED` in the shared batch result.
  public RenderBatch.Result run() {
    return run(null);
  }

  /// Completes a reviewed pair whose first command already stored its snapshot.
  public CommandReport resumeRegistry(Invocation registry) {
    if (!invocations.getLast().equals(registry))
      throw new IllegalArgumentException("The block list command changed.");
    synchronized (this) {
      if (started) throw new IllegalStateException("Fetch already started.");
      started = true;
    }
    return observe(registry, null);
  }

  public RenderBatch.Result run(@Nullable Progress progress) {
    synchronized (this) {
      if (started) throw new IllegalStateException("Fetch already started.");
      started = true;
    }
    var children = new ArrayList<RenderBatch.Child>();
    boolean stopped = false;
    for (var invocation : invocations) {
      boolean skip;
      synchronized (this) {
        skip = stopped || cancelled;
      }
      if (skip) {
        children.add(new RenderBatch.Child(invocation, RenderBatch.Status.NOT_STARTED, null));
        continue;
      }
      var report = observe(invocation, progress);
      boolean stored = report.observation() instanceof CommandReport.Fetch fetch && fetch.stored();
      stopped = !stored || report.lifecycle().releaseBlocked();
      children.add(
          new RenderBatch.Child(
              invocation,
              stored ? RenderBatch.Status.RENDERED : RenderBatch.Status.STOPPED,
              report));
    }
    boolean wasCancelled;
    synchronized (this) {
      wasCancelled = cancelled;
    }
    return new RenderBatch.Result(children, wasCancelled, false);
  }

  private CommandReport observe(Invocation invocation, @Nullable Progress progress) {
    if (SwingUtilities.isEventDispatchThread())
      return new CommandReport(
          "Invalid: run must not execute on the event dispatch thread.", "", "");
    var pathError = CommandSupport.validatePaths(invocation);
    if (pathError != null) {
      CommandLog.refused(invocation, pathError);
      return new CommandReport("Invalid: " + pathError, "", "");
    }
    var args = invocation.arguments();
    boolean snapshot = args.get(2).equals("snapshot");
    if (progress != null) progress.update(snapshot, 0, 0);
    StreamingRunner current;
    synchronized (this) {
      current = new StreamingRunner(new ProcessRunner(LIMIT), Runnable::run);
      runner = current;
      // A cancel that arrived before this runner existed still stops it.
      if (cancelled) current.cancel();
    }
    if (!matchesReadTarget(invocation)) {
      CommandLog.refused(invocation, "target changed");
      return new CommandReport(TARGET_CHANGED, "", "");
    }
    var reusedTile = new AtomicBoolean();
    var result =
        current.fetch(
            invocation,
            snapshot
                ? event -> {
                  if ("progress".equals(event.name())
                      && event.fields() != null
                      && Boolean.TRUE.equals(event.fields().get("reused"))) reusedTile.set(true);
                  if (progress != null) reportTiles(event, progress);
                }
                : null);
    return CommandSupport.report(
        result,
        (stdout, exit) -> observeFetch(invocation, snapshot, reusedTile.get(), stdout, exit));
  }

  static boolean matchesReadTarget(Invocation invocation) {
    var target = invocation.readTarget();
    return target == null
        || target.matches(
            invocation.executable(),
            invocation.directory(),
            Path.of(invocation.arguments().get(4)));
  }

  private static CommandReport observeFetch(
      Invocation invocation, boolean snapshot, boolean reusedTile, String stdout, int exit) {
    var report =
        describeFetch(snapshot, invocation.arguments().get(6), stdout, exit, invocation.store());
    if (!(report.observation() instanceof CommandReport.Fetch fetch) || !fetch.stored())
      return report;
    // A resumed tile can carry samples from another server even when the command names this one.
    if (reusedTile)
      return new CommandReport("The engine reused saved tiles during the world read.", stdout, "");
    // The launch check alone cannot catch a file that changed while the fetch ran.
    return matchesReadTarget(invocation) ? report : new CommandReport(TARGET_CHANGED, stdout, "");
  }

  private static CommandReport describeFetch(
      boolean snapshot, String server, String stdout, int exit, String store) {
    String summary;
    String storedPath = null;
    if (snapshot) {
      var parsed = FetchSnapshotEvents.parse(stdout, exit, server, true, store);
      if (parsed instanceof FetchSnapshotEvents.Stored stored) storedPath = stored.path();
      summary =
          switch (parsed) {
            case FetchSnapshotEvents.Stored stored -> "World snapshot saved: " + stored.path();
            case FetchSnapshotEvents.Refused refused -> {
              var text =
                  new StringBuilder("World snapshot fetch refused: ")
                      .append(refused.findings().size())
                      .append(" finding(s).");
              CommandSupport.appendFindings(text, refused.findings());
              yield text.toString();
            }
            case FetchSnapshotEvents.Failure failure ->
                "World snapshot fetch failed (" + failure.kind() + "): " + failure.message();
            case FetchSnapshotEvents.Invalid invalid ->
                "The engine returned an unreadable world snapshot result: " + invalid.reason();
          };
    } else {
      var parsed = FetchRegistryEvents.parse(stdout, exit, server, store);
      if (parsed instanceof FetchRegistryEvents.Stored stored) storedPath = stored.path();
      summary =
          switch (parsed) {
            case FetchRegistryEvents.Stored stored -> "Block list saved: " + stored.path();
            case FetchRegistryEvents.Refused refused -> {
              var text =
                  new StringBuilder("Block list fetch refused: ")
                      .append(refused.findings().size())
                      .append(" finding(s).");
              CommandSupport.appendFindings(text, refused.findings());
              yield text.toString();
            }
            case FetchRegistryEvents.Failure failure ->
                "Block list fetch failed (" + failure.kind() + "): " + failure.message();
            case FetchRegistryEvents.Invalid invalid ->
                "The engine returned an unreadable block list result: " + invalid.reason();
          };
    }
    return new CommandReport(
        summary + CommandSupport.exitSuffix(OptionalInt.of(exit)),
        stdout,
        "",
        ProcessRunner.Lifecycle.notLaunched(),
        storedPath == null
            ? CommandReport.Fetch.NOT_STORED
            : CommandReport.Fetch.stored(storedPath));
  }

  private static void reportTiles(StreamingRunner.Event event, Progress progress) {
    var fields = event.fields();
    if (fields == null || !"progress".equals(event.name())) return;
    if (fields.get("done") instanceof Long done
        && fields.get("total") instanceof Long total
        && done >= 0
        && total > 0
        && done <= total) {
      progress.update(true, done, total);
    }
  }
}
