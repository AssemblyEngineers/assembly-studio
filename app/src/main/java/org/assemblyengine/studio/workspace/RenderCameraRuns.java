package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.assemblyengine.studio.artifacts.RenderInspection.Camera;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.RenderGeneration;
import org.assemblyengine.studio.cli.SiteCommandOwnership;
import org.assemblyengine.studio.ui.CameraRunner;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.jspecify.annotations.Nullable;

/// Runs the camera moves of the render panel through the window's engine.
///
/// A moved camera writes only `renders/renders.json` and the view's camera image inside the plan,
/// contacts no server and changes no world, so it needs no confirmation (AGENTS rule 1 and 5 are
/// about world and server commands). The engine refuses rather than touch a default image. A run
/// still takes the site's command lease like any other command that writes under `.ae`, so it
/// cannot overlap Render all.
final class RenderCameraRuns implements CameraRunner {
  private final Path site;
  private final SiteScope scope;
  private final Supplier<Optional<Engine>> engine;
  private final Supplier<Path> archive;
  private final SiteCommandOwnership ownership;
  private final Supplier<@Nullable String> held;
  // A process runner runs once, so each move gets its own and cancel reaches the current one.
  private volatile RenderGeneration render = new RenderGeneration();

  private final ReentrantLock turn = new ReentrantLock(true);

  /// @param archive the asset archive the site renders with, or null when it has none
  RenderCameraRuns(
      Path site,
      Supplier<Optional<Engine>> engine,
      Supplier<Path> archive,
      SiteCommandOwnership ownership) {
    this(SiteScope.legacy(site), engine, archive, ownership);
  }

  RenderCameraRuns(
      SiteScope scope,
      Supplier<Optional<Engine>> engine,
      Supplier<Path> archive,
      SiteCommandOwnership ownership) {
    this(scope, engine, archive, ownership, () -> null);
  }

  /// @param held why the window lets no camera move now, or null
  RenderCameraRuns(
      SiteScope scope,
      Supplier<Optional<Engine>> engine,
      Supplier<Path> archive,
      SiteCommandOwnership ownership,
      Supplier<@Nullable String> held) {
    this.held = held;
    this.scope = scope;
    this.site = scope.root();
    this.engine = engine;
    this.archive = archive;
    this.ownership = ownership;
  }

  @Override
  public @Nullable String unavailable() {
    var waiting = held.get();
    if (waiting != null) return waiting;
    return engine.get().isEmpty() ? WorkspaceEngine.NO_ENGINE : null;
  }

  @Override
  public @Nullable Path archive() {
    return archive.get();
  }

  @Override
  public Result run(
      @Nullable String plan, String view, String image, @Nullable Path archive, Camera camera) {
    // A cancelled run still holds the site lease until its process ends. The next move waits its
    // turn here, so it finds the lease released and not "another command" that is only the old run.
    try {
      turn.lockInterruptibly();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return failure("The render did not finish.", "");
    }
    try {
      return runOne(plan, view, image, archive, camera);
    } finally {
      turn.unlock();
    }
  }

  private Result runOne(
      @Nullable String plan, String view, String image, @Nullable Path archive, Camera camera) {
    var chosen = engine.get();
    if (chosen.isEmpty()) return failure(WorkspaceEngine.NO_ENGINE, "");
    if (archive == null) return failure("The site has no asset archive to render with.", "");
    var invocation =
        RenderGeneration.invocation(
                chosen.get().executable(), site, plan, archive.toString(), view, image, camera)
            .with(chosen.get())
            .inWorld(scope.inspection());
    try {
      var canonical = ownership.resolve(site);
      var lease = ownership.acquire(canonical);
      if (lease == null)
        return failure(
            "Another command is using this site. Wait for it to finish.", invocation.preview());
      var claim = ownership.claim(lease, canonical);
      try {
        var running = new RenderGeneration();
        render = running;
        var outcome = running.runOutcome(invocation);
        var report = outcome.report();
        return new Result(
            outcome.rendered(),
            outcome.rendered() ? report.summary() : plainSummary(report),
            invocation.preview(),
            report.stdout() + report.stderr());
      } finally {
        claim.release();
      }
    } catch (IOException e) {
      return failure("Studio couldn’t reach the site folder: " + e.getMessage(), "");
    }
  }

  /// The engine's refusals in words a builder can act on. The finding's own code and text follow,
  /// so nothing is hidden. Any other outcome keeps the command's summary.
  private static String plainSummary(CommandReport report) {
    if (report.observation() instanceof CommandReport.Render render)
      for (var finding : render.findings())
        if (finding.code().equals("AE7002") && finding.cause().equals("renders_broken"))
          return "The camera was not moved, because the saved renders of this plan cannot be used"
              + " with the site as it is now. The asset archive may have changed since they were"
              + " made, or the renders folder may be incomplete. Render this view again with the"
              + " default camera, then move the camera. "
              + report.summary();
    return report.summary();
  }

  private static Result failure(String summary, String command) {
    return new Result(false, summary, command, "");
  }

  @Override
  public void cancel() {
    render.cancel();
  }
}
