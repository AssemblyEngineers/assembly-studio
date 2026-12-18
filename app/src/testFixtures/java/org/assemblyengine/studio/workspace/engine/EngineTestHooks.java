package org.assemblyengine.studio.workspace.engine;

import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.swing.JComponent;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.settings.StudioPreferences.SiteContext;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;

/// Reaches the engine package's package-private seams from tests in other packages, so the seams
/// stay out of the public surface the window uses.
public final class EngineTestHooks {
  private EngineTestHooks() {}

  /// The question that asks to trust a site, answered by the test.
  public interface Prompt extends LanguageStartup.Prompt {}

  public static LanguageStartup startup(
      Path site,
      LanguageServerSession session,
      StudioPreferences preferences,
      WorkspaceEngine engines,
      Prompt prompt,
      Executor background,
      Executor foreground,
      Consumer<String> report) {
    return new LanguageStartup(
        site, session, preferences, engines, prompt, background, foreground, report);
  }

  public static String savedDate(Instant saved) {
    return LanguageStartup.savedDate(saved);
  }

  public static String snapshotLabel(Instant saved) {
    return LanguageStartup.snapshotLabel(saved);
  }

  public static WorkspaceEngine.Problem problem(LanguageStartup startup) {
    return startup.problem();
  }

  public static void trust(LanguageStartup startup) {
    startup.trust();
  }

  public static void forgetTrust(LanguageStartup startup) {
    startup.forgetTrust();
  }

  public static void chooseEngine(LanguageStartup startup) {
    startup.chooseEngine();
  }

  public static boolean canRetryPreferences(LanguageStartup startup) {
    return startup.canRetryPreferences();
  }

  public static void retryPreferences(LanguageStartup startup) {
    startup.retryPreferences();
  }

  public static boolean canRetryContext(LanguageStartup startup) {
    return startup.canRetryContext();
  }

  public static SiteContext afterPendingFetch(LanguageStartup startup, SiteContext chosen) {
    return startup.afterPendingFetch(chosen);
  }

  public static LanguageConnectionPanel connectionPanel(
      Path site,
      LanguageServerSession session,
      WorkspaceEngine engines,
      LanguageConnectionPanel.AssetArchive assets,
      LanguageConnectionPanel.SiteTrust trust) {
    return new LanguageConnectionPanel(site, session, engines, assets, trust);
  }

  public static LanguageConnectionPanel.Following following(
      Predicate<Boolean> chosen,
      BiConsumer<Boolean, Boolean> follow,
      BiFunction<LanguageContext.Change, LanguageContext.Change, CompletableFuture<LanguageContext>>
          choose) {
    return new LanguageConnectionPanel.Following(chosen, follow, choose);
  }

  public static void close(LanguageConnectionPanel panel) {
    panel.close();
  }

  public static ServerBanners banners(
      LanguageServer lsp, Consumer<LanguageServer.Diagnostic> goTo, boolean recordedDemo) {
    return new ServerBanners(lsp, goTo, recordedDemo);
  }

  public static ServerBanners banners(
      LanguageServer lsp,
      Consumer<LanguageServer.Diagnostic> goTo,
      boolean recordedDemo,
      LanguageStartup startup) {
    return new ServerBanners(lsp, goTo, recordedDemo, startup);
  }

  public static JComponent content(
      ServerStatus status,
      ServerStatus.State state,
      ServerStatus.Inputs inputs,
      String file,
      LanguageServer.Exit exit,
      String siteName,
      boolean searching) {
    return status.content(state, inputs, file, exit, siteName, searching);
  }

  public static String label(ServerStatus.State state) {
    return state.label;
  }
}
