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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.StudioModule;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.extensions.ExtensionCalls.Notice;
import org.assemblyengine.studio.extensions.ExtensionConsent.LoadDecision;
import org.jspecify.annotations.Nullable;

/// Owns the consented Studio parts of one open site, separately from its language service. Disk
/// verification runs in the background; module startup, shutdown and contributions use the EDT. A
/// module's place is a required module before the one that requires it, then by component id,
/// whenever it loads. A changed lock closes these modules and asks to reopen, never silently loads
/// different code.
public final class ExtensionSession implements AutoCloseable {
  private final Path site;
  private final WorldInspection.@Nullable World world;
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
    this(site, null, stateDirectory, prompt, notice, invalidated);
  }

  public ExtensionSession(
      Path site,
      WorldInspection.@Nullable World world,
      Path stateDirectory,
      LoadPrompt prompt,
      Consumer<Notice> notice,
      Consumer<Notice> invalidated) {
    this(
        site,
        world,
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
    this(site, null, stateDirectory, host, prompt, notice, invalidated, consent);
  }

  private ExtensionSession(
      Path site,
      WorldInspection.@Nullable World world,
      Path stateDirectory,
      @Nullable Host host,
      LoadPrompt prompt,
      Consumer<Notice> notice,
      Consumer<Notice> invalidated,
      ExtensionConsent consent) {
    this.site = site.toAbsolutePath().normalize();
    this.world = world;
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
    if (!ready.isDone()) return new Availability(true, List.of());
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

  private void checksFinished() {
    ready.complete(null);
    availabilityChanged();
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
    boolean prepared = false;
    try (WatchService watch = site.getFileSystem().newWatchService()) {
      watcher = watch;
      if (closed) return;
      site.register(
          watch,
          StandardWatchEventKinds.ENTRY_CREATE,
          StandardWatchEventKinds.ENTRY_DELETE,
          StandardWatchEventKinds.ENTRY_MODIFY);
      LockedModules.Snapshot snapshot = LockedModules.read(site, cache, world);
      if (!snapshot.lockFingerprint().equals(LockedModules.lockFingerprint(site, world))) {
        SwingUtilities.invokeLater(this::lockChanged);
        return;
      }
      SwingUtilities.invokeLater(() -> accept(snapshot));
      prepared = true;
      while (!closed) {
        var key = watch.take();
        boolean relevant =
            key.pollEvents().stream()
                .anyMatch(event ->
                    event.kind() == StandardWatchEventKinds.OVERFLOW
                        || Path.of(world == null ? "ae.lock" : "world.lock")
                            .equals(event.context()));
        if (!key.reset()) throw new IOException("The site directory is no longer watched");
        if (relevant
            && !snapshot.lockFingerprint().equals(LockedModules.lockFingerprint(site, world))) {
          SwingUtilities.invokeLater(this::lockChanged);
          return;
        }
      }
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
    } catch (ClosedWatchServiceException stopped) {
      if (!closed) SwingUtilities.invokeLater(() -> watchFailed(stopped));
    } catch (IOException | RuntimeException failure) {
      boolean wasPrepared = prepared;
      SwingUtilities.invokeLater(() -> {
        if (closed) return;
        if (wasPrepared) watchFailed(failure);
        else {
          checkIncomplete = true;
          host()
              .loadNotices(
                  List.of(
                      new Notice(
                          "Studio couldn’t check this site’s extensions. Close and reopen the site after correcting the problem.",
                          ExtensionCalls.details(failure))));
          checksFinished();
        }
      });
    } finally {
      watcher = null;
    }
  }

  // Only start() leads here, and it refuses to run without a host.
  private Host host() {
    return Objects.requireNonNull(host);
  }

  private void accept(LockedModules.Snapshot snapshot) {
    if (!live()) {
      ready.complete(null);
      return;
    }
    checkIncomplete = !snapshot.notices().isEmpty();
    loadNotices.addAll(snapshot.notices());
    host().loadNotices(List.copyOf(loadNotices));
    // The host can close or invalidate this session before it acquires its subscriptions.
    if (!live()) return;
    requestFrom(snapshot.modules(), new ArrayList<>());
  }

  // Each module is looked up after the one before it, without waiting for that one's answer. A
  // saved answer then loads at once, and questions still reach this window in module order.
  // This window offers to ask even where another has the same question: the first to get to it
  // asks, and one is left to ask if that window goes away.
  private void requestFrom(
      List<LockedModules.Module> modules, List<CompletableFuture<Void>> settled) {
    if (!live()) return;
    int place = settled.size();
    if (place == modules.size()) {
      CompletableFuture.allOf(settled.toArray(CompletableFuture<?>[]::new))
          .whenComplete((unused, failure) -> checksFinished());
      return;
    }
    var module = modules.get(place);
    LoadDecision decision = consent.request(module.name(), module.fingerprint(), prompt, asker);
    settled.add(requestLoad(module, place, decision));
    decision
        .lookedUp()
        .whenComplete(
            (unused, failure) -> SwingUtilities.invokeLater(() -> requestFrom(modules, settled)));
  }

  private CompletableFuture<Void> requestLoad(
      LockedModules.Module module, int place, LoadDecision decision) {
    var answer = decision.answer();
    var retirement = decision.onRetired(this::availabilityChanged);
    attempts.add(new LoadAttempt(module.name(), decision, answer, retirement));
    var settled = new CompletableFuture<Void>();
    answer.whenComplete((allowed, failure) ->
        SwingUtilities.invokeLater(() -> {
          try {
            if (mayLoad(decision)) finishLoad(module, place, decision, allowed, failure);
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
      load(module, place, decision);
    }
  }

  private void load(LockedModules.Module prepared, int place, LoadDecision decision) {
    ModuleRuntime runtime = registerRuntime(prepared);
    ModuleContext context = null;
    Loaded candidate = null;
    boolean published = false;
    try {
      context = host().createContext(prepared.name());
      if (!mayLoad(decision)) return;
      Class<? extends StudioModule> entry =
          Class.forName(prepared.entry(), true, runtime.loader()).asSubclass(StudioModule.class);
      if (!mayLoad(decision)) return;
      var starting = new Loaded(runtime, entry.getConstructor().newInstance(), place, context);
      candidate = starting;
      // Module code can pump a nested EDT loop. This call owns rollback until publication.
      if (!mayLoad(decision)) return;
      if (!startModule(starting) || !mayLoad(decision)) return;
      host().started(starting.view());
      if (live()) published = decision.publish(() -> insert(starting));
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

  private boolean mayLoad(LoadDecision decision) {
    return live() && decision.current();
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
    invalidate(
        new Notice(
            "The site’s "
                + (world == null ? "ae.lock" : "world.lock")
                + " changed, so Studio turned off its extensions. Close and reopen the site to load the current extensions.",
            null));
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
    clearAttempts();
    closeModules();
    invalidated.accept(problem);
    checksFinished();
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
    while (!loaded.isEmpty()) stop(loaded.removeLast());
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
