package org.assemblyengine.studio.workspace.engine;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.jspecify.annotations.Nullable;

/// The settings window can own an unfinished selection. Consult the live panel before starting the
/// engine or retrying a choice, since closing it hands control back to the site.
public record EngineCommands(
    LanguageServer lsp,
    @Nullable LanguageStartup startup,
    WorkspaceEngine engines,
    boolean demo,
    Supplier<@Nullable LanguageConnectionPanel> settings) {
  /// Binds the engine's commands. `chooseEngine` opens the engine settings, and `openConnection`
  /// opens the connection settings on a saved-file input, or on none for null.
  public void bind(
      CommandBindings commands,
      Runnable restart,
      Runnable chooseEngine,
      Consumer<LanguageConnectionPanel.@Nullable Input> openConnection) {
    commands.bind("language.choose-engine", chooseEngine, this::demoReason);
    commands.bind("engine.connection", () -> openConnection.accept(null), this::demoReason);
    commands.bind(
        "engine.change-snapshot",
        () -> openConnection.accept(LanguageConnectionPanel.Input.WORLD_SNAPSHOT),
        this::inputReason);
    commands.bind(
        "engine.change-block-list",
        () -> openConnection.accept(LanguageConnectionPanel.Input.BLOCK_LIST),
        this::inputReason);
    commands.bind("language.restart", restart, this::languageRestartReason);
    commands.bind(
        "language.start",
        () -> {
          var panel = settings.get();
          if (panel != null && panel.canStart()) panel.startEngine();
          else restart.run();
        },
        this::languageStartReason);
    commands.bind(
        "language.disconnect",
        () -> ((LanguageServerSession) lsp).disconnect(),
        this::disconnectReason);
    commands.bind(
        "language.refresh-saved-files",
        // A command runs only when its reason is null, which here means that there is a panel,
        // and below that there is a startup.
        () -> Objects.requireNonNull(settings.get()).refreshStored(),
        this::refreshSavedFilesReason);
    commands.bind(
        "language.trust", () -> Objects.requireNonNull(startup).trust(), () -> trustReason(true));
    commands.bind(
        "language.forget-trust",
        () -> Objects.requireNonNull(startup).forgetTrust(),
        () -> trustReason(false));
    commands.bind(
        "language.use-default-engine",
        engines::useDefault,
        () -> demo ? demoReason() : engines.defaultEngineUnavailable());
    commands.bind(
        "language.retry-saved-files",
        this::retrySavedInputs,
        () ->
            canRetrySavedInputs() ? null : "No automatic saved-file selection is ready to retry.");
    commands.bind(
        "language.retry-design-checks",
        () -> ((LanguageServerSession) lsp).retryDesignChecks(),
        () ->
            lsp instanceof LanguageServerSession session && session.canRetryDesignChecks()
                ? null
                : "No design check is ready to retry.");
    commands.bind(
        "language.retry-preferences",
        this::retryPreferences,
        () ->
            (startup != null && startup.canRetryPreferences()) || engines.canRetryPreferences()
                ? null
                : "No engine preference write is ready to retry.");
  }

  public @Nullable String demoReason() {
    return demo ? "The demo uses recorded replies and runs no engine." : null;
  }

  @Nullable String inputReason() {
    if (!(lsp instanceof LanguageServerSession session) || !session.connected())
      return "Start the engine to choose saved files.";
    return lsp.state() == LanguageServer.State.READY || lsp.state() == LanguageServer.State.PAUSED
        ? null
        : "Start the engine to choose saved files.";
  }

  private @Nullable String trustReason(boolean trust) {
    if (startup == null)
      return "You can only change trust for a local site when Studio can save your settings.";
    if (trust != startup.trusted()) return null;
    if (startup.isWorld())
      return trust ? "This world is already trusted." : "This world is not trusted.";
    return trust ? "This site is already trusted." : "This site is not trusted.";
  }

  private void retryPreferences() {
    if (startup != null && startup.canRetryPreferences()) startup.retryPreferences();
    else engines.retryPreferences();
  }

  private void retrySavedInputs() {
    if (startup != null && startup.canRetryContext()) startup.retryContext();
    else ((LanguageServerSession) lsp).retrySavedInputs();
  }

  private @Nullable String languageStartReason() {

    if (demo) return "The demo uses recorded replies and runs no engine.";
    var panel = settings.get();
    if (panel != null && panel.canStart()) return null;
    if (!(lsp instanceof LanguageServerSession session))
      return "This site has no engine connection.";
    if (session.connected()) return "The engine is already connected.";
    if (startup != null && !startup.trusted())
      return startup.isWorld()
          ? "Trust this world to start the engine."
          : "Trust this site to start the engine.";
    return engines.current().isPresent() ? null : "Choose an engine before starting it.";
  }

  private @Nullable String languageRestartReason() {
    var refused =
        EngineReadiness.stopped(lsp) ? lsp.refusal() : Optional.<LanguageServer.Refusal>empty();
    if (refused.isPresent() && !refused.get().restartCanHelp()) return refused.get().message();
    return startup != null && !startup.trusted()
        ? (startup.isWorld()
            ? "Trust this world before starting its engine."
            : "Trust this site before starting its engine.")
        : lsp instanceof LanguageServerSession session
                && (session.connected() || engines.current().isPresent())
            ? null
            : "Choose an engine to start it.";
  }

  private @Nullable String disconnectReason() {
    return lsp instanceof LanguageServerSession session
            && session.connected()
            && lsp.state() != LanguageServer.State.STOPPED
        ? null
        : "The engine is not running.";
  }

  private @Nullable String refreshSavedFilesReason() {

    var panel = settings.get();
    if (panel == null) return "Open Engine settings to refresh saved files.";
    return panel.canRefreshStored() ? null : "The list of saved files is already loading.";
  }

  private boolean canRetrySavedInputs() {
    if (startup != null && startup.canRetryContext()) return true;
    if (!(lsp instanceof LanguageServerSession session) || !session.canRetrySavedInputs())
      return false;
    return session.savedInputFailure().map(LanguageConnectionPanel::failedInput).isEmpty();
  }
}
