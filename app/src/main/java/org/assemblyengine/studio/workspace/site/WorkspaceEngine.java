package org.assemblyengine.studio.workspace.site;

import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.EngineChoice;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.EngineCheck;
import org.assemblyengine.studio.cli.EngineLocator;
import org.assemblyengine.studio.lifecycle.BackgroundRead;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FilePickers;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.jspecify.annotations.Nullable;

/// The engine a Studio window offers for its commands.
///
/// In a workspace every form, the language service and the toolbar read it here. Studio finds it
/// with [EngineLocator]. When the user chooses another, in any form, the editor banner or the
/// language service dialog, it is remembered in the preferences, so it is the engine for every
/// later command and every site opened after.
///
/// Everything but the [Locator] runs on the `foreground` executor, the event thread in the app.
public final class WorkspaceEngine implements EngineChoice {
  /// Looks for an engine. Runs off the event thread.
  public interface Locator {
    Optional<Engine> locate() throws Exception;
  }

  private final @Nullable StudioPreferences preferences;
  private final Locator locator;
  private final Supplier<Optional<Path>> chooser;
  private final Consumer<String> refused;
  private final Consumer<String> report;
  private final Executor background;
  private final Executor foreground;
  private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
  private volatile @Nullable BackgroundRead<Optional<Located>> discovery;
  private volatile @Nullable Engine current;
  private volatile boolean searching;
  private @Nullable Runnable settings;
  private Supplier<@Nullable State> sessionState = () -> null;
  private @Nullable Component parent;
  private @Nullable Problem searchProblem;
  private @Nullable Problem preferenceProblem;
  private boolean savingPreferences;
  private long preferenceWrite;

  /// What went wrong in finding or choosing the engine, as a problem notice shows it, with the
  /// action that fixes it.
  public record Problem(
      String headline,
      @Nullable String reason,
      @Nullable String details,
      @Nullable String actionId,
      @Nullable String actionLabel) {}

  private record Located(Engine engine, @Nullable Path remembered) {}

  /// @param preferences where the engine is remembered, or null to remember nothing
  /// @param locator finds an engine when none is set
  /// @param chooser asks the user for an engine folder or `ae` file
  /// @param refused tells the user why what they chose is not an engine
  /// @param report says what went wrong in remembering it
  public WorkspaceEngine(
      @Nullable StudioPreferences preferences,
      Locator locator,
      Supplier<Optional<Path>> chooser,
      Consumer<String> refused,
      Consumer<String> report,
      Executor background,
      Executor foreground) {
    this.preferences = preferences;
    this.locator = locator;
    this.chooser = chooser;
    this.refused = refused;
    this.report = report;
    this.background = background;
    this.foreground = foreground;
  }

  /// The engine of a Studio window: found where the preferences say, and chosen with the platform's
  /// file chooser over `parent`.
  public static WorkspaceEngine forWindow(
      @Nullable StudioPreferences preferences,
      @Nullable Component parent,
      Consumer<String> report) {
    var engines =
        new WorkspaceEngine(
            preferences,
            () ->
                EngineLocator.locate(
                    null, preferences == null ? null : preferences.runtimesDirectory()),
            () -> ask(parent),
            report,
            report,
            BackgroundRead.readers(),
            SwingUtilities::invokeLater);
    engines.parent = parent;
    return engines;
  }

  /// An engine that is set from the start and never looked for, for a form opened on its own.
  public static WorkspaceEngine fixed(Engine engine) {
    var fixed = none();
    fixed.current = engine;
    return fixed;
  }

  /// No engine, and nowhere to find or remember one.
  public static WorkspaceEngine none() {
    return new WorkspaceEngine(
        null,
        Optional::empty,
        Optional::empty,
        message -> {},
        message -> {},
        Runnable::run,
        Runnable::run);
  }

  private static Optional<Path> ask(@Nullable Component parent) {
    if (GraphicsEnvironment.isHeadless()) return Optional.empty();
    return FilePickers.file(parent, "Choose the ae program", "Use this engine", null);
  }

  /// The engine, if one is set.
  public Optional<Engine> current() {
    return Optional.ofNullable(current);
  }

  /// Whether Studio is still looking for an engine.
  public boolean searching() {
    return searching;
  }

  @Override
  public boolean hasEngineOverride() {
    return preferences != null && preferences.enginePath().isPresent();
  }

  public @Nullable String defaultEngineUnavailable() {
    if (searching) return "Studio is looking for the engine.";
    return hasEngineOverride() ? null : "No custom engine program is set.";
  }

  @Override
  public Optional<String> defaultEngineProblem() {
    var problem = searchProblem;
    return problem != null && "language.use-default-engine".equals(problem.actionId())
        ? Optional.of(problem.headline())
        : Optional.empty();
  }

  public void useDefault() {
    if (defaultEngineUnavailable() != null) return;
    searchProblem = null;
    discover(this::locateDefault, null, true, engine -> {});
  }

  public void sessionState(Supplier<@Nullable State> state) {
    sessionState = state;
  }

  @Override
  public @Nullable State sessionState() {
    return sessionState.get();
  }

  /// Looks for an engine when none is set, and uses the one it finds. Listeners hear when the
  /// search ends, whether or not it found one.
  public void locate() {
    if (current != null || searching) return;
    discover(this::locateRemembered, null, false, engine -> {});
  }

  private Optional<Located> locateRemembered() throws Exception {
    if (preferences != null) {
      preferences.loaded().get();
      var remembered = preferences.enginePath().orElse(null);
      if (remembered != null) {
        var engine = EngineLocator.locate(remembered, null, null);
        if (engine.isPresent()) return Optional.of(new Located(engine.orElseThrow(), remembered));
      }
    }
    return locateDefault();
  }

  private Optional<Located> locateDefault() throws Exception {
    return locator.locate().map(engine -> new Located(engine, null));
  }

  /// A closed window or newer explicit choice must not receive a late search result.
  public void cancelDiscovery() {
    var old = discovery;
    discovery = null;
    searching = false;
    if (old != null) old.cancel();
  }

  private void discover(
      Callable<Optional<Located>> read,
      @Nullable Path chosen,
      boolean useDefault,
      Consumer<Engine> applied) {
    cancelDiscovery();
    searching = true;
    changed();
    var attempt = new BackgroundRead<>(background, Duration.ofSeconds(10), read);
    discovery = attempt;
    attempt
        .result()
        .whenComplete((result, failure) -> {
          try {
            foreground.execute(() -> {
              if (!finishDiscovery(attempt)) return;
              if (failure == null && result.isPresent()) {
                var located = result.orElseThrow();
                applyDiscovered(located, chosen != null, useDefault);
                applied.accept(located.engine());
              } else {
                reportDiscoveryFailure(chosen, useDefault, failure);
              }
            });
          } catch (RejectedExecutionException rejected) {
            finishDiscovery(attempt);
          }
        });
  }

  private boolean finishDiscovery(BackgroundRead<Optional<Located>> attempt) {
    // A cancelled read can finish after its replacement began, including during dispatch.
    if (discovery != attempt) return false;
    discovery = null;
    searching = false;
    return true;
  }

  private void applyDiscovered(Located located, boolean explicitlyChosen, boolean useDefault) {
    var engine = located.engine();
    if (explicitlyChosen) {
      use(engine);
      return;
    }
    current = engine;
    searchProblem = null;
    if (useDefault) {
      // useDefault() goes on only when the preferences hold an engine to replace.
      observePreferenceWrite(Objects.requireNonNull(preferences).setEnginePathObserved(null));
    } else if (migratesOverride(located)) {
      // Only the preferences remember a path.
      observePreferenceWrite(
          Objects.requireNonNull(preferences).setEnginePathObserved(engine.executable()));
    }
    changed();
  }

  private boolean migratesOverride(Located located) {
    // The lookup may have resolved an old override to a new path. Only migrate that same override.
    var remembered = located.remembered();
    return remembered != null
        && !remembered.equals(located.engine().executable())
        && Objects.requireNonNull(preferences).enginePath().filter(remembered::equals).isPresent();
  }

  private void reportDiscoveryFailure(
      @Nullable Path chosen, boolean useDefault, @Nullable Throwable failure) {
    if (chosen != null) {
      changed();
      showRefusal(chosen, failure);
    } else if (useDefault) {
      String text = "Studio couldn’t find the default engine. Your chosen engine is still set.";
      searchProblem =
          new Problem(text, null, null, "language.use-default-engine", "Use default engine");
      changed();
      report.accept(text);
    } else {
      searchProblem =
          failure == null
              ? null
              : new Problem(
                  "Studio couldn’t finish looking for the engine.",
                  null,
                  failureDetails(failure),
                  "language.choose-engine",
                  "Choose engine…");
      changed();
      if (searchProblem != null && settings == null) showChoiceProblem(searchProblem, this::choose);
    }
  }

  private void showRefusal(Path chosen, @Nullable Throwable failure) {
    var cause = failure == null ? null : unwrap(failure);
    boolean validation = cause instanceof IllegalArgumentException;
    var problem =
        new Problem(
            "Studio couldn’t use the engine at " + chosen + ".",
            cause instanceof IllegalArgumentException ? cause.getMessage() : null,
            cause == null || validation ? null : cause.toString(),
            "language.choose-engine",
            "Choose engine…");
    if (parent == null || GraphicsEnvironment.isHeadless()) {
      refused.accept(problem.headline() + (validation ? " " + problem.reason() : ""));
    } else {
      showChoiceProblem(problem, this::choose);
    }
  }

  private void showChoiceProblem(Problem problem, Runnable chooseAgain) {
    if (parent == null || GraphicsEnvironment.isHeadless()) {
      report.accept(problem.headline());
      return;
    }
    var panel = new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY);
    panel.heading(problem.headline());
    if (problem.reason() != null) panel.intro(problem.reason());
    if (problem.details() != null)
      panel.body(ProblemDetails.disclosure("engineChoiceDetails", problem.details()));
    // Both problems shown this way offer to choose an engine again.
    var choose = panel.primary(Objects.requireNonNull(problem.actionLabel()));
    choose.putClientProperty("studio.actionId", problem.actionId());
    choose.addActionListener(event -> {
      panel.dismiss();
      SwingUtilities.invokeLater(chooseAgain);
    });
    panel.showModal(parent, "Choose engine");
  }

  /// Makes `engine` the engine of this window and of every later site, and remembers it.
  @Override
  public void use(Engine engine) {
    cancelDiscovery();
    Objects.requireNonNull(engine);
    current = engine;
    searchProblem = null;
    if (preferences != null)
      observePreferenceWrite(preferences.setEnginePathObserved(engine.executable()));
    changed();
  }

  public @Nullable Problem problem() {
    return preferenceProblem != null ? preferenceProblem : searchProblem;
  }

  public boolean canRetryPreferences() {
    return preferenceProblem != null && !savingPreferences;
  }

  public void retryPreferences() {
    // Only a write to the preferences leaves a problem to retry.
    if (canRetryPreferences())
      observePreferenceWrite(Objects.requireNonNull(preferences).retryPersist());
  }

  @Override
  public Optional<String> saveProblem() {
    return Optional.ofNullable(preferenceProblem).map(Problem::headline);
  }

  @Override
  public boolean retrySave() {
    if (!canRetryPreferences()) return false;
    retryPreferences();
    return true;
  }

  @Override
  public void findInstalled(Consumer<Optional<Engine>> found) {
    var attempt = new BackgroundRead<>(background, Duration.ofSeconds(10), locator::locate);
    attempt
        .result()
        .whenComplete((result, failure) -> {
          try {
            foreground.execute(
                () -> found.accept(failure == null ? result : Optional.<Engine>empty()));
          } catch (RejectedExecutionException closed) {
            // The window went away before the search ended.
          }
        });
  }

  @Override
  public void usePath(Path picked, Consumer<Optional<String>> done) {
    var attempt =
        new BackgroundRead<>(background, Duration.ofSeconds(10), () -> resolvePickedEngine(picked));
    attempt
        .result()
        .whenComplete((engine, failure) -> {
          try {
            foreground.execute(() -> {
              if (failure != null) {
                var cause = unwrap(failure);
                done.accept(
                    Optional.of(
                        cause instanceof IllegalArgumentException
                            // Each refusal of Engine.of says why.
                            ? Objects.requireNonNull(cause.getMessage())
                            : "Studio couldn’t read " + picked + "."));
                return;
              }
              use(engine);
              done.accept(Optional.empty());
            });
          } catch (RejectedExecutionException closed) {
            // The window went away before the choice was checked.
          }
        });
  }

  @Override
  public void check(Engine engine, Consumer<EngineCheck.Result> done) {
    Runnable run =
        () -> {
          var result = EngineCheck.run(engine);
          try {
            foreground.execute(() -> done.accept(result));
          } catch (RejectedExecutionException closed) {
            // The window went away before the check ended.
          }
        };
    try {
      background.execute(run);
    } catch (RejectedExecutionException busy) {
      Thread.ofVirtual().name("studio-check-engine").start(run);
    }
  }

  private void observePreferenceWrite(CompletionStage<Void> written) {
    long revision = ++preferenceWrite;
    savingPreferences = true;
    if (preferenceProblem != null) changed();
    written.whenComplete((result, failure) ->
        foreground.execute(() -> {
          if (revision != preferenceWrite) return;
          savingPreferences = false;
          var previous = preferenceProblem;
          preferenceProblem =
              failure == null
                  ? null
                  : new Problem(
                      "Studio couldn’t save your engine choice for future windows.",
                      null,
                      failureDetails(failure),
                      "language.retry-preferences",
                      "Retry");
          if (previous != null || preferenceProblem != null) changed();
          if (preferenceProblem != null && settings == null) {
            if (parent == null || GraphicsEnvironment.isHeadless())
              report.accept(preferenceProblem.headline());
            else
              ProblemDetails.show(
                  parent,
                  "Save engine choice",
                  preferenceProblem.headline(),
                  null,
                  preferenceProblem.details(),
                  Objects.requireNonNull(preferenceProblem.actionId()),
                  this::retryPreferences);
          }
        }));
  }

  /// Routes every "choose an engine" to the Engine page of Settings, which is the one place an
  /// engine is chosen, including the choice in the problem dialogs. Only a flow with no Settings
  /// window to open keeps its own file chooser.
  public void bindSettings(Runnable open) {
    settings = Objects.requireNonNull(open);
  }

  /// Opens bound workspace settings, or asks directly for an engine in a standalone flow. Invalid
  /// direct choices leave the current engine unchanged and report the reason.
  ///
  /// @return whether an engine was chosen immediately; workspace settings choose asynchronously
  public boolean choose() {
    if (settings != null) {
      settings.run();
      return false;
    }
    return chooseInstallation();
  }

  /// Chooses an installation directly, without opening the workspace settings surface.
  boolean chooseInstallation() {
    return chooseInstallation(engine -> {});
  }

  public boolean chooseInstallation(Consumer<Engine> applied) {
    var chosen = chooser.get();
    if (chosen.isEmpty()) return false;
    var before = current;
    var path = chosen.orElseThrow();
    discover(() -> Optional.of(new Located(resolvePickedEngine(path), null)), path, false, applied);
    return current != null && before != current;
  }

  public static Engine resolvePickedEngine(Path path) {
    if (Files.isDirectory(path) && !Files.exists(path.resolve(Engine.EXECUTABLE))) {
      var bundled = path.resolve("bin").resolve(Engine.EXECUTABLE);
      if (Files.isRegularFile(bundled)) return Engine.of(bundled);
    }
    return Engine.of(path);
  }

  /// The failure an engine request reports, without the wrappers that carried it across threads.
  public static Throwable unwrap(Throwable failure) {
    while ((failure instanceof CompletionException || failure instanceof UncheckedIOException)
        && failure.getCause() != null) failure = failure.getCause();
    return failure;
  }

  /// The text a problem's details show for an engine request that failed: the engine's own details
  /// when it gave any, otherwise the failure itself.
  public static String failureDetails(Throwable failure) {
    var cause = unwrap(failure);
    if (cause instanceof ServeRefusal refusal) return refusal.details();
    if (cause instanceof LiveLanguageServer.RequestFailure request) return request.details();
    if (cause instanceof LiveLanguageServer.RequestTimeout timeout) return timeout.details();
    return cause.toString();
  }

  /// One line naming the engine, for a form to show.
  public String describe() {
    var engine = current;
    if (engine != null) return "Engine: " + engine.name() + " (" + engine.executable() + ")";
    return searching ? "Looking for the engine…" : NO_ENGINE;
  }

  /// What a command says when it cannot run for want of an engine.
  public static final String NO_ENGINE = "No engine chosen. Choose an engine to run this command.";

  /// Registers a listener for a change of engine or the end of a search.
  ///
  /// @return what removes the listener
  @Override
  public Runnable onChange(Runnable listener) {
    listeners.add(listener);
    return () -> listeners.remove(listener);
  }

  private void changed() {
    listeners.forEach(Runnable::run);
  }
}
