package org.assemblyengine.studio.workspace.setup;

import java.awt.Component;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.WorldInspection.World;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.EngineOutcome;
import org.assemblyengine.studio.cli.FetchTiles;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.cli.ServerInfo;
import org.assemblyengine.studio.cli.SiteCommandOwnership;
import org.assemblyengine.studio.cli.StreamingRunner;
import org.assemblyengine.studio.contracts.ServerConfiguration.Server;
import org.assemblyengine.studio.contracts.ServersFile;
import org.assemblyengine.studio.contracts.SiteFile;
import org.assemblyengine.studio.contracts.SiteFile.FolderIdentity;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.settings.StudioPreferences.SiteTrust;
import org.assemblyengine.studio.workspace.command.FileBrowser;
import org.assemblyengine.studio.workspace.command.GameAssets;
import org.assemblyengine.studio.workspace.run.RunLog;
import org.assemblyengine.studio.workspace.setup.ReviewedDestination.Inspection.Problem;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;

/// What a person has chosen so far on the way from a server to a site, and what the steps use to
/// ask for more: the Engine to run, the dialogs, and the Run pane's log.
///
/// A step reads and sets the fields on the event thread. Nothing here writes to disk by itself; the
/// steps do, each when the person confirms it, and the fetch step records trust for the site the
/// wizard made once it is finished (see [#trustMadeSite]).
final class Journey {
  /// Shows the change to `servers.json` for confirmation, then gives `written` the confirmed edit
  /// after saving it. The production editor is [ServerEditPanel]; a test replaces it.
  @FunctionalInterface
  interface Editor {
    void edit(
        Component parent,
        ServersFile file,
        ServerEditPanel.Mode mode,
        @Nullable Server selected,
        @Nullable String newSite,
        Consumer<ServersFile.Plan> written);
  }

  final StudioPreferences preferences;
  final Editor editor;
  final FileBrowser browser;
  final Supplier<Optional<Engine>> finder;
  final RunLog log = new RunLog();
  final GameAssets games;
  final SiteCommandOwnership ownership;
  private final Consumer<Path> openSite;

  @Nullable Component owner;
  Runnable changed = () -> {};
  Runnable advance = () -> {};
  Runnable returnToDimension = () -> {};
  Runnable onClose = () -> {};

  @Nullable Engine engine;
  boolean searching = true;

  @Nullable Path serversPath;
  @Nullable ServersFile serversFile;
  boolean newServer;
  @Nullable String serverName;
  @Nullable ReviewedDestination destination;

  @Nullable Path parent;
  @Nullable String siteName;
  @Nullable Path siteFolder;
  boolean siteCreated;
  // Whether the folder did not exist before the site step made it. An empty folder that was already
  // there is someone else's, so the site in it is not trusted without asking.
  boolean siteFolderMade;
  // Capture the folder even when adopted. Fetch and setup still belong to that directory, while
  // automatic trust also requires siteFolderMade.
  SiteFile.@Nullable FolderIdentity siteIdentity;
  // Run just before the site's folder is made. A test makes the folder appear there.
  Runnable beforeSiteFolder = () -> {};
  // The account Studio runs as, which must own the site's folder. A test gives another.
  Supplier<String> currentUser = () -> System.getProperty("user.name");
  // An already listed world may be resumed after inspecting its exact scope.
  boolean existingWorld;
  @Nullable World world;
  @Nullable World infoWorld;
  @Nullable NewWorld createdWorld;

  ServerInfo.@Nullable Info info;
  ServerInfo.@Nullable Dimension dimension;
  StarterProbe starterProbe = StarterProbe.local();

  @Nullable SiteMemory memory;
  SiteState.@Nullable Region region;
  final Map<String, SiteState.Region> saved = new LinkedHashMap<>();

  @Nullable Path archive;

  /// A stored manifest can satisfy a retry only for the command and destination that produced it.
  record FetchedSnapshot(ServerRead read, @Nullable String digest) {}

  /// Both commands inherit the destination that provided the dimensions. A saved snapshot can skip
  /// the first command only if it belongs to that same read.
  record FetchReview(
      @Nullable FolderIdentity folder,
      NewWorld request,
      @Nullable Invocation creation,
      SiteState.Region region,
      ServerInfo.Dimension dimension,
      ServerRead snapshot,
      ServerRead registry,
      @Nullable FetchedSnapshot reusable) {
    List<Invocation> commands() {
      if (creation != null) return List.of(creation, snapshot.invocation(), registry.invocation());
      return reusable == null
          ? List.of(snapshot.invocation(), registry.invocation())
          : List.of(registry.invocation());
    }

    boolean sameFolder() {
      return folder != null && folder.matches(snapshot.invocation().directory());
    }
  }

  @Nullable FetchedSnapshot fetchedSnapshot;
  @Nullable String registry;
  Supplier<FetchTiles> tileFetch = FetchTiles::new;
  // Tests can hold the writer's children after the process returns.
  @Nullable ProcessRunner creationRunner;

  private volatile boolean closed;
  private @Nullable ExampleAttempt example;
  private @Nullable FolderIdentity probedFolder;
  private @Nullable Command<?> command;
  private boolean checkingServer;

  Journey(
      StudioPreferences preferences,
      Editor editor,
      FileBrowser browser,
      Supplier<Optional<Engine>> finder,
      Consumer<Path> openSite) {
    this(preferences, editor, browser, finder, openSite, new SiteCommandOwnership());
  }

  Journey(
      StudioPreferences preferences,
      Editor editor,
      FileBrowser browser,
      Supplier<Optional<Engine>> finder,
      Consumer<Path> openSite,
      SiteCommandOwnership ownership) {
    this.preferences = preferences;
    this.editor = editor;
    this.browser = browser;
    this.finder = finder;
    this.openSite = openSite;
    this.ownership = ownership;
    this.games = GameAssets.in(preferences.directory());
  }

  /// The server the person chose, as the file held it when it was read.
  @Nullable Server server() {
    if (serversFile == null || serverName == null) return null;
    return ReviewedDestination.named(serversFile.configuration(), serverName);
  }

  /// An observed change ends the review even if the old entry is later restored.
  private void invalidateDestination() {
    destination = null;
    fetchedSnapshot = null;
    registry = null;
    clearExample();
  }

  boolean closed() {
    return closed;
  }

  /// Withdraws permission for continuations before cancelling the active process or notifying the
  /// window. Saves the site state that was already accepted.
  void close() {
    if (closed) return;
    var identity = siteIdentity;
    try {
      finishClosing();
    } finally {
      if (identity != null) identity.close();
    }
  }

  private void finishClosing() {
    closed = true;
    checkingServer = false;
    clearExample();
    if (command != null) command.cancel();
    log.dispose();
    if (memory != null) {
      memory.close();
      memory = null;
    }
    onClose.run();
  }

  /// Opens the site once, after the wizard has saved its last accepted state and closed.
  void open() {
    if (closed) return;
    var site = siteFolder;
    var identity = siteIdentity;
    if (identity == null || site == null || !identity.matches(site)) return;
    try (identity) {
      finishClosing();
      // Closing can deliver callbacks before Studio hands the path to the workspace.
      if (identity.matches(site)) openSite.accept(site);
    }
  }

  /// Admits background work only while the wizard is open. Work already admitted may finish.
  void work(String name, Runnable task) {
    if (closed) return;
    Thread.ofVirtual()
        .name(name)
        .start(() -> {
          if (!closed) task.run();
        });
  }

  /// Delivers a worker's result only if the wizard still owns it when the EDT can apply it.
  void postIfOpen(Runnable task) {
    SwingUtilities.invokeLater(() -> {
      if (!closed) task.run();
    });
  }

  /// Holds navigation while a confirmation or a replacement review reads the servers file.
  <T> void checkServer(Supplier<T> read, Consumer<T> accept) {
    if (closed || running()) return;
    checkingServer = true;
    changed.run();
    work(
        "studio-check-wizard-server",
        () -> {
          var result = read.get();
          postIfOpen(() -> {
            checkingServer = false;
            accept.accept(result);
            changed.run();
          });
        });
  }

  boolean checkingServer() {
    return checkingServer;
  }

  /// Checks the shown read before accepting the click that confirms it.
  void confirmServer(ServerRead read, Runnable confirmed, Consumer<Problem> refused) {
    checkServer(
        read::problem,
        problem -> {
          if (problem == null) {
            confirmed.run();
          } else {
            invalidateDestination();
            refused.accept(problem);
          }
        });
  }

  @Nullable ExampleAttempt example() {
    return example;
  }

  boolean prepareExample(
      FetchReview review,
      @Nullable String snapshot,
      @Nullable String registry,
      boolean passedStrictTrustCheck)
      throws IOException {
    var site = madeSite();
    if (site == null || !site.identity().equals(review.folder())) return false;
    if (preferences.siteTrust(site.real()) != SiteTrust.TRUSTED) return false;
    boolean afterProbe = site.identity().equals(probedFolder);
    // A strict pass already checked the files. Probe evidence only relaxes this eligibility check,
    // and only for the folder that hosted it.
    if (!passedStrictTrustCheck && !(afterProbe && site.unchangedAfterProbe())) return false;
    example = new ExampleAttempt(this, review, site, snapshot, registry, afterProbe);
    return true;
  }

  /// Invalidating a fetch retires its example. Keep only the evidence that can explain a probe's
  /// ledger on a later fetch of this same folder.
  void clearExample() {
    if (example == null) return;
    example.cancel();
    if (example.admittedProbe()) probedFolder = example.folder();
    example = null;
  }

  /// The stores the fetch writes into the world’s `.ae` folder. Anything else there, such as the
  /// components an `ae.lock` names, was not put there by this wizard.
  private static final Set<String> FETCH_STORES =
      Set.of("snapshots", "registry", "manifests", "fetches");

  /// Only a freshly created world with the exact reviewed files and the fetch stores may be trusted
  /// automatically. A resumed world or an adopted folder must be reviewed by the user.
  boolean trustMadeSite() {
    try {
      var site = madeSite();
      if (site == null || !site.unchanged()) return false;
      var real = site.real();
      preferences
          .setSiteTrustObserved(real, true)
          .exceptionally(failure -> {
            // This window's preferences still hold the answer; a later run of Studio asks.
            LoggerFactory.getLogger(Journey.class)
                .warn("Could not save trust for {}", real, failure);
            return null;
          });
      return true;
    } catch (RuntimeException unreadable) {
      return false;
    }
  }

  /// Captures what the wizard made so a worker can recheck it without reading mutable step state.
  @Nullable MadeSite madeSite() {
    if (!siteFolderMade || siteIdentity == null || createdWorld == null || world == null)
      return null;
    // Making the site sets the folder together with its identity.
    var folder = Objects.requireNonNull(siteFolder);
    return new MadeSite(folder, siteIdentity, createdWorld, world, currentUser.get());
  }

  record MadeSite(
      Path folder, FolderIdentity identity, NewWorld request, World world, String user) {
    Path real() {
      return identity.real();
    }

    boolean unchanged() {
      return unchanged(false);
    }

    /// Only use after a strictly checked site has hosted the read-only serve session.
    boolean unchangedAfterProbe() {
      return unchanged(true);
    }

    boolean trustedForExample(StudioPreferences preferences, boolean afterProbe) {
      return (afterProbe ? unchangedAfterProbe() : unchanged())
          && preferences.siteTrust(real()) == SiteTrust.TRUSTED;
    }

    private boolean unchanged(boolean afterProbe) {
      try {
        return identity.matches(folder)
            && Files.getOwner(real(), LinkOption.NOFOLLOW_LINKS).getName().equals(user)
            && safelyHeld(real(), user)
            && hasOnlyWizardFiles(request, user, afterProbe);
      } catch (IOException | RuntimeException unreadable) {
        return false;
      }
    }
  }

  private static boolean hasOnlyWizardFiles(NewWorld request, String user, boolean afterProbe)
      throws IOException {
    var real = request.root();
    var stores = real.resolve(".ae-world");
    var assembly = real.resolve(request.assembly().name());
    if (!Files.isDirectory(stores, LinkOption.NOFOLLOW_LINKS)
        || !Files.isDirectory(assembly, LinkOption.NOFOLLOW_LINKS)
        || !ownedAndHeld(stores, user)
        || !ownedAndHeld(assembly, user)) return false;
    for (var file : request.files()) {
      if (!SiteFile.hasText(file.path(), file.text())) return false;
    }
    try (var entries = Files.list(real)) {
      if (!entries.allMatch(
          entry ->
              entry.equals(real.resolve("world.ae"))
                  || entry.equals(assembly)
                  || entry.equals(stores))) return false;
    }
    try (var entries = Files.list(assembly)) {
      if (!entries.allMatch(entry -> entry.equals(assembly.resolve("assembly.ae")))) return false;
    }
    return hasOnlyStores(stores, user, afterProbe);
  }

  private static boolean hasOnlyStores(Path stores, String user, boolean afterProbe)
      throws IOException {
    try (var entries = Files.list(stores)) {
      var paths = entries.iterator();
      while (paths.hasNext()) {
        var entry = paths.next();
        var name = entry.getFileName().toString();
        if (name.equals("format.json")) continue;
        if (!Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) return false;
        if (FETCH_STORES.contains(name)) continue;
        if (!afterProbe || !name.equals("jobs") || !hasOnlyProbeLedger(entry, user)) return false;
      }
      return true;
    }
  }

  /// The probe starts no jobs. Its serve session can leave the jobs folder and one empty ownership
  /// ledger while shutting down. Never treat that folder as part of the fetch.
  private static boolean hasOnlyProbeLedger(Path jobs, String user) throws IOException {
    if (!ownedAndHeld(jobs, user)) return false;
    try (var files = Files.list(jobs)) {
      var entries = files.limit(2).toList();
      if (entries.isEmpty()) return true;
      return entries.size() == 1 && isEmptyServeLedger(entries.getFirst(), user);
    } catch (NoSuchFileException retired) {
      // The ledger can disappear while the serve process exits. Check what remains.
      try (var files = Files.list(jobs)) {
        return files.findAny().isEmpty();
      }
    }
  }

  private static boolean isEmptyServeLedger(Path file, String user) throws IOException {
    var name = file.getFileName().toString();
    if (!name.startsWith("serve-")) return false;
    try {
      long number = Long.parseLong(name.substring("serve-".length()));
      if (number < 1 || !name.equals("serve-" + number)) return false;
    } catch (NumberFormatException invalid) {
      return false;
    }
    var attributes =
        Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    return attributes.isRegularFile() && attributes.size() == 0 && ownedAndHeld(file, user);
  }

  private static boolean ownedAndHeld(Path path, String user) throws IOException {
    return Files.getOwner(path, LinkOption.NOFOLLOW_LINKS).getName().equals(user)
        && (mode(path) & OTHERS_WRITE) == 0;
  }

  /// Whether only `user` or root can replace the folder at `real`, as OpenSSH's StrictModes asks of
  /// a home folder. Trust is kept by path, so anyone who could rename the site away and put a
  /// folder of their own at its path would have their folder trusted too. That is anyone who owns a
  /// folder on the way up, or can write to one that has no sticky bit. The site folder itself must
  /// also not be writable by others, who could otherwise add an `ae.lock` to it.
  ///
  /// @param real the site's folder by its real path, so no folder on the way up is a link
  static boolean safelyHeld(Path real, String user) throws IOException {
    if ((mode(real) & OTHERS_WRITE) != 0) return false;
    for (var folder = real; folder != null; folder = folder.getParent()) {
      var owner = Files.getOwner(folder, LinkOption.NOFOLLOW_LINKS).getName();
      if (!owner.equals(user) && !owner.equals("root")) return false;
      int mode = mode(folder);
      if ((mode & OTHERS_WRITE) != 0 && (mode & STICKY) == 0) return false;
    }
    return true;
  }

  // Group or other write, and the sticky bit, in a Unix mode.
  private static final int OTHERS_WRITE = 0022;
  private static final int STICKY = 01000;

  /// The folder's Unix mode, with the sticky bit, which the POSIX permissions leave out.
  private static int mode(Path folder) throws IOException {
    return (Integer) Files.getAttribute(folder, "unix:mode", LinkOption.NOFOLLOW_LINKS);
  }

  // ---- running commands ----

  /// Whether navigation is held by a server check, an example, or a command with no settled result.
  boolean running() {
    return command != null || checkingServer || (example != null && example.running());
  }

  /// Cancels the current operation through delivery of its result. The process can already have
  /// finished by the time its step sees that result.
  void cancelRunning() {
    if (!closed && command != null) command.cancel();
  }

  /// Retains a settled outcome even when cancellation superseded it. Output captured without
  /// confirmed termination cannot establish an outcome.
  record CommandResult<T>(
      EngineOutcome<T> outcome,
      boolean cancelled,
      boolean terminationWasUnconfirmed,
      @Nullable Problem serverProblem) {
    CommandResult {
      if (terminationWasUnconfirmed) outcome = EngineOutcome.NotRun.terminationUnconfirmed();
      else if (serverProblem != null) outcome = new EngineOutcome.NotRun<>(serverProblem.message());
    }

    EngineOutcome<T> acceptedOutcome() {
      return cancelled && outcome instanceof EngineOutcome.Done<T> ? cancelledOutcome() : outcome;
    }
  }

  /// The invocation keeps its exact display and arguments even when its review becomes stale.
  record ServerRead(Invocation invocation, ReviewedDestination destination) {
    @Nullable Problem problem() {
      return destination.problem(invocation.directory());
    }
  }

  private static <T> EngineOutcome<T> cancelledOutcome() {
    return new EngineOutcome.NotRun<>("The command was cancelled.");
  }

  /// One command, shown in the Run pane while it runs.
  ///
  /// @param title what the run is for, as the pane lists it
  /// @param invocation the command, whose preview the pane shows
  /// @param canceller ends the command's process
  /// @param work runs the command off the event thread, handing its lines to the listener it is
  ///   given
  /// @param done receives the outcome on the event thread if the wizard is still open
  /// @param progress told of each line on the event thread, or null
  <T> void run(
      String title,
      Invocation invocation,
      Runnable canceller,
      Function<StreamingRunner.Listener, EngineOutcome<T>> work,
      Consumer<CommandResult<T>> done,
      @Nullable Consumer<StreamingRunner.Event> progress) {
    startCommand(title, invocation, null, canceller, work, done, progress);
  }

  <T> void runServer(
      String title,
      ServerRead read,
      Runnable canceller,
      Function<StreamingRunner.Listener, EngineOutcome<T>> work,
      Consumer<CommandResult<T>> done,
      @Nullable Consumer<StreamingRunner.Event> progress) {
    startCommand(title, read.invocation(), read, canceller, work, done, progress);
  }

  private <T> void startCommand(
      String title,
      Invocation invocation,
      @Nullable ServerRead read,
      Runnable canceller,
      Function<StreamingRunner.Listener, EngineOutcome<T>> work,
      Consumer<CommandResult<T>> done,
      @Nullable Consumer<StreamingRunner.Event> progress) {
    if (closed) return;
    if (running()) throw new IllegalStateException("a command is already running");
    var active = new Command<>(read, done, progress);
    command = active;
    active.entry = log.start(title, invocation.preview(), canceller);
    if (closed) {
      active.skipLaunch();
      return;
    }
    if (active.cancelled()) active.cancel();
    changed.run();
    Thread.ofVirtual()
        .name("studio-start-from-server")
        .start(() -> active.perform(invocation, work));
  }

  private final class Command<T> implements StreamingRunner.Listener {
    private final @Nullable ServerRead read;
    private final @Nullable FolderIdentity folder = siteIdentity;
    private final Consumer<CommandResult<T>> done;
    private final @Nullable Consumer<StreamingRunner.Event> progress;
    private RunLog.@Nullable Run entry;
    private volatile boolean stopRequested;
    private boolean receivedLine;
    private SiteCommandOwnership.@Nullable Lease lease;
    private ProcessRunner.@Nullable Lifecycle lifecycle;
    private @Nullable EngineOutcome<T> outcome;
    private @Nullable Problem serverProblem;

    Command(
        @Nullable ServerRead read,
        Consumer<CommandResult<T>> done,
        @Nullable Consumer<StreamingRunner.Event> progress) {
      this.read = read;
      this.done = done;
      this.progress = progress;
    }

    void cancel() {
      stopRequested = true;
      if (entry != null) entry.cancel();
    }

    boolean cancelled() {
      return stopRequested || entry().cancelRequested();
    }

    /// The log's run for this command. Only [#cancel] can come before the log has returned it.
    private RunLog.Run entry() {
      return Objects.requireNonNull(entry);
    }

    void perform(Invocation invocation, Function<StreamingRunner.Listener, EngineOutcome<T>> work) {
      if (launchWithdrawn()) {
        SwingUtilities.invokeLater(this::skipLaunch);
        return;
      }
      EngineOutcome<T> result;
      try {
        lease = reserve(invocation.directory());
        if (lease != null && !launchWithdrawn() && read != null) {
          serverProblem = read.problem();
        }
        if (launchWithdrawn()) {
          SwingUtilities.invokeLater(this::skipLaunch);
          return;
        }
        result = launch(work);
      } catch (IOException | RuntimeException failure) {
        result = new EngineOutcome.NotRun<>("The command couldn’t start.", failure.toString());
      }
      var completed = result;
      SwingUtilities.invokeLater(() -> returned(completed));
    }

    private EngineOutcome<T> launch(Function<StreamingRunner.Listener, EngineOutcome<T>> work) {
      if (lease == null) {
        return new EngineOutcome.NotRun<>(
            "Another command is using this world. Wait for it to finish.");
      }
      return serverProblem == null
          ? work.apply(this)
          : new EngineOutcome.NotRun<>(serverProblem.message());
    }

    private boolean launchWithdrawn() {
      return closed || stopRequested;
    }

    private SiteCommandOwnership.@Nullable Lease reserve(Path directory) throws IOException {
      // Resolve the site off the EDT. Pending admission and the lease overlap so Quit cannot
      // pass between resolving the directory and reserving it.
      ownership.begin();
      try {
        return ownership.acquire(ownership.resolve(directory));
      } finally {
        ownership.end();
      }
    }

    void skipLaunch() {
      var empty = new ProcessRunner.Evidence(OptionalInt.empty(), new byte[0], new byte[0]);
      finished(new ProcessRunner.Cancelled(empty, ProcessRunner.Lifecycle.notLaunched()));
      returned(cancelledOutcome());
    }

    @Override
    public void checkTarget() throws IOException {
      if (read == null) return;
      if (launchWithdrawn()) throw new IOException("The command was cancelled.");
      serverProblem = read.problem();
      if (serverProblem != null) throw new IOException(serverProblem.message());
      if (folder == null || !folder.matches(read.invocation().directory()))
        throw new IOException(StartProblems.SITE_FOLDER_CHANGED);
    }

    @Override
    public void event(StreamingRunner.Event event) {
      receivedLine = true;
      entry().event(event);
      if (!closed && command == this && !cancelled() && progress != null) progress.accept(event);
    }

    @Override
    public void finished(ProcessRunner.Result result) {
      lifecycle = result.lifecycle();
      if (lifecycle.releaseBlocked()) {
        lifecycle
            .terminationConfirmation()
            .ifPresent(stage -> stage.thenRunAsync(this::finish, SwingUtilities::invokeLater));
        entry().holdForTermination();
      } else {
        entry().finished(result);
      }
      finish();
    }

    private void returned(EngineOutcome<T> result) {
      outcome = result;
      // StreamingRunner queues its result before returning. If delivery spans batches, the
      // first batch has delivered a line by now. Preflight can return without using the runner.
      if (!receivedLine || lifecycle != null) finish();
    }

    private void finish() {
      if (command != this || outcome == null) return;
      boolean uncertain = lifecycle != null && lifecycle.releaseBlocked();
      // Only a lifecycle that was reported can leave the outcome uncertain.
      if (uncertain && !Objects.requireNonNull(lifecycle).terminationConfirmed()) return;
      var settled = outcome;
      outcome = null;
      // A late exit releases the site. It cannot make previously captured output usable.
      try {
        if (uncertain) entry().finishWithUnknownOutcome();
        else if (settled instanceof EngineOutcome.Done<?> && lifecycle == null)
          entry().completedWithoutEvents();
        else entry().settle("The command did not start.");
      } catch (RuntimeException | Error failure) {
        command = null;
        throw failure;
      } finally {
        if (lease != null) lease.release();
      }
      verifyResult(settled, uncertain);
    }

    private void verifyResult(EngineOutcome<T> settled, boolean uncertain) {
      if (closed || read == null || serverProblem != null) {
        deliver(settled, uncertain, serverProblem);
        return;
      }
      // Check after the Run pane has seen the process finish. The wizard retains the command
      // through this read so Back and cancellation cannot race the continuation.
      Thread.ofVirtual()
          .name("studio-check-wizard-result")
          .start(() -> {
            var problem = closed ? null : read.problem();
            SwingUtilities.invokeLater(() -> deliver(settled, uncertain, problem));
          });
    }

    private void deliver(EngineOutcome<T> settled, boolean uncertain, @Nullable Problem problem) {
      var completed = new CommandResult<>(settled, cancelled(), uncertain, problem);
      command = null;
      if (closed) return;
      if (problem != null) invalidateDestination();
      changed.run();
      if (!closed) done.accept(completed);
    }
  }
}
