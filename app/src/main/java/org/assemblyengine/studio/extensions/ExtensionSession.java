package org.assemblyengine.studio.extensions;

import java.io.IOException;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchService;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.StudioModule;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.extensions.ExtensionCalls.Notice;
import org.assemblyengine.studio.extensions.ExtensionConsent.LoadDecision;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.jspecify.annotations.Nullable;

/// Owns the consented Studio parts of one open site, separately from its language service. Disk
/// verification runs in the background; module startup, shutdown and contributions use the EDT. A
/// module's place is a required module before the one that requires it, then by component id,
/// whenever it loads. A world lock change retires its offers and modules before another check.
public final class ExtensionSession implements AutoCloseable {
  private final Path site;
  private final WorldInspection.@Nullable World world;
  private final @Nullable LanguageServer language;
  private final Path cache;
  private final ExtensionConsent consent;
  private final Path stateDirectory;
  private ExtensionRecovery recovery;
  private @Nullable ExtensionWatchdog watchdog;
  // Given by start(Host). The constructor that takes a host sets it early.
  private @Nullable Host host;
  private final LoadPrompt prompt;
  private final Consumer<Notice> notice;
  private final Consumer<Notice> invalidated;
  private final List<Notice> loadNotices = new ArrayList<>();
  private final List<LoadAttempt> attempts = new ArrayList<>();
  private final List<Runnable> availabilityListeners = new ArrayList<>();
  private final ExecutorService io = Executors.newVirtualThreadPerTaskExecutor();
  // In the order of their places.
  private final List<Loaded> loaded = new ArrayList<>();
  // Both on the EDT.
  private final Deque<Runnable> questions = new ArrayDeque<>();
  private boolean asking;
  // One object for the life of the session, which is how consent knows this window's offers.
  private final Executor asker = this::queueQuestion;
  private final CompletableFuture<Void> ready = new CompletableFuture<>();
  private volatile @Nullable WatchService watcher;
  private volatile boolean closed;
  private boolean started;
  private boolean stale;
  private boolean checkIncomplete;
  private volatile Check current = new Check(false);
  private int lifecycleDepth;
  private @Nullable Check deferred;

  /// Identity for one lock check, including prompts or saved answers that arrive after it. Only the
  /// fingerprint is shared with the watcher. The remaining state belongs to the EDT.
  private static final class Check {
    final boolean retried;
    volatile @Nullable Optional<String> fingerprint;
    final CompletableFuture<Void> obsolete = new CompletableFuture<>();
    @Nullable Future<?> work;
    @Nullable Long connection;
    boolean checking = true;
    boolean retryable;
    volatile boolean retryOnly;

    Check(boolean retried) {
      this.retried = retried;
    }
  }

  /// A session whose host arrives with `start(Host)`, once every place a module mounts into exists.
  public ExtensionSession(
      Path site,
      Path stateDirectory,
      BiPredicate<String, String> prompt,
      Consumer<Notice> notice,
      Consumer<Notice> invalidated) {
    this(site, stateDirectory, LoadPrompt.onReturn(prompt), notice, invalidated);
  }

  /// As the constructor above, for a prompt that says what was chosen before it returns.
  public ExtensionSession(
      Path site,
      Path stateDirectory,
      LoadPrompt prompt,
      Consumer<Notice> notice,
      Consumer<Notice> invalidated) {
    this(site, null, null, stateDirectory, prompt, notice, invalidated);
  }

  public ExtensionSession(
      Path site,
      WorldInspection.@Nullable World world,
      Path stateDirectory,
      LoadPrompt prompt,
      Consumer<Notice> notice,
      Consumer<Notice> invalidated) {
    this(site, world, null, stateDirectory, prompt, notice, invalidated);
  }

  public ExtensionSession(
      Path site,
      WorldInspection.@Nullable World world,
      @Nullable LanguageServer language,
      Path stateDirectory,
      LoadPrompt prompt,
      Consumer<Notice> notice,
      Consumer<Notice> invalidated) {
    this(
        site,
        world,
        language,
        stateDirectory,
        null,
        prompt,
        notice,
        invalidated,
        new ExtensionConsent(stateDirectory.resolve("extension-consent")));
  }

  /// Kept, with `start()`, for an extension's host test until it moves to `start(Host)`.
  public ExtensionSession(
      Path site,
      Path stateDirectory,
      Host host,
      BiPredicate<String, String> prompt,
      Consumer<Notice> notice,
      Consumer<Notice> invalidated) {
    this(
        site,
        stateDirectory,
        Objects.requireNonNull(host),
        LoadPrompt.onReturn(prompt),
        notice,
        invalidated,
        new ExtensionConsent(stateDirectory.resolve("extension-consent")));
  }

  ExtensionSession(
      Path site,
      Path stateDirectory,
      @Nullable Host host,
      BiPredicate<String, String> prompt,
      Consumer<Notice> notice,
      Consumer<Notice> invalidated,
      ExtensionConsent consent) {
    this(site, stateDirectory, host, LoadPrompt.onReturn(prompt), notice, invalidated, consent);
  }

  ExtensionSession(
      Path site,
      Path stateDirectory,
      @Nullable Host host,
      LoadPrompt prompt,
      Consumer<Notice> notice,
      Consumer<Notice> invalidated,
      ExtensionConsent consent) {
    this(site, null, null, stateDirectory, host, prompt, notice, invalidated, consent);
  }

  private ExtensionSession(
      Path site,
      WorldInspection.@Nullable World world,
      @Nullable LanguageServer language,
      Path stateDirectory,
      @Nullable Host host,
      LoadPrompt prompt,
      Consumer<Notice> notice,
      Consumer<Notice> invalidated,
      ExtensionConsent consent) {
    this.site = site.toAbsolutePath().normalize();
    this.world = world;
    this.language = language;
    if (world != null && !world.format().root().equals(this.site))
      throw new IllegalArgumentException("Inspection belongs to another root.");
    this.stateDirectory = stateDirectory;
    this.recovery = new ExtensionRecovery(stateDirectory, List::of);
    this.cache = stateDirectory.resolve("cache/studio-modules");
    this.consent = consent;
    this.host = host;
    this.prompt = prompt;
    this.notice = notice;
    this.invalidated = invalidated;
  }

  /// The per-site application adapter, invoked only on the EDT. Context creation binds services
  /// before module startup; mounting and removal own the visible registry entries.
  public interface Host {
    ModuleContext createContext(String componentId);

    void started(LoadedModule module);

    void stopped(LoadedModule module);

    void loadNotices(List<Notice> notices);
  }

  /// The supplier returns an immutable, already captured snapshot without accessing Swing.
  public void recoveryCopies(java.util.function.Supplier<List<ExtensionRecovery.Copy>> snapshots) {
    edt();
    recovery = new ExtensionRecovery(stateDirectory, snapshots);
  }

  /// Disables this fingerprint for future loads. Started modules keep their site lifetime.
  public CompletableFuture<Void> disable(String fingerprint) {
    return consent.disable(fingerprint);
  }

  public record RememberedDecision(
      String name, String fingerprint, boolean allowed, boolean loaded) {}

  public CompletableFuture<List<RememberedDecision>> rememberedDecisions() {
    edt();
    var active =
        loaded.stream()
            .map(module -> module.runtime().identity().fingerprint())
            .collect(Collectors.toSet());
    return CompletableFuture.supplyAsync(
        () ->
            consent.remembered().stream()
                .map(decision ->
                    new RememberedDecision(
                        decision.name(),
                        decision.fingerprint(),
                        decision.allowed(),
                        active.contains(decision.fingerprint())))
                .toList(),
        io);
  }

  /// Clears the saved permission and retires pending load decisions for this fingerprint.
  public CompletableFuture<Void> forgetDecision(String fingerprint) {
    return consent.forget(fingerprint);
  }

  /// Starts once after the site's window exists, so a consent question has a visible owner. No
  /// module loads before this: the host's places must all exist when the first one mounts.
  public void start(Host host) {
    edt();
    Objects.requireNonNull(host);
    if (this.host != null && this.host != host)
      throw new IllegalStateException("This extension session already has a host");
    this.host = host;
    start();
  }

  /// Starts with the host given to the constructor. Kept for an extension's host test.
  public void start() {
    edt();
    if (host == null) throw new IllegalStateException("Start the extension session with its host");
    if (closed || started) return;
    started = true;
    watchdog = new ExtensionWatchdog(Thread.currentThread(), stall -> recovery.stalled(stall));
    watchdog.start();
    io.execute(this::readAndWatch);
  }

  /// Completes when initial verification and load decisions finish, or when the session closes.
  public CompletableFuture<Void> ready() {
    return ready.copy();
  }

  public enum Recovery {
    FORGET_DECISION,
    REOPEN_SITE,
    REVIEW_NOTICE
  }

  /// The name is present only when the session verified the Studio module's identity.
  public record UnavailableExtension(Optional<String> name, Recovery recovery) {}

  public record Availability(boolean checking, List<UnavailableExtension> unavailable) {
    public Availability {
      unavailable = List.copyOf(unavailable);
    }
  }

  /// Reports what happened in this site, using the original load decisions without rereading them.
  public Availability availability() {
    edt();
    if (closed) return new Availability(false, List.of());
    if (stale)
      return new Availability(
          false, List.of(new UnavailableExtension(Optional.empty(), Recovery.REOPEN_SITE)));
    if (current.checking) return new Availability(true, List.of());
    var unavailable = new ArrayList<UnavailableExtension>();
    var active =
        loaded.stream()
            .map(module -> module.runtime().identity().name())
            .collect(Collectors.toSet());
    attempts.stream()
        .filter(attempt -> !active.contains(attempt.name()))
        .map(LoadAttempt::unavailable)
        .forEach(unavailable::add);
    if (checkIncomplete)
      unavailable.add(new UnavailableExtension(Optional.empty(), Recovery.REVIEW_NOTICE));
    return new Availability(false, unavailable);
  }

  /// Observes availability on the EDT for the lifetime of this site.
  public void onAvailabilityChanged(Runnable listener) {
    edt();
    if (closed) return;
    availabilityListeners.add(listener);
  }

  private void availabilityChanged() {
    for (var listener : List.copyOf(availabilityListeners)) listener.run();
  }

  private void checksFinished(Check check) {
    if (!active(check)) return;
    check.checking = false;
    ready.complete(null);
    availabilityChanged();
  }

  public boolean canRetry() {
    edt();
    return live() && current.retryable;
  }

  /// A retry starts with a fresh lock and a fresh connection, never a cached verdict.
  public void retry() {
    if (canRetry()) reload(false);
  }

  /// A restart while a question is open retires that offer before its answer can start code.
  public void connectionChanged() {
    edt();
    if (live() && current.checking) connected(current);
  }

  /// The started modules and their live, application-owned contribution contexts.
  public List<LoadedModule> loadedModules() {
    edt();
    return loaded.stream().map(Loaded::view).toList();
  }

  /// Identifies a started module without exposing its class loader or implementation to UI
  /// adapters.
  ///
  /// @param place where its contributions stand among the other modules', whenever it started
  public record LoadedModule(String name, String fingerprint, int place, ModuleContext context) {}

  private record LoadAttempt(
      String name,
      LoadDecision decision,
      CompletableFuture<Boolean> answer,
      Registration retirement) {
    UnavailableExtension unavailable() {
      return new UnavailableExtension(Optional.of(name), recovery());
    }

    private Recovery recovery() {
      // A newer decision can come from another site. Retirement alone says nothing about
      // which permission will be saved the next time this site opens.
      if (!decision.current()) return Recovery.REOPEN_SITE;
      if (!answer.isCompletedExceptionally() && Boolean.FALSE.equals(answer.getNow(null)))
        return Recovery.FORGET_DECISION;
      return Recovery.REVIEW_NOTICE;
    }
  }

  private record ModuleRuntime(
      ModuleClassLoader loader, ExtensionWatchdog.Identity identity, Registration reporter) {}

  private record Loaded(
      ModuleRuntime runtime, StudioModule module, int place, ModuleContext context) {
    LoadedModule view() {
      return new LoadedModule(
          runtime.identity().name(), runtime.identity().fingerprint(), place, context);
    }
  }

  private void readAndWatch() {
    try (WatchService watch = site.getFileSystem().newWatchService()) {
      watcher = watch;
      if (closed) return;
      site.register(
          watch,
          StandardWatchEventKinds.ENTRY_CREATE,
          StandardWatchEventKinds.ENTRY_DELETE,
          StandardWatchEventKinds.ENTRY_MODIFY);
      SwingUtilities.invokeLater(() -> verify(current));
      while (!closed) {
        var key = watch.take();
        boolean relevant =
            key.pollEvents().stream()
                .anyMatch(event ->
                    event.kind() == StandardWatchEventKinds.OVERFLOW
                        || Path.of(world == null ? "ae.lock" : "world.lock")
                            .equals(event.context()));
        if (!key.reset()) throw new IOException("The site directory is no longer watched");
        if (relevant) checkForChange();
      }
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
    } catch (ClosedWatchServiceException stopped) {
      if (!closed) SwingUtilities.invokeLater(() -> watchFailed(stopped));
    } catch (IOException | RuntimeException failure) {
      SwingUtilities.invokeLater(() -> watchFailed(failure));
    } finally {
      watcher = null;
    }
  }

  private void checkForChange() {
    var check = current;
    if (!sameLock(check)) reportChange(check);
  }

  private boolean sameLock(Check check) {
    var expected = check.fingerprint;
    try {
      return expected != null && expected.equals(LockedModules.lockFingerprint(site, world));
    } catch (IOException | RuntimeException failure) {
      // A temporarily unreadable lock cannot vouch for the current modules.
      return false;
    }
  }

  private void reportChange(Check check) {
    // An approved start may already be waiting on the EDT. Revoke its authority before posting
    // the cleanup, even when a dialog or other work prevents the EDT from running immediately.
    if (check.retryOnly || !check.obsolete.complete(null)) return;
    SwingUtilities.invokeLater(() -> {
      if (live() && current == check && !check.retryOnly) lockChanged();
    });
  }

  private void verify(Check check) {
    if (!active(check)) return;
    check.work = io.submit(() -> read(check));
  }

  private void read(Check check) {
    try {
      var snapshot = LockedModules.read(site, cache, world);
      check.fingerprint = snapshot.lockFingerprint();
      var answer = compatibility(snapshot);
      // A watcher event can arrive after a reply. Check the actual bytes before asking for
      // consent, including for a saved decision.
      boolean same = sameLock(check);
      SwingUtilities.invokeLater(() -> {
        if (!active(check)) return;
        if (!same) lockChanged();
        else accept(check, snapshot, answer);
      });
    } catch (InterruptedException cancelled) {
      Thread.currentThread().interrupt();
    } catch (IOException | RuntimeException failure) {
      SwingUtilities.invokeLater(() -> {
        if (!active(check)) return;
        if (world != null) unavailable(check, List.of());
        else {
          checkIncomplete = true;
          host()
              .loadNotices(
                  List.of(
                      new Notice(
                          "Studio couldn’t check this site’s extensions. Close and reopen the site after correcting the problem.",
                          ExtensionCalls.details(failure))));
          checksFinished(check);
        }
      });
    }
  }

  private ComponentCompatibility.Answer compatibility(LockedModules.Snapshot snapshot)
      throws InterruptedException {
    if (world == null && snapshot.versioned())
      return new ComponentCompatibility.Answer(
          ComponentCompatibility.State.REFUSED,
          Set.of(),
          List.of(
              new Notice(
                  "Studio can’t check extension versions for this site. Convert it to a world before using these extensions.",
                  null)),
          -1);
    if (world == null || (snapshot.components().isEmpty() && !snapshot.malformed()))
      return new ComponentCompatibility.Answer(
          ComponentCompatibility.State.COMPATIBLE, Set.of(), List.of(), -1);
    if (language == null) return ComponentCompatibility.Answer.unavailable();
    return ComponentCompatibility.ask(
        language, snapshot.lockFingerprint().orElseThrow(), snapshot.components());
  }

  // Only start() leads here, and it refuses to run without a host.
  private Host host() {
    return Objects.requireNonNull(host);
  }

  private void accept(
      Check check, LockedModules.Snapshot snapshot, ComponentCompatibility.Answer answer) {
    if (answer.connection() >= 0
        && language != null
        && !ComponentCompatibility.current(language, answer.connection())) {
      unavailable(check, List.of());
      return;
    }
    switch (answer.state()) {
      case CHANGED -> {
        changedDuringCheck(check);
        return;
      }
      case UNAVAILABLE -> {
        unavailable(check, answer.notices());
        return;
      }
      case COMPATIBLE, REFUSED -> {
        if (snapshot.malformed() && answer.state() == ComponentCompatibility.State.COMPATIBLE) {
          unavailable(check, List.of());
          return;
        }
        if (answer.connection() >= 0) {
          check.connection = answer.connection();
        }
      }
    }
    loadNotices.addAll(answer.notices());
    if (answer.state() == ComponentCompatibility.State.COMPATIBLE) {
      snapshot
          .failures()
          .forEach((name, failure) -> {
            if (!answer.blocked().contains(name)) loadNotices.add(failure);
          });
    }
    checkIncomplete = !loadNotices.isEmpty();
    host().loadNotices(List.copyOf(loadNotices));
    if (!active(check)) return;
    if (answer.state() == ComponentCompatibility.State.REFUSED) {
      checksFinished(check);
      return;
    }
    var eligible =
        snapshot.modules().stream()
            .filter(module -> !answer.blocked().contains(module.name()))
            .toList();
    requestFrom(check, eligible, new ArrayList<>());
  }

  private void unavailable(Check check, List<Notice> findings) {
    if (!active(check)) return;
    check.retryable = true;
    checkIncomplete = true;
    loadNotices.clear();
    loadNotices.addAll(findings);
    loadNotices.add(
        new Notice(
            "Studio couldn’t check this world’s extensions. Check the engine and retry.",
            null,
            "extensions.retry",
            null));
    host().loadNotices(List.copyOf(loadNotices));
    checksFinished(check);
  }

  // Each module is looked up after the one before it, without waiting for that one's answer. A
  // saved answer then loads at once, and questions still reach this window in module order.
  // This window offers to ask even where another has the same question: the first to get to it
  // asks, and one is left to ask if that window goes away.
  private void requestFrom(
      Check check, List<LockedModules.Module> modules, List<CompletableFuture<Void>> settled) {
    if (!active(check) || !connected(check)) return;
    int place = settled.size();
    if (place == modules.size()) {
      CompletableFuture.allOf(settled.toArray(CompletableFuture<?>[]::new))
          .whenComplete((unused, failure) -> checksFinished(check));
      return;
    }
    var module = modules.get(place);
    LoadDecision decision = consent.request(module.name(), module.fingerprint(), prompt, asker);
    settled.add(requestLoad(check, module, place, decision));
    decision
        .lookedUp()
        .whenComplete((unused, failure) ->
            SwingUtilities.invokeLater(() -> requestFrom(check, modules, settled)));
  }

  private CompletableFuture<Void> requestLoad(
      Check check, LockedModules.Module module, int place, LoadDecision decision) {
    var answer = decision.answer();
    var retirement = decision.onRetired(this::availabilityChanged);
    attempts.add(new LoadAttempt(module.name(), decision, answer, retirement));
    var settled = new CompletableFuture<Void>();
    // A saved choice or a long-lived prompt can outlast the lock. Check again before giving
    // the EDT permission to construct a class loader, even if the watcher has not fired yet.
    var verified =
        world == null
            ? answer
            : answer.thenApplyAsync(
                allowed -> {
                  if (allowed && !sameLock(check)) {
                    reportChange(check);
                    return false;
                  }
                  return allowed;
                },
                io);
    verified.whenComplete((allowed, failure) ->
        SwingUtilities.invokeLater(() -> {
          try {
            if (mayLoad(check, decision))
              finishLoad(check, module, place, decision, allowed, failure);
          } finally {
            settled.complete(null);
          }
        }));
    return settled;
  }

  // Keeps this window to one open question of its own. A dialog pumps events, so a later question
  // arrives while an earlier one is still open and waits here, until the earlier call returns. That
  // can be after its choice, when another window has opened a dialog in the meantime.
  private void queueQuestion(Runnable question) {
    SwingUtilities.invokeLater(() -> {
      questions.add(question);
      if (asking) return;
      asking = true;
      try {
        while (!questions.isEmpty()) questions.remove().run();
      } finally {
        asking = false;
      }
    });
  }

  private void finishLoad(
      Check check,
      LockedModules.Module module,
      int place,
      LoadDecision decision,
      Boolean allowed,
      @Nullable Throwable failure) {
    if (failure != null) {
      loadNotices.add(
          new Notice(
              "Studio couldn’t read or save your choice, so it didn’t load " + module.name() + ".",
              "Fingerprint: " + module.fingerprint() + "\n" + ExtensionCalls.details(failure)));
      host().loadNotices(List.copyOf(loadNotices));
    } else if (allowed) {
      load(check, module, place, decision);
    }
  }

  private void load(Check check, LockedModules.Module prepared, int place, LoadDecision decision) {
    lifecycleDepth++;
    try {
      startCandidate(check, prepared, place, decision);
    } finally {
      leaveLifecycle();
    }
  }

  private void startCandidate(
      Check check, LockedModules.Module prepared, int place, LoadDecision decision) {
    ModuleRuntime runtime = registerRuntime(prepared);
    ModuleContext context = null;
    Loaded candidate = null;
    boolean published = false;
    try {
      context = host().createContext(prepared.name());
      if (!mayLoad(check, decision)) return;
      Class<? extends StudioModule> entry =
          Class.forName(prepared.entry(), true, runtime.loader()).asSubclass(StudioModule.class);
      if (!mayLoad(check, decision)) return;
      var starting = new Loaded(runtime, entry.getConstructor().newInstance(), place, context);
      candidate = starting;
      // Module code can pump a nested EDT loop. This call owns rollback until publication.
      if (!mayLoad(check, decision)) return;
      if (!startModule(starting) || !mayLoad(check, decision)) return;
      host().started(starting.view());
      if (mayLoad(check, decision)) published = decision.publish(() -> insert(starting));
    } catch (Throwable failure) {
      ExtensionCalls.report(prepared.name(), "Studio module construction", failure);
    } finally {
      if (!published) {
        if (candidate == null) releaseResources(runtime, context);
        else stop(candidate);
      }
    }
  }

  private void insert(Loaded module) {
    int at = loaded.size();
    while (at > 0 && loaded.get(at - 1).place() > module.place()) at--;
    loaded.add(at, module);
  }

  private boolean mayLoad(Check check, LoadDecision decision) {
    return active(check) && connected(check) && decision.current();
  }

  private boolean active(Check check) {
    return live() && current == check && !check.obsolete.isDone();
  }

  /// A watcher can revoke the current lock while the EDT is busy.
  CompletableFuture<Void> lockObsolete() {
    return current.obsolete.copy();
  }

  private boolean connected(Check check) {
    var connection = check.connection;
    if (connection == null) return true;
    if (language != null && ComponentCompatibility.current(language, connection)) return true;
    var replacement = retire(false);
    replacement.fingerprint = check.fingerprint;
    unavailable(replacement, List.of());
    return false;
  }

  private boolean live() {
    return !closed && !stale;
  }

  private ModuleRuntime registerRuntime(LockedModules.Module prepared) {
    ModuleClassLoader loader = new ModuleClassLoader(prepared.entries());
    var identity =
        new ExtensionWatchdog.Identity(
            prepared.name(),
            prepared.fingerprint(),
            loader.getName(),
            prepared.entries().keySet().stream()
                .filter(name -> name.endsWith(".class"))
                .map(name -> name.substring(0, name.length() - 6).replace('/', '.'))
                .collect(Collectors.toUnmodifiableSet()));
    // Attribute failures and stalls before running class initializers or module code.
    Objects.requireNonNull(watchdog).add(identity);
    ExtensionCalls.loaded(identity);
    return new ModuleRuntime(loader, identity, ExtensionCalls.listen(prepared.name(), notice));
  }

  private static boolean startModule(Loaded candidate) {
    return ExtensionCalls.call(
        candidate.runtime().identity().name(),
        "Studio module startup",
        () -> {
          candidate.module().start(candidate.context());
          return true;
        },
        () -> false);
  }

  private void releaseResources(ModuleRuntime runtime, @Nullable ModuleContext context) {
    String name = runtime.identity().name();
    try {
      if (context != null && !context.isClosed())
        ExtensionCalls.run(name, "Extension cleanup", context::close);
    } finally {
      runtime.loader().close();
      // registerRuntime added this runtime to the watchdog that start() made.
      Objects.requireNonNull(watchdog).remove(runtime.identity());
      ExtensionCalls.unloaded(runtime.identity());
      ExtensionCalls.run(name, "Reporter cleanup", runtime.reporter()::close);
    }
  }

  private void lockChanged() {
    if (world != null) {
      if (current.checking && current.connection == null) changedDuringCheck(current);
      else reload(false);
      return;
    }
    invalidate(
        new Notice(
            "The site’s ae.lock changed, so Studio turned off its extensions. Close and reopen the site to load the current extensions.",
            null));
  }

  private void changedDuringCheck(Check check) {
    if (!check.retried) {
      reload(true);
      return;
    }
    var stopped = retire(false);
    stopped.retryOnly = true;
    unavailable(stopped, List.of());
  }

  private void reload(boolean retried) {
    var next = retire(retried);
    if (!active(next)) return;
    host().loadNotices(List.of());
    availabilityChanged();
    if (!active(next)) return;
    // A module can pump the event loop while it starts or closes. Roll back that candidate
    // before letting the replacement mount contributions into the same places.
    if (lifecycleDepth == 0) verify(next);
    else deferred = next;
  }

  private Check retire(boolean retried) {
    var previous = current;
    var next = new Check(retried);
    current = next;
    if (previous.work != null) previous.work.cancel(true);
    clearAttempts();
    loadNotices.clear();
    checkIncomplete = false;
    closeModules();
    return next;
  }

  private void leaveLifecycle() {
    lifecycleDepth--;
    if (lifecycleDepth == 0 && deferred != null) {
      var next = deferred;
      deferred = null;
      verify(next);
    }
  }

  private void watchFailed(Throwable failure) {
    invalidate(
        new Notice(
            "Studio can’t detect changes to this site’s extensions, so it turned them off. Close and reopen the site to load them.",
            ExtensionCalls.details(failure)));
  }

  private void invalidate(Notice problem) {
    if (!live()) return;
    stale = true;
    if (current.work != null) current.work.cancel(true);
    clearAttempts();
    closeModules();
    invalidated.accept(problem);
    ready.complete(null);
    availabilityChanged();
  }

  // A site can close or change while its question is queued or pumping a nested event loop.
  // Withdrawing lets another site still ask about these bytes.
  private void clearAttempts() {
    for (var attempt : attempts) {
      attempt.decision().withdraw(asker);
      attempt.retirement().close();
    }
    attempts.clear();
  }

  private void closeModules() {
    // Shutdown can also pump events. Transfer ownership before calling out to the module.
    lifecycleDepth++;
    try {
      while (!loaded.isEmpty()) stop(loaded.removeLast());
    } finally {
      leaveLifecycle();
    }
  }

  private void stop(Loaded module) {
    ModuleRuntime runtime = module.runtime();
    String name = runtime.identity().name();
    try {
      // Remove registry entries before shutdown, while the context can release its resources.
      ExtensionCalls.run(name, "Contribution removal", () -> host().stopped(module.view()));
      ExtensionCalls.run(name, "Studio module shutdown", module.module()::close);
    } finally {
      releaseResources(runtime, module.context());
    }
  }

  @Override
  public void close() {
    edt();
    if (closed) return;
    closed = true;
    if (current.work != null) current.work.cancel(true);
    availabilityListeners.clear();
    clearAttempts();
    closeModules();
    if (watchdog != null) watchdog.close();
    io.shutdownNow();
    WatchService watch = watcher;
    if (watch != null) {
      try {
        watch.close();
      } catch (IOException failure) {
        System.getLogger(ExtensionSession.class.getName())
            .log(
                System.Logger.Level.WARNING, "Could not close the extension lock watcher", failure);
      }
    }
    ready.complete(null);
  }

  private static void edt() {
    if (!SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Studio modules belong on the EDT");
  }
}
