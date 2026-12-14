package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.FetchTiles;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.lifecycle.BackgroundRead;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;

/// Starts the language service for a site the user trusts, with nothing to set up.
///
/// A trusted site runs `ae serve` with the workspace's engine (see [WorkspaceEngine]) through the
/// workspace's session and, once the service is ready, chooses the stored snapshot and registry
/// dump it compiles against. A site the user has not trusted opens for editing only, as it always
/// has. When the user chooses another engine the service starts again with it. The connection
/// dialog stays the way to choose a different context, and this class remembers what that dialog
/// chooses.
///
/// Everything here runs on the `foreground` executor, which is the event thread in the app. The
/// file system runs on `background`.
final class LanguageStartup {
  /// How far the start has got, for the banner and the status bar.
  enum Phase {
    /// The site is not trusted, so nothing starts.
    UNTRUSTED,
    /// A trusted site is looking for the engine.
    SEARCHING,
    /// No engine was found and none has been chosen.
    NO_ENGINE,
    /// The language service runs, or a connection the user made did.
    RUNNING
  }

  /// Asks whether the Engine may run for a site. The answer is given on the foreground executor, or
  /// never when nothing could ask.
  interface Prompt {
    void ask(Path site, Consumer<Boolean> answer);
  }

  /// Builds the startup for a workspace window.
  interface Factory {
    LanguageStartup create(
        Path site,
        LanguageServerSession session,
        StudioPreferences preferences,
        WorkspaceEngine engines,
        Component parent,
        Consumer<String> report);
  }

  private final Path site;
  private final LanguageServerSession session;
  private final StudioPreferences preferences;
  private final WorkspaceEngine engines;
  private final Prompt prompt;
  private final Executor background;
  private final Executor foreground;
  private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
  private final Runnable unsubscribe;
  private final Runnable unsubscribeEngine;
  private volatile Phase phase = Phase.UNTRUSTED;
  private boolean askingTrust;
  private volatile boolean closed;
  private volatile List<String> startedCommand = List.of();
  private volatile WorkspaceEngine.Problem contextProblem;
  private volatile WorkspaceEngine.Problem trustSaveProblem;
  private volatile WorkspaceEngine.Problem contextSaveProblem;
  private long trustSaveRevision;
  private long contextSaveRevision;
  private volatile boolean savingPreferences;
  private volatile boolean applyingDefaults;
  private boolean defaultReadFailed;
  private StudioPreferences.SiteContext failedDefaults;
  private volatile boolean nothingStored;
  private String snapshotSummary = "Date unavailable";
  private long snapshotRequest;
  // Whether the service has ever had a context in this window. Once it has, the session hands it to
  // the next connection itself, so choosing defaults again would race with that.
  private boolean observedContext;
  private long defaultsFor = -1;
  private volatile BackgroundRead<StudioPreferences.SiteContext> defaultsRead;
  private BackgroundRead<String> snapshotRead;
  // The last context seen, so one that is only handed over again, as after a restart, is not news.
  private LanguageContext seen;
  // What a fetch stored and the service has not been told about yet. It waits here for a running
  // service, or for a choice of defaults already under way to finish.
  private StudioPreferences.SiteContext fetched;
  // Choices the user made that the engine has not answered yet. A fetch waits for them rather than
  // overrule one. Counted where the user's choices are sent, on the foreground, so nothing has to
  // be told apart from the requests this class sends itself.
  private int userRequests;
  // A fetch the engine has been asked to use and has not answered for. The session still gives the
  // files of before, and the fetch is no longer waiting, so without this there is a moment after
  // a restart when neither says what the site is about to use.
  private StudioPreferences.SiteContext sending;
  private WorkspaceEngine.Problem fetchedProblem;
  // The connection that refused the fetched files. Another engine has not refused them.
  private long fetchedProblemFor = -1;

  LanguageStartup(
      Path site,
      LanguageServerSession session,
      StudioPreferences preferences,
      WorkspaceEngine engines,
      Prompt prompt,
      Executor background,
      Executor foreground,
      Consumer<String> report) {
    this.site = site;
    this.session = session;
    this.preferences = preferences;
    this.engines = engines;
    this.prompt = prompt;
    this.background = background;
    this.foreground = foreground;
    unsubscribe = session.onChange(() -> foreground.execute(this::sessionChanged));
    unsubscribeEngine = engines.onChange(this::engineChanged);
  }

  /// The startup a workspace window uses: the window's engine, the real dialog and the event
  /// thread. Without a display nothing can ask, so the site stays untrusted until it is answered.
  static LanguageStartup forWorkspace(
      Path site,
      LanguageServerSession session,
      StudioPreferences preferences,
      WorkspaceEngine engines,
      Component parent,
      Consumer<String> report) {
    return new LanguageStartup(
        site,
        session,
        preferences,
        engines,
        (path, answer) -> {
          if (!GraphicsEnvironment.isHeadless()) answer.accept(TrustDialog.ask(parent, path));
        },
        BackgroundRead.readers(),
        SwingUtilities::invokeLater,
        report);
  }

  /// Runs once the window is up: starts a trusted site, and asks about one nobody has been asked
  /// about.
  void begin() {
    var loaded = preferences.loaded();
    if (loaded.isDone()) beginWithPreferences();
    else loaded.thenRunAsync(this::beginWithPreferences, foreground);
  }

  private void beginWithPreferences() {
    if (closed) return;
    switch (preferences.siteTrust(site)) {
      case TRUSTED -> start();
      case DECLINED -> changed();
      case UNASKED -> {
        changed();
        ask();
      }
    }
  }

  /// Asks again, for a site the user said no to or has not answered about.
  void trust() {
    if (closed || trusted()) return;
    ask();
  }

  /// Forgets the answer, so the site is asked about again when it next opens. A service this class
  /// started stops, since it ran on that answer.
  void forgetTrust() {
    if (closed) return;
    cancelDefaults();
    saveTrust(preferences.forgetSiteTrustObserved(site));
    if (session.connected() && session.command().equals(startedCommand)) session.disconnect();
    startedCommand = List.of();
    contextProblem = null;
    fetchedProblem = null;
    defaultReadFailed = false;
    failedDefaults = null;
    phase = Phase.UNTRUSTED;
    changed();
  }

  boolean trusted() {
    return preferences.siteTrust(site) == StudioPreferences.SiteTrust.TRUSTED;
  }

  Phase phase() {
    return phase;
  }

  /// Where an installed engine is looked for, for the banner that says where to put one.
  Path runtimesDirectory() {
    return preferences.runtimesDirectory();
  }

  /// Asks the user for the engine. A trusted site starts the service with it straight away.
  void chooseEngine() {
    if (!closed) engines.choose();
  }

  void restart() {
    if (closed) return;
    if (!trusted()) {
      trust();
      return;
    }
    var engine = engines.current();
    if (engine.isEmpty()) chooseEngine();
    else if (session.connected()) session.restart();
    else launch(engine.get());
  }

  /// Registers a listener for a change in what this class reports, other than the session's own.
  void onChange(Runnable listener) {
    listeners.add(listener);
  }

  void close() {
    if (closed) return;
    closed = true;
    cancelDefaults();
    if (snapshotRead != null) snapshotRead.cancel();
    unsubscribe.run();
    unsubscribeEngine.run();
  }

  private void ask() {
    // A modal dialog runs a nested event loop. The banner can enter here before it closes.
    if (closed || trusted() || askingTrust) return;
    askingTrust = true;
    prompt.ask(
        site,
        trusted -> {
          askingTrust = false;
          if (closed) return;
          saveTrust(preferences.setSiteTrustObserved(site, trusted));
          if (trusted) start();
          else changed();
        });
  }

  private void saveTrust(CompletionStage<Void> saved) {
    long revision = ++trustSaveRevision;
    saved.whenCompleteAsync(
        (nothing, failure) -> {
          if (closed || revision != trustSaveRevision) return;
          trustSaveProblem =
              failure == null
                  ? null
                  : new WorkspaceEngine.Problem(
                      "Studio couldn’t save the trust choice for " + site.getFileName() + ".",
                      "Your choice still applies in this window.",
                      LanguageConnectionPanel.failureDetails(failure),
                      "language.retry-preferences",
                      "Retry");
          changed();
        },
        foreground);
  }

  WorkspaceEngine.Problem problem() {
    if (contextProblem != null) return contextProblem;
    if (fetchedProblem != null) return fetchedProblem;
    return trustSaveProblem != null ? trustSaveProblem : contextSaveProblem;
  }

  boolean canRetryPreferences() {
    return !closed
        && !savingPreferences
        && (trustSaveProblem != null
            || contextSaveProblem != null && contextSaveProblem.actionId() != null);
  }

  void retryPreferences() {
    if (!canRetryPreferences()) return;
    long trustRevision = trustSaveRevision;
    long contextRevision = contextSaveRevision;
    savingPreferences = true;
    changed();
    preferences
        .retryPersist()
        .whenCompleteAsync(
            (nothing, failure) -> {
              if (closed) return;
              savingPreferences = false;
              if (failure == null) {
                if (trustRevision == trustSaveRevision) trustSaveProblem = null;
                if (contextRevision == contextSaveRevision
                    && contextSaveProblem != null
                    && contextSaveProblem.actionId() != null) contextSaveProblem = null;
              } else {
                if (trustRevision == trustSaveRevision && trustSaveProblem != null)
                  trustSaveProblem = updatedDetails(trustSaveProblem, failure);
                if (contextRevision == contextSaveRevision
                    && contextSaveProblem != null
                    && contextSaveProblem.actionId() != null)
                  contextSaveProblem = updatedDetails(contextSaveProblem, failure);
              }
              changed();
            },
            foreground);
  }

  private static WorkspaceEngine.Problem updatedDetails(
      WorkspaceEngine.Problem problem, Throwable failure) {
    return new WorkspaceEngine.Problem(
        problem.headline(),
        problem.reason(),
        LanguageConnectionPanel.failureDetails(failure),
        problem.actionId(),
        problem.actionLabel());
  }

  private void start() {
    var engine = engines.current();
    if (engine.isPresent()) {
      launch(engine.get());
      return;
    }
    phase = Phase.SEARCHING;
    changed();
    engines.locate();
    // A search that ended before this one could start, or found nothing, says so here.
    if (!engines.searching()) engineChanged();
  }

  /// Follows the workspace's engine: a trusted site runs the service with the engine set now.
  private void engineChanged() {
    // Forgetting trust while the search ran withdraws the permission it ran on.
    if (closed || phase == Phase.UNTRUSTED || !trusted()) return;
    var engine = engines.current();
    if (engine.isPresent()) launch(engine.get());
    else if (!engines.searching() && phase != Phase.NO_ENGINE) {
      phase = Phase.NO_ENGINE;
      changed();
    }
  }

  private void launch(Engine engine) {
    var command = List.of(engine.executable().toString(), "serve");
    if (!(session.connected() && session.command().equals(command))) {
      startedCommand = command;
      session.connect(command, site, engine.environment());
    }
    phase = Phase.RUNNING;
    changed();
  }

  private void sessionChanged() {
    if (closed) return;
    var connection = session.connectionGeneration();
    if (fetchedProblem != null && fetchedProblemFor != connection) {
      fetchedProblem = null;
      changed();
    }
    if (defaultsFor != connection) {
      cancelDefaults();
      applyingDefaults = false;
      if (contextProblem != null) {
        contextProblem = null;
        defaultReadFailed = false;
        failedDefaults = null;
        changed();
      }
    }
    var context = session.context();
    if (context.isPresent()) {
      cancelDefaults();
      observedContext = true;
      if (nothingStored || contextProblem != null) {
        nothingStored = false;
        contextProblem = null;
        defaultReadFailed = false;
        failedDefaults = null;
        changed();
      }
      noticed(context.get());
      if (fetched != null) selectFetched();
    } else if (!observedContext
        && session.connected()
        && (session.state() == LanguageServer.State.READY
            || session.state() == LanguageServer.State.PAUSED)
        && defaultsFor != connection) {
      defaultsFor = connection;
      chooseDefaults(defaultsFor);
    } else if (observedContext && fetched != null) {
      // A restarted engine that was refused the files the last one had has no context to hand
      // over, so the fetch cannot wait for one.
      selectFetched();
    }
  }

  private void noticed(LanguageContext context) {
    if (context.equals(seen)) return;
    seen = context;
    refreshSnapshotDate(context);
    if (fetchedProblem != null) {
      fetchedProblem = null;
      changed();
    }
  }

  /// Sends a choice the user made, in the engine dialog or from the toolbar, and remembers it for
  /// the site once the engine accepts it. An input the user chose is remembered even when the
  /// engine already used that file, which is how a file that follows the newest fetch is kept
  /// before the next fetch. An input left as it is keeps what was remembered for it, so a file
  /// Studio chose is never taken for the user's.
  ///
  /// The future completes after the choice is remembered, so a caller that then asks [#chosen] is
  /// told of it.
  CompletableFuture<LanguageContext> choose(
      LanguageContext.Change snapshot, LanguageContext.Change registry) {
    if (closed) return session.setContext(snapshot, registry);
    CompletableFuture<LanguageContext> sent;
    try {
      sent = session.setContext(snapshot, registry);
    } catch (RuntimeException refused) {
      return CompletableFuture.failedFuture(refused);
    }
    userRequests++;
    var result = new CompletableFuture<LanguageContext>();
    sent.whenComplete((accepted, failure) -> {
      Runnable settle =
          () -> {
            if (failure == null) result.complete(accepted);
            else result.completeExceptionally(failure);
          };
      try {
        foreground.execute(() -> {
          userRequests--;
          if (!closed) {
            if (failure == null) {
              var memory = preferences.siteContext(site).orElse(null);
              saveChoice(
                  pinned(snapshot, accepted.snapshot(), memory == null ? null : memory.snapshot()),
                  pinned(registry, accepted.registry(), memory == null ? null : memory.registry()));
            }
            // A fetch that ended meanwhile waited for this answer, refused or not.
            if (fetched != null) selectFetched();
          }
          settle.run();
        });
      } catch (RejectedExecutionException closing) {
        settle.run();
      }
    });
    return result;
  }

  /// What to remember for one input after a choice of the user's: what the engine accepted for an
  /// input the user chose or cleared, and what was remembered already for one left as it was.
  private static String pinned(
      LanguageContext.Change change, LanguageContext.Input accepted, String remembered) {
    if (change == LanguageContext.Change.KEEP) return remembered;
    return accepted == null ? null : accepted.selector();
  }

  private void saveChoice(String snapshot, String registry) {
    long revision = ++contextSaveRevision;
    try {
      preferences
          .setSiteContextObserved(site, snapshot, registry)
          .whenCompleteAsync(
              (nothing, failure) -> {
                if (closed || revision != contextSaveRevision) return;
                contextSaveProblem = failure == null ? null : contextSaveProblem(failure, true);
                changed();
              },
              foreground);
    } catch (IllegalArgumentException invalid) {
      contextSaveProblem = contextSaveProblem(invalid, false);
      changed();
    }
  }

  /// The world snapshot remembered as chosen for this site, by digest, or null. A chooser always
  /// offers it, even when it is a part of a fetch, so a remembered choice never drops out of view.
  String rememberedSnapshot() {
    var memory = preferences.siteContext(site).orElse(null);
    return memory == null || memory.snapshot() == null
        ? null
        : org.assemblyengine.studio.artifacts.SiteArtifacts.digest(memory.snapshot());
  }

  /// Whether the file in use for an input is one the user chose for this site, which a fetch leaves
  /// in place, rather than one that follows the newest fetch.
  boolean chosen(boolean snapshot) {
    var memory = preferences.siteContext(site).orElse(null);
    var remembered = memory == null ? null : snapshot ? memory.snapshot() : memory.registry();
    var current =
        session
            .context()
            .map(context -> snapshot ? context.snapshot() : context.registry())
            .map(LanguageContext.Input::selector)
            .orElse(null);
    return remembered != null && remembered.equals(current);
  }

  /// Forgets the user's choice for the inputs named, so they follow the newest fetch as on a site
  /// nobody has picked for, and uses the newest stored files for them now.
  void followNewest(boolean snapshot, boolean registry) {
    if (closed || !snapshot && !registry) return;
    var memory = preferences.siteContext(site).orElse(null);
    if (memory != null)
      saveChoice(snapshot ? null : memory.snapshot(), registry ? null : memory.registry());
    var read =
        new BackgroundRead<>(background, Duration.ofSeconds(10), () -> StoredInputs.list(site));
    read.result()
        .whenComplete((stored, failure) -> {
          // Without the list the choice is still forgotten, and the next opening follows.
          if (failure != null) return;
          try {
            foreground.execute(() ->
                fetched(
                    snapshot
                        ? stored.newestSnapshot().map(StoredInputs.Stored::digest).orElse(null)
                        : null,
                    registry
                        ? stored.newestRegistry().map(StoredInputs.Stored::digest).orElse(null)
                        : null));
          } catch (RejectedExecutionException closing) {
            // The window is closing.
          }
        });
  }

  private static StudioPreferences.SiteContext selection(LanguageContext context) {
    return new StudioPreferences.SiteContext(
        context.snapshot() == null ? null : context.snapshot().selector(),
        context.registry() == null ? null : context.registry().selector());
  }

  private static WorkspaceEngine.Problem contextSaveProblem(Throwable failure, boolean retryable) {
    return new WorkspaceEngine.Problem(
        "Studio couldn’t remember the selected world snapshot or block list.",
        "Your selection still applies in this window.",
        LanguageConnectionPanel.failureDetails(failure),
        retryable ? "language.retry-preferences" : null,
        retryable ? "Retry" : null);
  }

  boolean canRetryContext() {
    return !closed
        && contextProblem != null
        && defaultsRead == null
        && !applyingDefaults
        && defaultsFor == session.connectionGeneration()
        && EngineReadiness.accepts(session.state())
        && "language.retry-saved-files".equals(contextProblem.actionId());
  }

  void retryContext() {
    if (!canRetryContext()) return;
    if (defaultReadFailed) chooseDefaults(defaultsFor);
    else if (failedDefaults != null)
      applyDefaults(defaultsFor, failedDefaults.snapshot(), failedDefaults.registry());
  }

  /// Puts what a fetch stored to use, by the rule a site opens with: an input the user chose for
  /// this site keeps that choice, and any other follows the newest fetch. The fetch names its
  /// files, so nothing is looked for again. A service that is not running takes them when it is.
  ///
  /// @param snapshot the digest of the snapshot or manifest stored, or null when none was
  /// @param registry the digest of the registry dump stored, or null when none was
  void fetched(String snapshot, String registry) {
    if (closed || snapshot == null && registry == null) return;
    var earlier = fetched;
    fetched =
        new StudioPreferences.SiteContext(
            snapshot != null ? snapshot : earlier == null ? null : earlier.snapshot(),
            registry != null ? registry : earlier == null ? null : earlier.registry());
    selectFetched();
    // Left waiting for an engine, the fetch already changes what the site will use, which the
    // window says of its plans: there is no change of the session's to tell it.
    if (fetched != null) changed();
  }

  /// What the site uses once the fetch that waits for an engine is put to use, by the rule
  /// [#fetched(String, String)] follows: an input the user chose for this site keeps that choice,
  /// and any other follows the fetch. With no fetch waiting it is `chosen` as given.
  ///
  /// While the engine is stopped a fetch is only kept here. Without this the window would call a
  /// plan made from the earlier snapshot current and offer Apply, then call it out of date as soon
  /// as the engine started.
  ///
  /// @param chosen the world snapshot and block list chosen for the site, each null when none is
  /// @return the same with the fetched files in place. An input is null when it is not known: none
  ///   is chosen and the user remembered one, which the next engine uses only if it is still
  ///   stored.
  StudioPreferences.SiteContext afterPendingFetch(StudioPreferences.SiteContext chosen) {
    var wanted = fetched;
    // One the engine is being asked for counts until it answers. A later fetch that waits is the
    // newer word for the inputs it stored.
    if (wanted == null) wanted = sending;
    else if (sending != null)
      wanted =
          new StudioPreferences.SiteContext(
              wanted.snapshot() != null ? wanted.snapshot() : sending.snapshot(),
              wanted.registry() != null ? wanted.registry() : sending.registry());
    if (closed || wanted == null) return chosen;
    var memory = preferences.siteContext(site).orElse(null);
    return new StudioPreferences.SiteContext(
        pending(wanted.snapshot(), memory == null ? null : memory.snapshot(), chosen.snapshot()),
        pending(wanted.registry(), memory == null ? null : memory.registry(), chosen.registry()));
  }

  private static String pending(String fetched, String remembered, String current) {
    if (fetched == null) return current;
    if (current == null && remembered != null) return null;
    return follow(fetched, remembered, current);
  }

  /// Puts to use what a finished **Fetch world** stored, which may be only the snapshot when the
  /// block list was not fetched.
  void fetched(RenderBatch.Result result) {
    String snapshot = null;
    String registry = null;
    for (var child : result.children()) {
      if (child.report() == null
          || !(child.report().observation() instanceof CommandReport.Fetch fetch)
          || !fetch.stored()) continue;
      var digest = FetchTiles.digest(fetch.path());
      if (fetch.path().startsWith(".ae/registry/")) registry = digest;
      else snapshot = digest;
    }
    fetched(snapshot, registry);
  }

  private void selectFetched() {
    var wanted = fetched;
    if (closed
        || wanted == null
        || !session.connected()
        || !EngineReadiness.accepts(session.state())
        || applyingDefaults
        || userRequests > 0) return;
    var context = session.context();
    if (context.isEmpty() && !observedContext) {
      // Nothing is chosen yet, so choose again as opening the site does, with the fetch in view.
      var connection = session.connectionGeneration();
      cancelDefaults();
      defaultsFor = connection;
      chooseDefaults(connection);
      return;
    }
    // A restarted engine is choosing again what the last one had. Its answer arrives with a change
    // of the session's, and this runs again then.
    if (context.isEmpty() && session.selectingSavedInputs()) return;
    fetched = null;
    var memory = preferences.siteContext(site).orElse(null);
    var none = new StudioPreferences.SiteContext(null, null);
    var inUse = context.map(LanguageStartup::selection).orElse(none);
    // With nothing in use, the restarted engine refused the files the last one had or had none to
    // choose. The fetch is used all the same. Only after a refusal is an input the fetch did not
    // store asked for again, since with none to choose the session may still hold files of an
    // earlier connection that the user has cleared since. The input the refusal names is left
    // out, or the engine would refuse the fetched file along with it.
    var base = inUse;
    var refusal = context.isPresent() ? null : session.savedInputFailure().orElse(null);
    if (refusal != null) {
      var last = session.chosenContext().map(LanguageStartup::selection).orElse(none);
      var refused = LanguageConnectionPanel.failedInput(refusal);
      base =
          new StudioPreferences.SiteContext(
              "snapshot".equals(refused) ? null : last.snapshot(),
              "registry".equals(refused) ? null : last.registry());
    }
    var snapshot =
        wanted.snapshot() == null
            ? base.snapshot()
            : follow(
                wanted.snapshot(), memory == null ? null : memory.snapshot(), inUse.snapshot());
    var registry =
        wanted.registry() == null
            ? base.registry()
            : follow(
                wanted.registry(), memory == null ? null : memory.registry(), inUse.registry());
    if (java.util.Objects.equals(snapshot, inUse.snapshot())
        && java.util.Objects.equals(registry, inUse.registry())) return;
    long connection = session.connectionGeneration();
    sending = wanted;
    // An input kept as it is is not sent, so a choice the user makes meanwhile is not undone.
    session
        .setContext(
            java.util.Objects.equals(snapshot, inUse.snapshot())
                ? LanguageContext.Change.KEEP
                : change(snapshot),
            java.util.Objects.equals(registry, inUse.registry())
                ? LanguageContext.Change.KEEP
                : change(registry))
        .whenComplete((accepted, failure) -> finishFetched(connection, wanted, failure));
  }

  /// The file to use for one input after a fetch: the user's choice while it is the one in use,
  /// otherwise the file fetched.
  private static String follow(String fetched, String remembered, String current) {
    if (remembered != null && remembered.equals(current)) return current;
    return fetched;
  }

  private void finishFetched(
      long connection, StudioPreferences.SiteContext wanted, Throwable failure) {
    try {
      foreground.execute(() -> {
        // Answered, or never to be: the session says what is in use from here, or the fetch
        // waits again below.
        boolean waited = sending == wanted;
        if (waited) sending = null;
        if (closed) return;
        if (failure == null) {
          if (waited) changed();
          return;
        }
        if (connection != session.connectionGeneration()) {
          // The engine restarted before it answered, so the fetch goes to the next one, unless
          // a later fetch is already waiting for it.
          if (fetched == null) fetched = wanted;
          selectFetched();
          return;
        }
        var input = LanguageConnectionPanel.failedInput(failure);
        boolean registry = "registry".equals(input);
        fetchedProblemFor = connection;
        fetchedProblem =
            new WorkspaceEngine.Problem(
                input == null
                    ? "Studio couldn’t show the fetched world snapshot."
                    : LanguageConnectionPanel.describe(failure),
                "The fetched files are saved. Choose one to use it.",
                LanguageConnectionPanel.failureDetails(failure),
                registry ? "engine.change-block-list" : "engine.change-snapshot",
                Actions.get(registry ? "engine.change-block-list" : "engine.change-snapshot")
                    .name());
        changed();
      });
    } catch (RejectedExecutionException rejected) {
      // The window is closing, so there is nobody to tell.
    }
  }

  /// Chooses, for each input, the file remembered for this site if it is still stored, then the
  /// file a fetch in this window stored, else the newest one stored.
  private void chooseDefaults(long connection) {
    var wanted = fetched;
    var attempt =
        new BackgroundRead<>(
            background,
            Duration.ofSeconds(10),
            () -> {
              var stored = StoredInputs.list(site);
              var memory = preferences.siteContext(site).orElse(null);
              return new StudioPreferences.SiteContext(
                  pick(
                      memory == null ? null : memory.snapshot(),
                      wanted == null ? null : wanted.snapshot(),
                      stored.snapshots(),
                      stored.newestSnapshot()),
                  pick(
                      memory == null ? null : memory.registry(),
                      wanted == null ? null : wanted.registry(),
                      stored.registries(),
                      stored.newestRegistry()));
            });
    defaultsRead = attempt;
    if (contextProblem != null) changed();
    attempt
        .result()
        .whenComplete((selected, failure) -> {
          try {
            foreground.execute(() -> {
              if (attempt != defaultsRead) return;
              defaultsRead = null;
              if (closed || connection != session.connectionGeneration() || observedContext) return;
              if (failure != null) {
                reportDefaultsFailure(failure);
              } else {
                if (fetched == wanted) fetched = null;
                applyDefaults(connection, selected.snapshot(), selected.registry());
              }
            });
          } catch (RejectedExecutionException rejected) {
            if (attempt == defaultsRead) {
              defaultsRead = null;
              reportDefaultsFailure(failure == null ? rejected : failure);
            }
          }
        });
  }

  private void cancelDefaults() {
    var old = defaultsRead;
    defaultsRead = null;
    if (old != null) old.cancel();
  }

  private void reportDefaultsFailure(Throwable failure) {
    nothingStored = false;
    defaultReadFailed = true;
    contextProblem =
        new WorkspaceEngine.Problem(
            "Studio couldn’t look for saved world files in " + site.getFileName() + ".",
            null,
            LanguageConnectionPanel.failureDetails(failure),
            "language.retry-saved-files",
            "Retry");
    changed();
  }

  private static String pick(
      String rememberedDigest,
      String fetchedDigest,
      List<StoredInputs.Stored> stored,
      Optional<StoredInputs.Stored> newest) {
    for (var digest : java.util.Arrays.asList(rememberedDigest, fetchedDigest))
      if (digest != null && stored.stream().anyMatch(file -> file.digest().equals(digest)))
        return digest;
    return newest.map(StoredInputs.Stored::digest).orElse(null);
  }

  private void applyDefaults(long connection, String snapshot, String registry) {
    if (closed || observedContext || connection != session.connectionGeneration()) return;
    defaultReadFailed = false;
    if (snapshot == null && registry == null) {
      nothingStored = true;
      contextProblem = null;
      changed();
      return;
    }
    var selected = new StudioPreferences.SiteContext(snapshot, registry);
    applyingDefaults = true;
    if (contextProblem != null) changed();
    session
        .setContext(change(snapshot), change(registry))
        .whenComplete((accepted, failure) -> finishDefaults(connection, selected, failure));
  }

  private void finishDefaults(
      long connection, StudioPreferences.SiteContext selected, Throwable failure) {
    try {
      foreground.execute(() -> {
        if (closed || connection != session.connectionGeneration()) return;
        applyingDefaults = false;
        if (failure != null && !observedContext) {
          failedDefaults = selected;
          var input = LanguageConnectionPanel.failedInput(failure);
          contextProblem =
              new WorkspaceEngine.Problem(
                  input == null
                      ? "Studio couldn’t choose saved files for design checks."
                      : LanguageConnectionPanel.describe(failure),
                  null,
                  LanguageConnectionPanel.failureDetails(failure),
                  switch (input) {
                    case "snapshot" -> "engine.change-snapshot";
                    case "registry" -> "engine.change-block-list";
                    case null, default -> "language.retry-saved-files";
                  },
                  switch (input) {
                    case "snapshot" -> Actions.get("engine.change-snapshot").name();
                    case "registry" -> Actions.get("engine.change-block-list").name();
                    case null, default -> "Retry";
                  });
        }
        // A fetch that finished while these were sent waited for them.
        if (fetched != null) selectFetched();
        changed();
      });
    } catch (RejectedExecutionException rejected) {
      if (!closed && connection == session.connectionGeneration()) reportDefaultsFailure(rejected);
    }
  }

  private static LanguageContext.Change change(String digest) {
    return digest == null ? LanguageContext.Change.KEEP : LanguageContext.Change.select(digest);
  }

  private void changed() {
    listeners.forEach(Runnable::run);
  }

  private void refreshSnapshotDate(LanguageContext accepted) {
    long request = ++snapshotRequest;
    if (snapshotRead != null) snapshotRead.cancel();
    snapshotSummary = "Date unavailable";
    if (accepted.snapshot() == null) return;
    snapshotRead =
        new BackgroundRead<>(
            background,
            Duration.ofSeconds(10),
            () -> {
              var filename = accepted.snapshot().selector() + ".json";
              try {
                var manifest = site.resolve(".ae/manifests").resolve(filename);
                return "Whole site · " + savedDate(Files.getLastModifiedTime(manifest).toInstant());
              } catch (NoSuchFileException missingManifest) {
                var snapshot = site.resolve(".ae/snapshots").resolve(filename);
                return savedDate(Files.getLastModifiedTime(snapshot).toInstant());
              }
            });
    snapshotRead
        .result()
        .thenAcceptAsync(
            summary -> {
              if (closed || request != snapshotRequest) return;
              snapshotSummary = summary;
              changed();
            },
            foreground);
  }

  static String snapshotLabel(Instant saved) {
    return "World snapshot · " + savedDate(saved);
  }

  static String savedDate(Instant saved) {
    return ArtifactDate.fileTime(saved);
  }

  /// Whether Studio is still finding out which world snapshot the engine uses: the site's saved
  /// files are being read, or the one chosen is on its way to the engine. A site the wizard had
  /// just fetched said "No world snapshot yet" meanwhile, as if it had none.
  boolean choosingSnapshot() {
    if (closed || phase != Phase.RUNNING || session.context().isPresent()) return false;
    if (contextProblem != null || fetchedProblem != null) return false;
    // A stopped engine takes no snapshot, so nothing is on its way until it is started again.
    var state = session.state();
    if (state == LanguageServer.State.STOPPED || state == LanguageServer.State.UNAVAILABLE)
      return false;
    if (session.selectingSavedInputs()) return true;
    // A restarted engine that was refused the last one's files has none until a fetch is chosen.
    if (observedContext) return sending != null;
    return !nothingStored;
  }

  String snapshotSummary() {
    if (session.context().filter(selection -> selection.snapshot() != null).isPresent()) {
      return snapshotSummary;
    }
    return nothingStored ? "No world snapshot saved" : "No world snapshot chosen";
  }
}
