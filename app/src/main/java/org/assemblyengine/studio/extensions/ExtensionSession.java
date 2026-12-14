package org.assemblyengine.studio.extensions;

import java.io.IOException;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchService;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.StudioModule;
import org.assemblyengine.studio.extensions.ExtensionCalls.Notice;

/// Owns the consented Studio parts of one open site, separately from its language service. Disk
/// verification runs in the background; module startup, shutdown and contributions use the EDT. A
/// changed lock closes these modules and asks to reopen, never silently loads different code.
public final class ExtensionSession implements AutoCloseable {
  private final Path site;
  private final Path cache;
  private final ExtensionConsent consent;
  private final Path stateDirectory;
  private ExtensionRecovery recovery;
  private ExtensionWatchdog watchdog;
  private final Host host;
  private final BiPredicate<String, String> prompt;
  private final Consumer<Notice> notice;
  private final Consumer<Notice> invalidated;
  private final List<Notice> loadNotices = new ArrayList<>();
  private final ExecutorService io = Executors.newVirtualThreadPerTaskExecutor();
  private final List<Loaded> loaded = new ArrayList<>();
  private final CompletableFuture<Void> ready = new CompletableFuture<>();
  private volatile WatchService watcher;
  private volatile boolean closed;
  private boolean started;
  private boolean stale;

  public ExtensionSession(
      Path site,
      Path stateDirectory,
      Host host,
      BiPredicate<String, String> prompt,
      Consumer<Notice> notice,
      Consumer<Notice> invalidated) {
    this.site = site.toAbsolutePath().normalize();
    this.stateDirectory = stateDirectory;
    this.recovery = new ExtensionRecovery(stateDirectory, List::of);
    this.cache = stateDirectory.resolve("cache/studio-modules");
    this.consent = new ExtensionConsent(stateDirectory.resolve("extension-consent"));
    this.host = java.util.Objects.requireNonNull(host);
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

  public CompletableFuture<Void> disable(String fingerprint) {
    return CompletableFuture.runAsync(() -> consent.disable(fingerprint), io);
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

  public CompletableFuture<Void> forgetDecision(String fingerprint) {
    return CompletableFuture.runAsync(() -> consent.forget(fingerprint), io);
  }

  /// Starts once after the site's window exists, so a consent question has a visible owner.
  public void start() {
    edt();
    if (closed || started) return;
    started = true;
    watchdog = new ExtensionWatchdog(Thread.currentThread(), stall -> recovery.stalled(stall));
    watchdog.start();
    io.execute(this::readAndWatch);
  }

  /// Completes after initial verification and all initial consent/start decisions, not at shutdown.
  public CompletableFuture<Void> ready() {
    return ready.copy();
  }

  /// The started modules and their live, application-owned contribution contexts.
  public List<LoadedModule> loadedModules() {
    edt();
    return loaded.stream().map(Loaded::view).toList();
  }

  /// Identifies a started module without exposing its class loader or implementation to UI
  /// adapters.
  public record LoadedModule(String name, String fingerprint, ModuleContext context) {}

  private record ModuleRuntime(
      ModuleClassLoader loader, ExtensionWatchdog.Identity identity, AutoCloseable reporter) {}

  private record Loaded(ModuleRuntime runtime, StudioModule module, ModuleContext context) {
    LoadedModule view() {
      return new LoadedModule(runtime.identity().name(), runtime.identity().fingerprint(), context);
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
      LockedModules.Snapshot snapshot = LockedModules.read(site, cache);
      if (!snapshot.lockFingerprint().equals(LockedModules.lockFingerprint(site))) {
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
                        || Path.of("ae.lock").equals(event.context()));
        if (!key.reset()) throw new IOException("The site directory is no longer watched");
        if (relevant && !snapshot.lockFingerprint().equals(LockedModules.lockFingerprint(site))) {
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
          host.loadNotices(
              List.of(
                  new Notice(
                      "Studio couldn’t check this site’s extensions. Close and reopen the site after correcting the problem.",
                      ExtensionCalls.details(failure))));
          ready.complete(null);
        }
      });
    } finally {
      watcher = null;
    }
  }

  private void accept(LockedModules.Snapshot snapshot) {
    if (closed || stale) {
      ready.complete(null);
      return;
    }
    loadNotices.addAll(snapshot.notices());
    host.loadNotices(List.copyOf(loadNotices));
    List<CompletableFuture<Void>> decisions = new ArrayList<>();
    for (var module : snapshot.modules()) {
      CompletableFuture<Void> decision = new CompletableFuture<>();
      decisions.add(decision);
      consent
          .request(module.name(), module.fingerprint(), prompt)
          .whenComplete((allowed, failure) ->
              SwingUtilities.invokeLater(() -> {
                try {
                  if (closed || stale) return;
                  if (failure != null) {
                    loadNotices.add(
                        new Notice(
                            "Studio couldn’t read or save your choice, so it didn’t load "
                                + module.name()
                                + ".",
                            "Fingerprint: "
                                + module.fingerprint()
                                + "\n"
                                + ExtensionCalls.details(failure)));
                    host.loadNotices(List.copyOf(loadNotices));
                  } else if (allowed) {
                    load(module);
                  }
                } finally {
                  decision.complete(null);
                }
              }));
    }
    CompletableFuture.allOf(decisions.toArray(CompletableFuture<?>[]::new))
        .whenComplete((unused, failure) -> ready.complete(null));
  }

  private void load(LockedModules.Module prepared) {
    ModuleRuntime runtime = registerRuntime(prepared);
    ModuleContext context = null;
    Loaded candidate = null;
    try {
      context = host.createContext(prepared.name());
      Class<? extends StudioModule> entry =
          Class.forName(prepared.entry(), true, runtime.loader()).asSubclass(StudioModule.class);
      candidate = new Loaded(runtime, entry.getConstructor().newInstance(), context);
      if (!startModule(candidate)) {
        stop(candidate);
        return;
      }
      host.started(candidate.view());
      loaded.add(candidate);
    } catch (Throwable failure) {
      ExtensionCalls.report(prepared.name(), "Studio module construction", failure);
      if (candidate == null) discardConstruction(runtime, context);
      else stop(candidate);
    }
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
    watchdog.add(identity);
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

  private void discardConstruction(ModuleRuntime runtime, ModuleContext context) {
    String name = runtime.identity().name();
    if (context != null) ExtensionCalls.run(name, "Extension cleanup", context::close);
    unregisterRuntime(runtime);
    ExtensionCalls.run(
        name,
        "Reporter cleanup",
        () -> {
          try {
            runtime.reporter().close();
          } catch (Exception problem) {
            throw new IllegalStateException(problem);
          }
        });
  }

  private void unregisterRuntime(ModuleRuntime runtime) {
    runtime.loader().close();
    watchdog.remove(runtime.identity());
    ExtensionCalls.unloaded(runtime.identity());
  }

  private void lockChanged() {
    invalidate(
        new Notice(
            "The site’s ae.lock changed, so Studio turned off its extensions. Close and reopen the site to load the current extensions.",
            null));
  }

  private void watchFailed(Throwable failure) {
    invalidate(
        new Notice(
            "Studio can’t detect changes to this site’s extensions, so it turned them off. Close and reopen the site to load them.",
            ExtensionCalls.details(failure)));
  }

  private void invalidate(Notice problem) {
    if (closed || stale) return;
    stale = true;
    closeModules();
    invalidated.accept(problem);
    ready.complete(null);
  }

  private void closeModules() {
    for (int index = loaded.size() - 1; index >= 0; index--) stop(loaded.get(index));
    loaded.clear();
  }

  private void stop(Loaded module) {
    ModuleRuntime runtime = module.runtime();
    String name = runtime.identity().name();
    // Remove registry entries before shutdown, while the context can still release its resources.
    ExtensionCalls.run(name, "Contribution removal", () -> host.stopped(module.view()));
    try {
      ExtensionCalls.run(name, "Studio module shutdown", module.module()::close);
      ExtensionCalls.run(name, "Extension cleanup", module.context()::close);
    } finally {
      unregisterRuntime(runtime);
      ExtensionCalls.call(
          name,
          "Reporter cleanup",
          () -> {
            runtime.reporter().close();
            return null;
          },
          () -> null);
    }
  }

  @Override
  public void close() {
    edt();
    if (closed) return;
    closed = true;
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
