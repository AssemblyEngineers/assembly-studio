package org.assemblyengine.studio.workspace.engine;

import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.function.Supplier;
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
import org.assemblyengine.studio.settings.StudioPreferences.SiteContext;
import org.assemblyengine.studio.workspace.command.ArtifactDate;
import org.assemblyengine.studio.workspace.command.FetchedInputs;
import org.assemblyengine.studio.workspace.command.StoredInputs;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.TrustDialog;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.jspecify.annotations.Nullable;

/// Owns the workspace's site trust decision and starts its language service.
///
/// Site trust permits Studio to start `ae serve` with the [WorkspaceEngine] selection. An untrusted
/// site opens for editing only. Once the service is ready, Studio selects the saved world snapshot
/// and block list for design checks.
///
/// Startup decisions and selection updates run on the foreground executor, which is the event
/// dispatch thread in Studio. Reads of saved inputs run on the background executor.
public final class LanguageStartup {
  private static final SiteContext NO_SELECTION = new SiteContext(null, null);

  /// How far the start has got, for the banner and the status bar.
  public enum Phase {
    /// The site is not trusted, so nothing starts.
    UNTRUSTED,
    /// A trusted site is looking for the engine.
    SEARCHING,
    /// No engine was found and none has been chosen.
    NO_ENGINE,
    /// Studio has requested a connection or found a matching connection already open.
    RUNNING
  }

  private enum TrustDecision {
    UNCHECKED,
    ASKING,
    WITHHELD,
    GRANTED
  }

  /// Asks for permission to run the Engine for a site. A prompt can leave the decision pending when
  /// no dialog can be shown. Any answer arrives on the foreground executor.
  interface Prompt {
    void ask(Path site, Consumer<Boolean> answer);
  }

  /// Builds the startup for a workspace window.
  public interface Factory {
    LanguageStartup create(
        Path site,
        LanguageServerSession session,
        StudioPreferences preferences,
        WorkspaceEngine engines,
        Component parent,
        Consumer<String> report);
  }

  private final Path site;
  private SiteScope scope;
  private java.util.function.BooleanSupplier ready = () -> true;
  private final LanguageServerSession session;
  private final StudioPreferences preferences;
  private final WorkspaceEngine engines;
  private final Prompt prompt;
  private @Nullable Component trustParent;
  private final Executor background;
  private final Executor foreground;
  private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
  private final Runnable unsubscribe;
  private final Runnable unsubscribeEngine;
  private volatile Phase phase = Phase.UNTRUSTED;
  private TrustDecision trustDecision = TrustDecision.UNCHECKED;
  private Runnable onTrustGranted = () -> {};
  private volatile boolean closed;
  private volatile List<String> startedCommand = List.of();
  private volatile WorkspaceEngine.@Nullable Problem contextProblem;
  private volatile WorkspaceEngine.@Nullable Problem trustSaveProblem;
  private volatile WorkspaceEngine.@Nullable Problem contextSaveProblem;
  private long trustSaveRevision;
  private long contextSaveRevision;
  private volatile boolean savingPreferences;
  private volatile boolean applyingDefaults;
  private boolean defaultReadFailed;
  private @Nullable SiteContext failedDefaults;
  private volatile @Nullable String emptyDefaultsSummary;
  private String snapshotSummary = "Date unavailable";
  private long snapshotRequest;
  // After the first accepted context, the session restores it on reconnect. Choosing defaults
  // again would race with restoration.
  private boolean observedContext;
  private long defaultsFor = -1;
  private volatile @Nullable BackgroundRead<StoredInputs> defaultsRead;
  private CompletableFuture<Void> restoredVerification = CompletableFuture.completedFuture(null);
  private Supplier<@Nullable String> stagedSnapshot = () -> null;
  private @Nullable BackgroundRead<String> snapshotRead;
  // Remember the last accepted context so reconnecting with the same inputs skips the date read.
  private @Nullable LanguageContext seen;
  // Fetched inputs wait here until the service is ready and any default or user choice settles.
  private FetchedInputs fetched = FetchedInputs.NONE;
  // A published fetch or a later lookup takes precedence over earlier discovery for that input.
  private long snapshotDiscoveryRevision;
  private long registryDiscoveryRevision;
  // Count only explicit user choices. A fetch waits for them so it can honor any newly remembered
  // selection.
  private int userRequests;
  // Track each input independently: two fetches can be in flight together and store different
  // files. Only the newest request for an input can carry that input across a restart.
  private @Nullable SentInput sendingSnapshot;
  private @Nullable SentInput sendingRegistry;
  private WorkspaceEngine.@Nullable Problem fetchedProblem;
  // Keep a fetch failure attached to the connection that reported it.
  private long fetchedProblemFor = -1;

  private record SentInput(
      String selector, long connection, CompletableFuture<LanguageContext> answer) {
    boolean retired(long activeConnection) {
      return connection != activeConnection;
    }

    @Nullable String unaccepted() {
      return answer.state() == Future.State.SUCCESS ? null : selector;
    }
  }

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
    scope = SiteScope.legacy(site);
    this.session = session;
    this.preferences = preferences;
    this.engines = engines;
    this.prompt = prompt;
    this.background = background;
    this.foreground = foreground;
    unsubscribe = session.onChange(() -> foreground.execute(this::sessionChanged));
    unsubscribeEngine = engines.onChange(this::engineChanged);
  }

  /// Wires startup to the workspace engine and the event dispatch thread. In headless mode the
  /// trust prompt leaves the site untrusted.
  public static LanguageStartup forWorkspace(
      Path site,
      LanguageServerSession session,
      StudioPreferences preferences,
      WorkspaceEngine engines,
      Component parent,
      Consumer<String> report) {
    var startup =
        new LanguageStartup(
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
    startup.trustParent = parent;
    return startup;
  }

  boolean isWorld() {
    return scope.world() != null;
  }

  /// Bind the inspected scope before startup. A world must finish its local recovery before a trust
  /// grant, engine change or manual restart can start a worker.
  public void bindWorld(SiteScope scope, java.util.function.BooleanSupplier ready) {
    if (!scope.root().equals(site)
        || scope.inspection() == null
        || trustDecision != TrustDecision.UNCHECKED)
      throw new IllegalArgumentException("Invalid world startup: " + site);
    this.scope = scope;
    this.ready = ready;
  }

  /// Bind before startup. The service may initialize during restoration, so discovery waits for the
  /// workspace to publish saved progress. Selection asks for the current digest on the foreground
  /// executor because an operation may advance while discovery reads the files.
  public void bindSavedOperation(
      CompletableFuture<Void> restored, Supplier<@Nullable String> stagedSnapshot) {
    this.stagedSnapshot = stagedSnapshot;
    restoredVerification = restored;
    if (!restored.isDone())
      restored.whenCompleteAsync((nothing, failure) -> sessionChanged(), foreground);
  }

  /// Waits for saved preferences before deciding whether to start the service or prompt for trust.
  public void begin() {
    var loaded = preferences.loaded();
    if (loaded.isDone()) beginWithPreferences();
    else loaded.thenRunAsync(this::beginWithPreferences, foreground);
  }

  private void beginWithPreferences() {
    if (closed || !ready.getAsBoolean() || trustDecision != TrustDecision.UNCHECKED) return;
    switch (preferences.siteTrust(site)) {
      case TRUSTED -> {
        trustDecision = TrustDecision.GRANTED;
        startTrustedSite();
      }
      case DECLINED -> {
        trustDecision = TrustDecision.WITHHELD;
        changed();
      }
      case UNASKED -> ask();
    }
  }

  /// Asks again, for a site the user said no to or has not answered about.
  void trust() {
    if (closed || !ready.getAsBoolean() || trusted()) return;
    ask();
  }

  /// Clears the saved trust decision so the next window can ask again. Disconnects the session if
  /// its command matches the one startup launched under that grant.
  void forgetTrust() {
    if (closed) return;
    trustDecision = TrustDecision.WITHHELD;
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

  public boolean trusted() {
    return ready.getAsBoolean()
        && preferences.siteTrust(site) == StudioPreferences.SiteTrust.TRUSTED;
  }

  /// The workspace has processed a saved grant or returned from its own trust question.
  public boolean initialTrustGranted() {
    return !closed && trustDecision == TrustDecision.GRANTED && trusted();
  }

  /// Lets the workspace admit its own work as soon as the site is trusted.
  public void onTrustGranted(Runnable listener) {
    onTrustGranted = listener;
  }

  public Phase phase() {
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

  public void restart() {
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
  public void onChange(Runnable listener) {
    listeners.add(listener);
  }

  public void close() {
    if (closed) return;
    closed = true;
    cancelDefaults();
    if (snapshotRead != null) snapshotRead.cancel();
    unsubscribe.run();
    unsubscribeEngine.run();
  }

  private void ask() {
    if (closed || trusted() || trustDecision == TrustDecision.ASKING) return;
    // The dialog pumps the EDT. Checkpoint recovery and another Trust action can run inside it.
    trustDecision = TrustDecision.ASKING;
    changed();
    if (closed || trustDecision != TrustDecision.ASKING) return;
    if (trustParent != null && isWorld()) {
      if (!GraphicsEnvironment.isHeadless()) trustAnswered(TrustDialog.ask(trustParent, scope));
    } else prompt.ask(site, this::trustAnswered);
  }

  private void trustAnswered(boolean granted) {
    if (closed || trustDecision != TrustDecision.ASKING) return;
    trustDecision = granted ? TrustDecision.GRANTED : TrustDecision.WITHHELD;
    saveTrust(preferences.setSiteTrustObserved(site, granted));
    if (initialTrustGranted()) startTrustedSite();
    else changed();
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
                      "Studio couldn’t save the trust choice for " + scope.label() + ".",
                      "Your choice still applies in this window.",
                      WorkspaceEngine.failureDetails(failure),
                      "language.retry-preferences",
                      "Retry");
          changed();
        },
        foreground);
  }

  WorkspaceEngine.@Nullable Problem problem() {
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
        WorkspaceEngine.failureDetails(failure),
        problem.actionId(),
        problem.actionLabel());
  }

  private void startTrustedSite() {
    onTrustGranted.run();
    var engine = engines.current();
    if (engine.isPresent()) {
      launch(engine.get());
      return;
    }
    phase = Phase.SEARCHING;
    changed();
    engines.locate();
    // Discovery can finish synchronously. Read its result even if no search remains active.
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
      scope.connect(session, engine);
    }
    phase = Phase.RUNNING;
    changed();
  }

  private void sessionChanged() {
    if (closed) return;
    var connection = session.connectionGeneration();
    restoreInterruptedFetches(connection);
    clearObsoleteProblems(connection);
    var context = session.context();
    if (context.isPresent()) {
      acceptContext(context.orElseThrow());
    } else if (needsDefaults(connection)) {
      defaultsFor = connection;
      chooseDefaults(connection);
      return;
    } else if (!observedContext) {
      return;
    }
    // A restarted engine can refuse its inherited files. A waiting fetch can still be used.
    if (!fetched.empty()) selectFetched();
  }

  private void clearObsoleteProblems(long connection) {
    if (fetchedProblem != null && fetchedProblemFor != connection) {
      fetchedProblem = null;
      changed();
    }
    if (defaultsFor == connection) return;
    cancelDefaults();
    applyingDefaults = false;
    if (contextProblem != null) {
      clearContextProblem();
      changed();
    }
  }

  private boolean needsDefaults(long connection) {
    return !observedContext
        && defaultsFor != connection
        && session.connected()
        && restoredVerification.isDone()
        && userRequests == 0
        && EngineReadiness.accepts(session.state());
  }

  private void acceptContext(LanguageContext context) {
    cancelDefaults();
    observedContext = true;
    if (emptyDefaultsSummary != null || contextProblem != null) {
      emptyDefaultsSummary = null;
      clearContextProblem();
      changed();
    }
    noticed(context);
  }

  private void clearContextProblem() {
    contextProblem = null;
    defaultReadFailed = false;
    failedDefaults = null;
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

  /// Sends an explicit input choice and updates the site's in-memory preferences on acceptance.
  /// Selecting the file already in use makes it a remembered choice for later fetches. A
  /// [LanguageContext.Change#KEEP] preserves the existing preference for that input.
  ///
  /// Foreground settlement updates preferences before completing the future so callers can query
  /// [#chosen]. The future reports the engine's result. Persistence failures are reported
  /// separately. If the workspace has closed or the foreground executor rejects settlement, the
  /// caller still receives the engine's result.
  public CompletableFuture<LanguageContext> choose(
      LanguageContext.Change snapshot, LanguageContext.Change registry) {
    if (closed) return session.setContext(snapshot, registry);
    CompletableFuture<LanguageContext> sent;
    try {
      sent = session.setContext(snapshot, registry);
    } catch (RuntimeException refused) {
      return CompletableFuture.failedFuture(refused);
    }
    userRequests++;
    if (defaultsRead != null) {
      // This choice must settle before discovery can send a context behind it.
      cancelDefaults();
      defaultsFor = -1;
    }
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
            // Reconsider a waiting fetch after saving any accepted choice, even after a refusal.
            if (!fetched.empty()) selectFetched();
            else if (needsDefaults(session.connectionGeneration())) sessionChanged();
          }
          settle.run();
        });
      } catch (RejectedExecutionException closing) {
        settle.run();
      }
    });
    return result;
  }

  /// Preserves the remembered selector for KEEP. An explicit choice records the accepted selector,
  /// or clears the preference if the engine accepted no input.
  private static @Nullable String pinned(
      LanguageContext.Change change,
      LanguageContext.@Nullable Input accepted,
      @Nullable String remembered) {
    if (change == LanguageContext.Change.KEEP) return remembered;
    return accepted == null ? null : accepted.selector();
  }

  private void saveChoice(@Nullable String snapshot, @Nullable String registry) {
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
  public @Nullable String rememberedSnapshot() {
    var memory = preferences.siteContext(site).orElse(null);
    return memory == null || memory.snapshot() == null
        ? null
        : org.assemblyengine.studio.artifacts.SiteArtifacts.digest(memory.snapshot());
  }

  /// Whether the file in use for an input is one the user chose for this site, which a fetch leaves
  /// in place, rather than one that follows the newest fetch.
  public boolean chosen(boolean snapshot) {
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

  /// Clears the preference for each requested input before looking for its newest stored file.
  /// Clearing first lets future fetches follow the new preference even if the read fails.
  public void followNewest(boolean snapshot, boolean registry) {
    if (closed || !snapshot && !registry) return;
    var memory = preferences.siteContext(site).orElse(null);
    if (memory != null)
      saveChoice(snapshot ? null : memory.snapshot(), registry ? null : memory.registry());
    long snapshotRevision = snapshot ? ++snapshotDiscoveryRevision : -1;
    long registryRevision = registry ? ++registryDiscoveryRevision : -1;
    var read =
        new BackgroundRead<>(background, Duration.ofSeconds(10), () -> StoredInputs.list(scope));
    read.result()
        .thenCombine(restoredVerification, (stored, restored) -> stored)
        .thenAcceptAsync(
            stored -> publishNewest(stored, snapshotRevision, registryRevision), foreground);
  }

  private void publishNewest(StoredInputs stored, long snapshotRevision, long registryRevision) {
    if (closed) return;
    var snapshot =
        snapshotRevision == snapshotDiscoveryRevision
            ? stored
                .newestSnapshot(stagedSnapshot.get())
                .map(StoredInputs.Stored::digest)
                .orElse(null)
            : null;
    var registry =
        registryRevision == registryDiscoveryRevision
            ? stored.newestRegistry().map(StoredInputs.Stored::digest).orElse(null)
            : null;
    fetched(snapshot, registry);
  }

  private static SiteContext selection(LanguageContext context) {
    return new SiteContext(
        context.snapshot() == null ? null : context.snapshot().selector(),
        context.registry() == null ? null : context.registry().selector());
  }

  private static WorkspaceEngine.Problem contextSaveProblem(Throwable failure, boolean retryable) {
    return new WorkspaceEngine.Problem(
        "Studio couldn’t remember the selected world snapshot or block list.",
        "Your selection still applies in this window.",
        WorkspaceEngine.failureDetails(failure),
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

  /// Queues the digests reported by a fetch. Each supplied digest supersedes any queued digest for
  /// that input. An active selection that matches the user's remembered choice takes precedence
  /// when the service is ready to accept the fetch. A site choosing its initial inputs checks which
  /// files are still stored.
  ///
  /// @param snapshot the digest of the stored snapshot or manifest, or null if neither was stored
  /// @param registry the digest of the stored block list, or null if none was stored
  public void fetched(@Nullable String snapshot, @Nullable String registry) {
    if (closed || snapshot == null && registry == null) return;
    if (snapshot != null) snapshotDiscoveryRevision++;
    if (registry != null) registryDiscoveryRevision++;
    fetched = new FetchedInputs(snapshot, registry).over(fetched);
    selectFetched();
    // A queued fetch can change plan freshness before the session has an update to publish.
    if (!fetched.empty()) changed();
  }

  /// Projects the inputs for plan freshness while a fetch is queued or its reply is pending. A plan
  /// from the previous snapshot can become stale before the engine accepts the new one.
  ///
  /// @param chosen the selected world snapshot and block list, each null if none is selected
  /// @return the projected selection, or `chosen` if there is no pending fetch or startup is
  ///   closed. A fetched input remains unknown if it has a remembered choice and no current
  ///   selection, since the engine may still restore it.
  SiteContext afterPendingFetch(SiteContext chosen) {
    // A queued digest takes precedence over a request awaiting settlement for the same input.
    var inFlight =
        new FetchedInputs(
            sendingSnapshot == null ? null : sendingSnapshot.selector(),
            sendingRegistry == null ? null : sendingRegistry.selector());
    var wanted = fetched.over(inFlight);
    if (closed || wanted.empty()) return chosen;
    return wanted.projected(preferences.siteContext(site).orElse(NO_SELECTION), chosen);
  }

  private void restoreInterruptedFetches(long connection) {
    String snapshot = null;
    if (sendingSnapshot != null && sendingSnapshot.retired(connection)) {
      snapshot = sendingSnapshot.unaccepted();
      sendingSnapshot = null;
    }
    String registry = null;
    if (sendingRegistry != null && sendingRegistry.retired(connection)) {
      registry = sendingRegistry.unaccepted();
      sendingRegistry = null;
    }
    // Transfer ownership before sending to the new engine, even if the old completion is queued.
    if (snapshot != null || registry != null) {
      fetched = fetched.over(new FetchedInputs(snapshot, registry));
    }
  }

  /// Queues only the digests a finished **Fetch world** reports as stored. A partial result can
  /// supply just one input.
  public void fetched(RenderBatch.Result result) {
    String snapshot = null;
    String registry = null;
    for (var child : result.children()) {
      if (child.report() == null
          || !(child.report().observation() instanceof CommandReport.Fetch fetch)
          || !fetch.stored()) continue;
      // A stored fetch has a path.
      var path = Objects.requireNonNull(fetch.path());
      if (!path.startsWith(scope.store() + "/")) continue;
      var digest = FetchTiles.digest(path);
      if (path.startsWith(scope.store() + "/registry/")) registry = digest;
      else snapshot = digest;
    }
    fetched(snapshot, registry);
  }

  private void selectFetched() {
    if (closed) return;
    long connection = session.connectionGeneration();
    restoreInterruptedFetches(connection);
    var wanted = fetched;
    if (wanted.empty()
        || !session.connected()
        || !EngineReadiness.accepts(session.state())
        || applyingDefaults
        || userRequests > 0) return;
    var context = session.context();
    if (context.isEmpty() && !observedContext) {
      if (!restoredVerification.isDone()) return;
      // Include the fetch in initial selection so a remembered file can still take precedence.
      cancelDefaults();
      defaultsFor = connection;
      chooseDefaults(connection);
      return;
    }
    // Wait for the session to publish the outcome of restoring inputs before selecting the fetch.
    if (context.isEmpty() && session.selectingSavedInputs()) return;
    fetched = FetchedInputs.NONE;
    var memory = preferences.siteContext(site).orElse(NO_SELECTION);
    var inUse = context.map(LanguageStartup::selection).orElse(NO_SELECTION);
    var fallback = context.isPresent() ? inUse : fallbackAfterRefusal();
    var changes = wanted.changes(memory, inUse, fallback);
    if (!changes.empty()) sendFetched(connection, wanted, changes);
  }

  private SiteContext fallbackAfterRefusal() {
    // Inherited files are a fallback only after a refusal. Otherwise they may belong to a
    // connection whose inputs the user already cleared. Exclude the refused input so it cannot
    // cause the new request to fail again.
    var refusal = session.savedInputFailure().orElse(null);
    if (refusal == null) return NO_SELECTION;
    var last = session.chosenContext().map(LanguageStartup::selection).orElse(NO_SELECTION);
    var refused = LanguageConnectionPanel.failedInput(refusal);
    return new SiteContext(
        "snapshot".equals(refused) ? null : last.snapshot(),
        "registry".equals(refused) ? null : last.registry());
  }

  private void sendFetched(long connection, FetchedInputs wanted, FetchedInputs.Changes changes) {
    var answer = session.setContext(changes.snapshot(), changes.registry());
    if (wanted.snapshot() != null) {
      sendingSnapshot = new SentInput(wanted.snapshot(), connection, answer);
    }
    if (wanted.registry() != null) {
      sendingRegistry = new SentInput(wanted.registry(), connection, answer);
    }
    answer.whenComplete((accepted, failure) -> finishFetched(connection, answer, failure));
  }

  private void finishFetched(
      long connection, CompletableFuture<LanguageContext> answer, @Nullable Throwable failure) {
    try {
      foreground.execute(() -> {
        if (closed || connection != session.connectionGeneration()) return;
        boolean waited = settleFetched(answer);
        if (failure == null) {
          if (waited) changed();
          return;
        }
        reportFetchedFailure(connection, failure);
      });
    } catch (RejectedExecutionException rejected) {
      // The window is closing, so there is nobody to tell.
    }
  }

  private boolean settleFetched(CompletableFuture<LanguageContext> answer) {
    boolean snapshotSettled = sendingSnapshot != null && sendingSnapshot.answer() == answer;
    boolean registrySettled = sendingRegistry != null && sendingRegistry.answer() == answer;
    if (snapshotSettled) sendingSnapshot = null;
    if (registrySettled) sendingRegistry = null;
    return snapshotSettled || registrySettled;
  }

  private void reportFetchedFailure(long connection, Throwable failure) {
    var input = LanguageConnectionPanel.failedInput(failure);
    var action = "registry".equals(input) ? "engine.change-block-list" : "engine.change-snapshot";
    fetchedProblemFor = connection;
    fetchedProblem =
        new WorkspaceEngine.Problem(
            input == null
                ? "Studio couldn’t show the fetched world snapshot."
                : LanguageConnectionPanel.describe(failure),
            "The fetched files are saved. Choose one to use it.",
            WorkspaceEngine.failureDetails(failure),
            action,
            Actions.get(action).name());
    changed();
  }

  private void chooseDefaults(long connection) {
    var wanted = fetched;
    var attempt =
        new BackgroundRead<>(background, Duration.ofSeconds(10), () -> StoredInputs.list(scope));
    defaultsRead = attempt;
    if (contextProblem != null) changed();
    attempt
        .result()
        .whenComplete((stored, failure) -> {
          try {
            foreground.execute(() -> {
              // Cancellation can race with completion. Only the current read owns this result.
              if (attempt != defaultsRead) return;
              defaultsRead = null;
              if (closed || connection != session.connectionGeneration() || observedContext) return;
              if (failure != null) {
                reportDefaultsFailure(failure);
              } else {
                // A newer fetch still needs selecting after the defaults are applied.
                if (fetched == wanted) fetched = FetchedInputs.NONE;
                applyDiscoveredDefaults(connection, stored, wanted);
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

  /// Choose from the files still on disk. A pin or a fetch that published this input has priority
  /// over discovery. Check the staged snapshot at selection time because verification may have
  /// advanced during the disk read.
  private void applyDiscoveredDefaults(long connection, StoredInputs stored, FetchedInputs wanted) {
    var memory = preferences.siteContext(site).orElse(NO_SELECTION);
    var snapshot =
        pick(
            memory.snapshot(),
            wanted.snapshot(),
            stored.snapshots(),
            stored.newestSnapshot(stagedSnapshot.get()));
    var registry =
        pick(memory.registry(), wanted.registry(), stored.registries(), stored.newestRegistry());
    if (snapshot != null || registry != null) {
      applyDefaults(connection, snapshot, registry);
    } else {
      defaultReadFailed = false;
      contextProblem = null;
      emptyDefaultsSummary =
          stored.snapshots().isEmpty() ? "No world snapshot saved" : "No world snapshot chosen";
      changed();
    }
  }

  private void cancelDefaults() {
    var old = defaultsRead;
    defaultsRead = null;
    if (old != null) old.cancel();
  }

  private void reportDefaultsFailure(Throwable failure) {
    emptyDefaultsSummary = null;
    defaultReadFailed = true;
    contextProblem =
        new WorkspaceEngine.Problem(
            "Studio couldn’t look for saved world files in " + scope.label() + ".",
            null,
            WorkspaceEngine.failureDetails(failure),
            "language.retry-saved-files",
            "Retry");
    changed();
  }

  private static @Nullable String pick(
      @Nullable String rememberedDigest,
      @Nullable String fetchedDigest,
      List<StoredInputs.Stored> stored,
      Optional<StoredInputs.Stored> newest) {
    for (var digest : java.util.Arrays.asList(rememberedDigest, fetchedDigest))
      if (digest != null && stored.stream().anyMatch(file -> file.digest().equals(digest)))
        return digest;
    return newest.map(StoredInputs.Stored::digest).orElse(null);
  }

  private void applyDefaults(
      long connection, @Nullable String snapshot, @Nullable String registry) {
    if (closed || observedContext || connection != session.connectionGeneration()) return;
    defaultReadFailed = false;
    var selected = new SiteContext(snapshot, registry);
    applyingDefaults = true;
    if (contextProblem != null) changed();
    session
        .setContext(change(snapshot), change(registry))
        .whenComplete((accepted, failure) -> finishDefaults(connection, selected, failure));
  }

  private void finishDefaults(long connection, SiteContext selected, @Nullable Throwable failure) {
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
                  WorkspaceEngine.failureDetails(failure),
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
        // Resume any fetch that arrived while the engine was choosing defaults.
        if (!fetched.empty()) selectFetched();
        changed();
      });
    } catch (RejectedExecutionException rejected) {
      if (!closed && connection == session.connectionGeneration()) reportDefaultsFailure(rejected);
    }
  }

  private static LanguageContext.Change change(@Nullable String digest) {
    return digest == null ? LanguageContext.Change.KEEP : LanguageContext.Change.select(digest);
  }

  private void changed() {
    listeners.forEach(Runnable::run);
  }

  private void refreshSnapshotDate(LanguageContext accepted) {
    long request = ++snapshotRequest;
    if (snapshotRead != null) snapshotRead.cancel();
    snapshotSummary = "Date unavailable";
    var used = accepted.snapshot();
    if (used == null) return;
    snapshotRead =
        new BackgroundRead<>(
            background,
            Duration.ofSeconds(10),
            () -> {
              var filename = used.selector() + ".json";
              try {
                var manifest = site.resolve(scope.store() + "/manifests").resolve(filename);
                return scope.wholeSnapshotLabel()
                    + " · "
                    + savedDate(Files.getLastModifiedTime(manifest).toInstant());
              } catch (NoSuchFileException missingManifest) {
                var snapshot = site.resolve(scope.store() + "/snapshots").resolve(filename);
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

  /// Whether the UI should show snapshot selection in progress. Reading saved inputs or waiting for
  /// the engine can leave the current snapshot unknown even when a file is already stored.
  public boolean choosingSnapshot() {
    if (closed || phase != Phase.RUNNING || session.context().isPresent()) return false;
    if (contextProblem != null || fetchedProblem != null) return false;
    // A stopped engine takes no snapshot, so nothing is on its way until it is started again.
    var state = session.state();
    if (state == LanguageServer.State.STOPPED || state == LanguageServer.State.UNAVAILABLE)
      return false;
    if (session.selectingSavedInputs()) return true;
    // A restarted engine that was refused the last one's files has none until a fetch is chosen.
    if (observedContext) return sendingSnapshot != null || sendingRegistry != null;
    return emptyDefaultsSummary == null;
  }

  public String snapshotSummary() {
    if (session.context().filter(selection -> selection.snapshot() != null).isPresent()) {
      return snapshotSummary;
    }
    var empty = emptyDefaultsSummary;
    return empty == null ? "No world snapshot chosen" : empty;
  }
}
