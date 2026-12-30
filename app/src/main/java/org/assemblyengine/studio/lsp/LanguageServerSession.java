package org.assemblyengine.studio.lsp;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.ObjLongConsumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.jspecify.annotations.Nullable;

/// A stable service handle that can connect or disconnect a live server.
public final class LanguageServerSession implements LanguageServer {
  private final java.util.function.Supplier<EngineTimer> timers;
  // A save worker and its tab can outlive the Engine connection that was open when it started.
  private final SavedDocumentWrites written = new SavedDocumentWrites();
  private volatile LanguageServer delegate = new UnavailableLanguageServer();
  private final Map<Path, String> documents = new LinkedHashMap<>();
  private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
  private final CopyOnWriteArrayList<Runnable> designListeners = new CopyOnWriteArrayList<>();
  private Runnable unsubscribe = () -> {};
  private boolean closed;
  private long generation;
  private final Object generationLock = new Object();
  private long delegateGeneration;
  private volatile List<String> command = List.of();
  private @Nullable LanguageContext retained;
  // The elements the last engine listed, shown while the next one starts and has listed none.
  private volatile List<Element> listedBefore = List.of();
  private final List<Subscription> subscriptions = new ArrayList<>();

  private final class Subscription implements Runnable {
    private final String method;
    private final ObjLongConsumer<Map<String, @Nullable Object>> listener;
    private volatile boolean active = true;
    private Runnable detach = () -> {};

    Subscription(String method, ObjLongConsumer<Map<String, @Nullable Object>> listener) {
      this.method = method;
      this.listener = listener;
    }

    void attach(LanguageServer service) {
      detach.run();
      detach =
          service.subscribeWithGeneration(
              method,
              (params, epoch) -> {
                long session;
                synchronized (generationLock) {
                  // Read from a connection the service has since replaced, so its ids are not
                  // the ones this session's generation now names.
                  if (!active || delegate != service || service.connectionGeneration() != epoch)
                    return;
                  session = observeGeneration(epoch);
                }
                listener.accept(params, session);
              });
    }

    @Override
    public void run() {
      synchronized (LanguageServerSession.this) {
        if (!active) return;
        active = false;
        detach.run();
        subscriptions.remove(this);
      }
    }
  }

  public LanguageServerSession() {
    this(EngineTimer::wallClock);
  }

  /// Each engine this session starts keeps its deadlines on a timer from `timers`.
  public LanguageServerSession(java.util.function.Supplier<EngineTimer> timers) {
    this.timers = timers;
  }

  /// Connects the selected command and reopens the documents held by this session.
  public void connect(List<String> argv, Path cwd) {
    connect(argv, cwd, null);
  }

  /// As above, giving the process exactly `environment` as its environment, or Studio's own when it
  /// is null.
  public void connect(List<String> argv, Path cwd, @Nullable Map<String, String> environment) {
    connect(argv, cwd, environment, null);
  }

  /// A single cancellable inspection of the selection using the proposed serve command.
  public interface Inspection {
    WorldInspection.Result read(
        Path executable, Path selected, @Nullable Map<String, String> environment)
        throws IOException;

    void cancel();
  }

  /// Open the inspected assembly, rechecking the selection before every launch. Documents are
  /// relative to the world root, even if the user selected its assembly folder.
  public void connectWorld(
      List<String> argv,
      Path selected,
      @Nullable Map<String, String> environment,
      WorldInspection.World expected,
      Supplier<Inspection> inspections) {
    connect(
        argv,
        selected,
        environment,
        new WorldLaunch(
            selected.toAbsolutePath().normalize(), Objects.requireNonNull(expected), inspections));
  }

  private void connect(
      List<String> argv,
      Path cwd,
      @Nullable Map<String, String> environment,
      @Nullable WorldLaunch launch) {
    synchronized (this) {
      if (closed) throw new IllegalStateException("Session closed");
      var old = delegate;
      keepListed(old);
      // Closed before the next one is made, so that one's process waits for this one's to end
      // rather than working in the same site beside it. Closing only queues the shutdown.
      retainAndClose(old);
      var selected = List.copyOf(argv);
      var next =
          new LiveLanguageServer(
              selected, cwd, environment, retained, timers.get(), written, launch);
      documents.forEach(next::openDocument);
      unsubscribe.run();
      replaceConnection(next, selected);
      var serverChanges =
          next.onChange(() -> {
            if (delegate == next) changed();
          });
      var sourceChanges =
          next.onDesignChange(() -> {
            if (delegate == next) designChanged();
          });
      unsubscribe =
          () -> {
            serverChanges.run();
            sourceChanges.run();
          };
      for (var subscription : subscriptions) subscription.attach(next);
    }
    changed();
  }

  /// Disconnects the live server while retaining open documents for a later connection.
  public void disconnect() {
    synchronized (this) {
      if (closed) return;
      detachLocked();
    }
    changed();
  }

  private void detachLocked() {
    var old = delegate;
    keepListed(old);
    unsubscribe.run();
    unsubscribe = () -> {};
    replaceConnection(new UnavailableLanguageServer(), command);
    for (var subscription : subscriptions) subscription.attach(delegate);
    retainAndClose(old);
  }

  private void retainAndClose(LanguageServer old) {
    // A live connection owns the selection, including when its user has cleared all inputs.
    // Capture it as the connection closes, so no later reply can revise what we carry over.
    if (old instanceof LiveLanguageServer live) retained = live.closeAndRetainSelection();
    else old.close();
  }

  @Override
  public long connectionGeneration() {
    synchronized (generationLock) {
      return observeGeneration(delegate.connectionGeneration());
    }
  }

  private long observeGeneration(long current) {
    if (current != delegateGeneration) {
      delegateGeneration = current;
      generation++;
    }
    return generation;
  }

  private void replaceConnection(LanguageServer next, List<String> nextCommand) {
    synchronized (generationLock) {
      generation++;
      delegateGeneration = next.connectionGeneration();
      command = nextCommand;
      delegate = next;
    }
  }

  /// The identity of one launched connection. Requests made from it must use its generation.
  public record Connection(long generation, List<String> command, Path site) {
    public Connection {
      command = List.copyOf(command);
      Objects.requireNonNull(site);
    }
  }

  /// Captures the site and command of the same generation without reading the filesystem.
  public Optional<Connection> connection() {
    synchronized (generationLock) {
      if (!(delegate instanceof LiveLanguageServer live)) return Optional.empty();
      long epoch = live.connectionGeneration();
      long session = observeGeneration(epoch);
      return live.connectedSite(epoch).map(site -> new Connection(session, command, site));
    }
  }

  /// The most recently selected command, or an empty list before connection.
  public List<String> command() {
    return command;
  }

  /// The current generation's inspection, available only after initialize succeeded.
  public Optional<WorldInspection.World> world() {
    return delegate instanceof LiveLanguageServer live ? live.world() : Optional.empty();
  }

  /// The inspection interval belongs to the read, not the later initialize reply.
  public Optional<WorldInspection.Read> worldRead() {
    return delegate instanceof LiveLanguageServer live ? live.worldRead() : Optional.empty();
  }

  /// Whether a live service is connected.
  public boolean connected() {
    return delegate instanceof LiveLanguageServer;
  }

  private void changed() {
    connectionGeneration();
    listeners.forEach(Runnable::run);
  }

  @Override
  public Runnable onChange(Runnable listener) {
    listeners.add(listener);
    return () -> listeners.remove(listener);
  }

  @Override
  public Runnable onDesignChange(Runnable listener) {
    designListeners.add(listener);
    return () -> designListeners.remove(listener);
  }

  /// Also receives workspace disk invalidations while no engine is connected.
  public void designChanged() {
    designListeners.forEach(Runnable::run);
  }

  @Override
  public long designSourceRevision() {
    return delegate.designSourceRevision();
  }

  @Override
  public synchronized void openDocument(Path p, String text) {
    if (documents.putIfAbsent(p, text) != null) throw new IllegalStateException("Already open");
    delegate.openDocument(p, text);
    designChanged();
  }

  @Override
  public synchronized void changeDocument(Path p, String text) {
    if (!documents.containsKey(p)) throw new IllegalStateException("Document not open");
    documents.put(p, text);
    delegate.changeDocument(p, text);
    designChanged();
  }

  @Override
  public void watchedFilesChanged() {
    delegate.watchedFilesChanged();
    designChanged();
  }

  @Override
  public void watchedFileChanged(Path file, FileEvent event) {
    delegate.watchedFileChanged(file, event);
    designChanged();
  }

  @Override
  public void filesWritten(List<Path> files) {
    // The connection tells this session's design listeners itself when the files hold a source
    // edit.
    delegate.filesWritten(files);
  }

  @Override
  public synchronized void saveDocument(Path p, String savedText) {
    delegate.saveDocument(p, savedText);
  }

  @Override
  public SavedDocumentWrites savedDocumentWrites() {
    return written;
  }

  @Override
  public CompletableFuture<List<String>> dateDesigns() {
    return delegate.dateDesigns();
  }

  @Override
  public synchronized void publishDocumentSave(Path file, String text) {
    delegate.publishDocumentSave(file, text);
  }

  CompletableFuture<Void> watchedBatchProcessedForTest(
      BiConsumer<List<Map<String, Object>>, List<Map<String, Object>>> listener) {
    if (!(delegate instanceof LiveLanguageServer live))
      throw new IllegalStateException("No live site watcher");
    return live.watchedBatchProcessedForTest(listener);
  }

  @Override
  public synchronized void closeDocument(Path p) {
    documents.remove(p);
    delegate.closeDocument(p);
    designChanged();
  }

  @Override
  public CompletableFuture<Object> request(String method, @Nullable Map<String, Object> params) {
    return delegate.request(method, params);
  }

  @Override
  public CompletableFuture<Object> backgroundRequest(
      String method, @Nullable Map<String, Object> params) {
    return delegate.backgroundRequest(method, params);
  }

  @Override
  public CompletableFuture<Object> request(
      String method, @Nullable Map<String, Object> params, long expectedGeneration) {
    LanguageServer target;
    long targetGeneration;
    synchronized (generationLock) {
      target = delegate;
      targetGeneration = target.connectionGeneration();
      if (observeGeneration(targetGeneration) != expectedGeneration)
        return CompletableFuture.failedFuture(new EngineRestartedException());
    }
    // The delegate can itself restart. Pass its epoch to the request without holding our lock.
    return target.request(method, params, targetGeneration);
  }

  @Override
  public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
    return delegate.notify(method, params, coalesceKey);
  }

  @Override
  public boolean notify(
      String method, Map<String, Object> params, Object coalesceKey, long expectedGeneration) {
    LanguageServer target;
    long targetGeneration;
    synchronized (generationLock) {
      target = delegate;
      targetGeneration = target.connectionGeneration();
      if (observeGeneration(targetGeneration) != expectedGeneration) return false;
    }
    // As for a request: the delegate can itself restart, so it checks its own epoch too.
    return target.notify(method, params, coalesceKey, targetGeneration);
  }

  @Override
  public Runnable subscribe(String method, Consumer<Map<String, @Nullable Object>> listener) {
    Objects.requireNonNull(listener);
    return subscribeWithGeneration(method, (params, generation) -> listener.accept(params));
  }

  @Override
  public synchronized Runnable subscribeWithGeneration(
      String method, ObjLongConsumer<Map<String, @Nullable Object>> listener) {
    if (closed) throw new IllegalStateException("Session closed");
    NotificationListeners.requireSubscribable(method);
    var subscription = new Subscription(method, Objects.requireNonNull(listener));
    subscriptions.add(subscription);
    subscription.attach(delegate);
    return subscription;
  }

  @Override
  public CompletableFuture<LanguageContext> setContext(
      LanguageContext.Change snapshot, LanguageContext.Change registry) {
    // Listeners hear when it is answered, refused or not, so one that waited for it can go on.
    return delegate.setContext(snapshot, registry).whenComplete((accepted, failure) -> changed());
  }

  @Override
  public Optional<LanguageContext> context() {
    return delegate.context();
  }

  /// While no engine is connected, the context the last one had, which the next one selects.
  @Override
  public synchronized Optional<LanguageContext> chosenContext() {
    return delegate instanceof LiveLanguageServer
        ? delegate.chosenContext()
        : Optional.ofNullable(retained);
  }

  @Override
  public Optional<String> notice() {
    return delegate.notice();
  }

  @Override
  public Optional<Refusal> refusal() {
    return delegate.refusal();
  }

  @Override
  public Optional<CheckStop> checkStop() {
    return delegate.checkStop();
  }

  @Override
  public boolean startingSlowly() {
    return delegate.startingSlowly();
  }

  public Optional<String> noticeDetails() {
    return delegate instanceof LiveLanguageServer live ? live.noticeDetails() : Optional.empty();
  }

  /// The current worker or design check problem, as one report with stable identity.
  public Optional<EngineNotice> problemNotice() {
    return delegate instanceof LiveLanguageServer live
        ? Optional.ofNullable(live.problemNotice())
        : Optional.empty();
  }

  @Override
  public Optional<Throwable> savedInputFailure() {
    return delegate.savedInputFailure();
  }

  @Override
  public boolean selectingSavedInputs() {
    return delegate.selectingSavedInputs();
  }

  @Override
  public Optional<SavedInput> unchosenSavedInput() {
    return delegate.unchosenSavedInput();
  }

  public boolean canRetrySavedInputs() {
    return delegate instanceof LiveLanguageServer live && live.canRetrySavedInputs();
  }

  public void retrySavedInputs() {
    if (delegate instanceof LiveLanguageServer live) live.retrySavedInputs();
  }

  public boolean canRetryDesignChecks() {
    return delegate instanceof LiveLanguageServer live && live.canRetryDesignChecks();
  }

  public void retryDesignChecks() {
    if (delegate instanceof LiveLanguageServer live) live.retryDesignChecks();
  }

  @Override
  public State state() {
    return delegate.state();
  }

  @Override
  public boolean checkingDesign() {
    return delegate.checkingDesign();
  }

  @Override
  public boolean holdingBackErrors() {
    return delegate.holdingBackErrors();
  }

  @Override
  public long elementsRevision() {
    return delegate.elementsRevision();
  }

  @Override
  public long designCheckRevision() {
    return delegate.designCheckRevision();
  }

  @Override
  public Optional<DesignCheck> completedDesignCheck() {
    return delegate.completedDesignCheck();
  }

  @Override
  public boolean checkedWithChosenInputs() {
    return delegate.checkedWithChosenInputs();
  }

  @Override
  public List<Diagnostic> diagnostics() {
    return delegate.diagnostics();
  }

  @Override
  public List<Diagnostic> outcomes() {
    return delegate.outcomes();
  }

  @Override
  public java.util.OptionalInt pendingSolveCount() {
    return delegate.pendingSolveCount();
  }

  @Override
  public java.util.OptionalLong answeredCompile() {
    return delegate.answeredCompile();
  }

  @Override
  public List<PlanFinding> planFindings() {
    return delegate.planFindings();
  }

  @Override
  public boolean planStale() {
    return delegate.planStale();
  }

  @Override
  public synchronized Optional<String> buffer(Path file) {
    var text = documents.get(file);
    return text != null ? Optional.of(text) : delegate.buffer(file);
  }

  @Override
  public List<Element> elements() {
    return delegate.elements();
  }

  @Override
  public List<Element> shownElements() {
    var current = delegate;
    var listed = current.elements();
    if (!listed.isEmpty() || current.state() != State.RELOADING) {
      // Kept on every read as well: an engine that restarts by itself lists none while it starts.
      if (!listed.isEmpty()) listedBefore = listed;
      return listed;
    }
    return listedBefore;
  }

  private void keepListed(LanguageServer old) {
    var listed = old.elements();
    if (!listed.isEmpty()) listedBefore = listed;
  }

  @Override
  public Optional<ElementKey> retainedTarget(String element) {
    return delegate.retainedTarget(element);
  }

  @Override
  public Optional<ElementCells> elementCells(String name) {
    return delegate.elementCells(name);
  }

  @Override
  public Optional<BoundElementCells> boundElementCells() {
    return delegate.boundElementCells();
  }

  @Override
  public boolean elementsStale() {
    return delegate.elementsStale();
  }

  @Override
  public Optional<String> elementsSnapshot() {
    return delegate.elementsSnapshot();
  }

  @Override
  public Map<String, Integer> elementVersions() {
    return delegate.elementVersions();
  }

  @Override
  public Map<String, Integer> fileVersions() {
    return delegate.fileVersions();
  }

  @Override
  public List<Component> components() {
    return delegate.components();
  }

  @Override
  public List<Kind> kinds() {
    return delegate.kinds();
  }

  @Override
  public Optional<CatalogEntry> catalog(String code) {
    return delegate.catalog(code);
  }

  @Override
  public List<Reload> reloads() {
    return delegate.reloads();
  }

  @Override
  public String lock() {
    return delegate.lock();
  }

  @Override
  public Optional<Exit> exit() {
    return delegate.exit();
  }

  @Override
  public Completions complete(Path file, String text, int offset) {
    return delegate.complete(file, text, offset);
  }

  @Override
  public void restart() {
    delegate.restart();
    connectionGeneration();
  }

  @Override
  public void close() {
    synchronized (this) {
      if (closed) return;
      closed = true;
      detachLocked();
      while (!subscriptions.isEmpty()) subscriptions.getLast().run();
    }
    changed();
  }
}
