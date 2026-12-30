package org.assemblyengine.studio.workspace;

import java.util.List;
import java.util.function.Supplier;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.engine.LanguageStartup;
import org.assemblyengine.studio.workspace.engine.ServerStatus;
import org.assemblyengine.studio.workspace.preview.LocalScene;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.jspecify.annotations.Nullable;

/// Which stage the site's engine is in, what it is reading, and how to start it again.
///
/// The startup decides while it runs: it knows whether the site is trusted and which world snapshot
/// it is waiting for. Once it has finished, a connected session, a search for an engine, or a found
/// engine decides instead. A demo site has no engine stage.
final class EngineState implements ServerStatus.Facts {
  private final DemoSite site;
  private final LanguageServer lsp;
  private final @Nullable LanguageStartup startup;
  private final WorkspaceEngine engines;
  private final Supplier<@Nullable LocalScene> scene;

  /// @param startup the local site's startup, or null when there is none
  /// @param scene the local site's world scene, or null before it is built and on a demo site
  EngineState(
      DemoSite site,
      LanguageServer lsp,
      @Nullable LanguageStartup startup,
      WorkspaceEngine engines,
      Supplier<@Nullable LocalScene> scene) {
    this.site = site;
    this.lsp = lsp;
    this.startup = startup;
    this.engines = engines;
    this.scene = scene;
  }

  @Override
  public ServerStatus.State state() {
    return ServerStatus.state(lsp, site.isDemo(), phase());
  }

  @Override
  public LanguageServer language() {
    return lsp;
  }

  @Override
  public String siteName() {
    return site.name();
  }

  @Override
  public WorkspaceEngine engines() {
    return engines;
  }

  LanguageStartup.@Nullable Phase phase() {
    if (site.isDemo()) return null;
    if (startup != null) {
      var phase = startup.phase();
      if (phase != LanguageStartup.Phase.UNTRUSTED || !startup.trusted()) return phase;
    }
    if (lsp instanceof LanguageServerSession session && session.connected())
      return LanguageStartup.Phase.RUNNING;
    if (engines.searching()) return LanguageStartup.Phase.SEARCHING;
    return engines.current().isPresent()
        ? LanguageStartup.Phase.RUNNING
        : LanguageStartup.Phase.NO_ENGINE;
  }

  /// What the engine popover lists while the engine is ready.
  @Override
  public ServerStatus.Inputs inputs() {
    var engine = engines.current().orElse(null);
    var selection = lsp.context().orElse(null);
    var snapshot = selection == null ? null : ServerStatus.selector(selection.snapshot());
    var registry = selection == null ? null : ServerStatus.selector(selection.registry());
    var summary =
        startup != null
            ? startup.snapshotSummary()
            : snapshot == null ? "None chosen" : CommandDefaults.shortId(snapshot);
    var world = scene.get();
    var archive = world == null ? null : world.selectedArchive().orElse(null);
    return new ServerStatus.Inputs(
        engine == null ? "Not identified" : engine.name(),
        engine == null ? null : engine.executable().toString(),
        summary,
        snapshot,
        registry,
        archive,
        ServerStatus.lastCheck(lsp),
        completedWorldTiles(world));
  }

  /// How many world tiles the scene has finished streaming.
  int completedWorldTiles() {
    return completedWorldTiles(scene.get());
  }

  private static int completedWorldTiles(@Nullable LocalScene world) {
    return world == null
        ? 0
        : world.streamer().map(streamer -> streamer.worldProgress().completed()).orElse(0);
  }

  /// Starts the engine again the way it was started: through the startup, by connecting a session
  /// that has not connected yet, or by restarting the running server.
  void restart() {
    if (startup != null) {
      startup.restart();
    } else if (lsp instanceof LanguageServerSession session && !session.connected()) {
      engines
          .current()
          .ifPresent(engine ->
              session.connect(
                  List.of(engine.executable().toString(), "serve"),
                  site.root(),
                  engine.environment()));
    } else {
      lsp.restart();
    }
  }
}
