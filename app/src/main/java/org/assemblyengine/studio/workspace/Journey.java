package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.EngineOutcome;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.ServerInfo;
import org.assemblyengine.studio.cli.StreamingRunner;
import org.assemblyengine.studio.contracts.ServerConfiguration.Server;
import org.assemblyengine.studio.contracts.ServersFile;
import org.assemblyengine.studio.contracts.SiteFile;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.ui.FilePickers;

/// What a person has chosen so far on the way from a server to a site, and what the steps use to
/// ask for more: the Engine to run, the dialogs, and the Run pane's log.
///
/// A step reads and sets the fields on the event thread. Nothing here writes to disk by itself; the
/// steps do, each when the person confirms it, and the fetch step records trust for the site the
/// wizard made once it is finished (see [#trustMadeSite]).
final class Journey {
  /// Shows the change to `servers.json` for confirmation, and calls `written` once it is written.
  /// The production editor is [ServerEditPanel]; a test replaces it.
  @FunctionalInterface
  interface Editor {
    void edit(
        Component parent,
        ServersFile file,
        ServerEditPanel.Mode mode,
        Server selected,
        String newSite,
        Runnable written);
  }

  /// Asks for a file or a folder. A test replaces it, since a chooser needs a person.
  interface Browser {
    Optional<Path> folder(Component parent, String title, String result, Path start);

    Optional<Path> file(
        Component parent, String title, String result, Path start, String extension);

    /// Asks for the engine, which is a folder or the `ae` file in it. A test that has no engine to
    /// choose gives the folder it would.
    default Optional<Path> engine(Component parent, String title) {
      return file(parent, title, "Use this engine", null, null);
    }
  }

  /// The choosers of the platform.
  static final Browser CHOOSERS =
      new Browser() {
        public Optional<Path> folder(Component parent, String title, String result, Path start) {
          return FilePickers.folder(parent, title, result, start);
        }

        public Optional<Path> file(
            Component parent, String title, String result, Path start, String extension) {
          return extension == null
              ? FilePickers.file(parent, title, result, start)
              : FilePickers.file(parent, title, result, start, extension);
        }
      };

  final StudioPreferences preferences;
  final Editor editor;
  final Browser browser;
  final Supplier<Optional<Engine>> finder;
  final RunLog log = new RunLog();
  final GameAssets games;
  private final Consumer<Path> openSite;

  Component owner;
  Runnable changed = () -> {};
  Runnable advance = () -> {};
  Runnable close = () -> {};

  Engine engine;
  boolean searching = true;

  Path serversPath;
  ServersFile serversFile;
  boolean newServer;
  String serverName;

  Path parent;
  String siteName;
  Path siteFolder;
  boolean siteCreated;
  // Whether the folder did not exist before the site step made it. An empty folder that was already
  // there is someone else's, so the site in it is not trusted without asking.
  boolean siteFolderMade;
  // The folder the site step made, as it was just after it was made, so trust is never given to a
  // folder that was replaced, moved or reached through a changed link since.
  SiteFile.FolderIdentity siteIdentity;
  // Run just before the site's folder is made. A test makes the folder appear there.
  Runnable beforeSiteFolder = () -> {};
  // The account Studio runs as, which must own the site's folder. A test gives another.
  Supplier<String> currentUser = () -> System.getProperty("user.name");
  // The text written to site.ae, so a later rewrite leaves a file the person changed alone.
  String siteText;

  ServerInfo.Info info;
  ServerInfo.Dimension dimension;

  SiteMemory memory;
  SiteState.Region region;
  final Map<String, SiteState.Region> saved = new LinkedHashMap<>();

  Path archive;
  boolean withoutArchive;

  String manifest;
  String registry;

  private volatile Runnable cancelRunning;

  Journey(
      StudioPreferences preferences,
      Editor editor,
      Browser browser,
      Supplier<Optional<Engine>> finder,
      Consumer<Path> openSite) {
    this.preferences = preferences;
    this.editor = editor;
    this.browser = browser;
    this.finder = finder;
    this.openSite = openSite;
    this.games = GameAssets.in(preferences.directory());
  }

  /// The server the person chose, as the file held it when it was read.
  Server server() {
    if (serversFile == null || serverName == null) return null;
    return serversFile.configuration().servers().stream()
        .filter(candidate -> candidate.name().equals(serverName))
        .findFirst()
        .orElse(null);
  }

  /// Opens the site in a workspace window, which starts the language service for a trusted site and
  /// asks about any other.
  void open() {
    openSite.accept(siteFolder);
  }

  /// The stores the fetch writes into the site's `.ae` folder. Anything else there, such as the
  /// components an `ae.lock` names, was not put there by this wizard.
  private static final Set<String> FETCH_STORES =
      Set.of("snapshots", "registry", "manifests", "fetches");

  /// Records the site as trusted, as the Trust this site button does, once the wizard has finished
  /// making it. Returns whether it did.
  ///
  /// Trust lets the engine run code from the site's extensions, so it is given only to a folder
  /// that holds nothing but what this wizard put there: the site step made the folder itself, it is
  /// still that folder at the same real path, the person running Studio owns it, nobody else can
  /// replace it (see [#safelyHeld]), `site.ae` is still the text Studio wrote, and nothing is
  /// beside it but the `.ae` folder holding only the stores the fetch writes. Anything else, such
  /// as an `ae.lock`, a `.ae/components` folder or a changed `site.ae`, leaves the site to be asked
  /// about when it opens.
  boolean trustMadeSite() {
    if (!siteCreated || !siteFolderMade || siteIdentity == null || siteText == null) return false;
    try {
      if (!siteIdentity.equals(SiteFile.FolderIdentity.of(siteFolder))) return false;
      // The real path, as the workspace window looks trust up by it.
      var real = siteIdentity.real();
      if (!Files.getOwner(real, LinkOption.NOFOLLOW_LINKS).getName().equals(currentUser.get())
          || !safelyHeld(real, currentUser.get())) return false;
      if (!hasOnlyWizardFiles(real)) return false;
      preferences
          .setSiteTrustObserved(real, true)
          .exceptionally(failure -> {
            // This window's preferences still hold the answer; a later run of Studio asks.
            System.getLogger(Journey.class.getName())
                .log(System.Logger.Level.WARNING, "Could not save trust for " + real, failure);
            return null;
          });
      return true;
    } catch (IOException | RuntimeException unreadable) {
      return false;
    }
  }

  private boolean hasOnlyWizardFiles(Path real) throws IOException {
    var file = real.resolve(SiteFile.NAME);
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
        || !Files.readString(file).equals(siteText)) return false;
    var stores = real.resolve(".ae");
    try (var entries = Files.list(real)) {
      if (!entries.allMatch(
          entry ->
              entry.equals(file)
                  || (entry.equals(stores) && Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS))))
        return false;
    }
    if (!Files.exists(stores, LinkOption.NOFOLLOW_LINKS)) return true;
    try (var entries = Files.list(stores)) {
      return entries.allMatch(entry ->
          FETCH_STORES.contains(entry.getFileName().toString())
              && Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS));
    }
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

  /// Whether a command is running.
  boolean running() {
    return cancelRunning != null;
  }

  /// Ends the running command, if there is one.
  void cancelRunning() {
    var cancel = cancelRunning;
    if (cancel != null) cancel.run();
  }

  /// One command, shown in the Run pane while it runs.
  ///
  /// @param title what the run is for, as the pane lists it
  /// @param invocation the command, whose preview the pane shows
  /// @param canceller ends the command's process
  /// @param work runs the command off the event thread, handing its lines to the listener it is
  ///   given
  /// @param done receives the outcome on the event thread, after the pane has every line
  /// @param progress told of each line on the event thread, or null
  <T> void run(
      String title,
      Invocation invocation,
      Runnable canceller,
      Function<StreamingRunner.Listener, EngineOutcome<T>> work,
      Consumer<EngineOutcome<T>> done,
      Consumer<StreamingRunner.Event> progress) {
    if (running()) throw new IllegalStateException("a command is already running");
    var entry = log.start(title, invocation.preview(), canceller);
    cancelRunning = entry::cancel;
    changed.run();
    var tee =
        new StreamingRunner.Listener() {
          public void event(StreamingRunner.Event event) {
            entry.event(event);
            if (progress != null) progress.accept(event);
          }

          public void finished(org.assemblyengine.studio.cli.ProcessRunner.Result result) {
            entry.finished(result);
          }
        };
    Thread.ofVirtual()
        .name("studio-start-from-server")
        .start(() -> {
          EngineOutcome<T> outcome;
          try {
            outcome = work.apply(tee);
          } catch (RuntimeException failure) {
            outcome =
                new EngineOutcome.NotRun<>("The command could not start.", failure.toString());
          }
          var result = outcome;
          // Queued after the lines and the end the runner posted, so the pane is complete.
          SwingUtilities.invokeLater(() -> {
            entry.settle("The command did not start.");
            cancelRunning = null;
            changed.run();
            done.accept(result);
          });
        });
  }

  /// Runs `task` on the event thread now, or later when called from another thread.
  static void onEventThread(Runnable task) {
    if (SwingUtilities.isEventDispatchThread()) task.run();
    else SwingUtilities.invokeLater(task);
  }
}
