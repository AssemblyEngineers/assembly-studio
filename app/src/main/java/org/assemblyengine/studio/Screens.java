package org.assemblyengine.studio;

import java.awt.Component;
import java.awt.Container;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.Frame;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.LayoutFocusTraversalPolicy;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.AppWindows;
import org.assemblyengine.studio.actions.CommandPalette;
import org.assemblyengine.studio.actions.HelpDialogs;
import org.assemblyengine.studio.actions.KeyBindings;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.ReduceMotion;
import org.assemblyengine.studio.actions.SettingsDialog;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.actions.WorldLabels;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.SiteCommandOwnership;
import org.assemblyengine.studio.cli.WorldConversion;
import org.assemblyengine.studio.cli.WorldInspect;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lifecycle.QuitCoordinator;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.settings.StudioPreferences.RecentSite;
import org.assemblyengine.studio.shell.NewWorldDialog;
import org.assemblyengine.studio.shell.WelcomeClose;
import org.assemblyengine.studio.shell.WelcomePanel;
import org.assemblyengine.studio.shell.WorldConversionDialog;
import org.assemblyengine.studio.shell.WorldOpening;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.AppIcon;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FilePickers;
import org.assemblyengine.studio.ui.Messages;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.workspace.ConversionSession;
import org.assemblyengine.studio.workspace.WorkspaceFrame;
import org.assemblyengine.studio.workspace.WorkspaceView;
import org.assemblyengine.studio.workspace.WorkspaceWriters;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.plan.PlanBrowser;
import org.assemblyengine.studio.workspace.setup.NewWorld;
import org.assemblyengine.studio.workspace.setup.StartFromServer;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.jspecify.annotations.Nullable;

/// Builds the welcome and workspace screens.
///
/// Each screen is a panel first, so the screenshot tests can paint it without a window, and the app
/// puts it in a frame with its menu bar.
public final class Screens {
  private static final long EXIT_TIMEOUT_MILLIS = 2_000;
  private static final int WELCOME_WIDTH = 1440;
  private static final int WELCOME_HEIGHT = 900;
  private static final Object WORKSPACE_SITE = new Object();
  private static final int WELCOME_MINIMUM_WIDTH = 960;
  private static final int WELCOME_MINIMUM_HEIGHT = 640;

  private final Path root;
  private final WorldOpening worlds;

  private String openTitle() {
    return worlds == WorldOpening.WORLDS ? "Open world or site" : "Open site";
  }

  private final ExampleSite example;
  private final @Nullable StudioPreferences preferences;
  private final QuitCoordinator quit;
  private final SiteCommandOwnership ownership = new SiteCommandOwnership();
  private final MutationRuns mutationRuns;
  private final LocalCommandRuns localCommandRuns = new LocalCommandRuns(ownership);
  private final SessionOperations operations = new SessionOperations();
  private final WorkspaceWriters writers = new WorkspaceWriters();
  private final Runnable exit;
  private final @Nullable Runnable hardExit;
  private final Set<SiteOpening> opening = new LinkedHashSet<>();
  // A modal dialog runs a nested event loop. A second opening may have already read the same
  // unmarked state before the first notice was acknowledged.
  private final Set<Path> conversionNotices = new LinkedHashSet<>();
  private final Map<WorkspaceFrame, OpenSite> openSites = new LinkedHashMap<>();
  private final ReopenAfterQuit reopenAfterQuit;
  private boolean starting;
  private boolean converting;
  private @Nullable StartupActivation startupActivation;
  private @Nullable JFrame welcomeFrame;
  private final WelcomeReturn welcomeReturn;
  private final ExecutorService preferenceWrites;
  private @Nullable PreferenceWrite latestRecentWrite;
  private @Nullable PreferenceWrite latestThemeWrite;

  /// @param root the source directory containing the screen previews' `demo` folder
  public Screens(Path root) {
    this(root, null);
  }

  /// @param root the application or source directory containing the supplied `demo` folder
  public Screens(Path root, @Nullable StudioPreferences preferences) {
    this(root, preferences, () -> System.exit(0), Screens::haltProcess);
  }

  /// @param exit ends the process once a quit requested from inside Studio has closed everything
  Screens(Path root, @Nullable StudioPreferences preferences, Runnable exit) {
    this(root, preferences, exit, null);
  }

  private Screens(
      Path root,
      @Nullable StudioPreferences preferences,
      Runnable exit,
      @Nullable Runnable hardExit) {
    this(
        root,
        preferences,
        exit,
        new QuitCoordinator(),
        Executors.newSingleThreadExecutor(
            Thread.ofVirtual().name("studio-preferences-", 0).factory()),
        hardExit);
  }

  Screens(
      Path root,
      @Nullable StudioPreferences preferences,
      Runnable exit,
      QuitCoordinator quit,
      ExecutorService preferenceWrites) {
    this(root, preferences, exit, quit, preferenceWrites, null);
  }

  Screens(
      Path root,
      @Nullable StudioPreferences preferences,
      Runnable exit,
      QuitCoordinator quit,
      ExecutorService preferenceWrites,
      @Nullable Runnable hardExit) {
    this(root, preferences, exit, quit, preferenceWrites, hardExit, ReopenAfterQuit.forDesktop());
  }

  Screens(
      Path root,
      @Nullable StudioPreferences preferences,
      Runnable exit,
      QuitCoordinator quit,
      ExecutorService preferenceWrites,
      @Nullable Runnable hardExit,
      ReopenAfterQuit reopenAfterQuit) {
    this(
        root,
        preferences,
        exit,
        quit,
        preferenceWrites,
        hardExit,
        reopenAfterQuit,
        WorldOpening.WORLDS);
  }

  Screens(
      Path root,
      @Nullable StudioPreferences preferences,
      Runnable exit,
      QuitCoordinator quit,
      ExecutorService preferenceWrites,
      @Nullable Runnable hardExit,
      ReopenAfterQuit reopenAfterQuit,
      WorldOpening worlds) {
    this.root = root;
    this.worlds = worlds;
    example = new ExampleSite(root);
    this.preferences = preferences;
    mutationRuns =
        new MutationRuns(ownership, preferences == null ? null : preferences.directory());
    this.exit = exit;
    this.hardExit = hardExit;
    this.quit = quit;
    this.preferenceWrites = preferenceWrites;
    this.reopenAfterQuit = reopenAfterQuit;
    welcomeReturn =
        new WelcomeReturn(
            () -> Arrays.stream(Window.getWindows()).anyMatch(Window::isShowing),
            () -> starting,
            reopenAfterQuit,
            this::showWelcome);
    registerOperationQuitGuard(quit, operations);
  }

  static void registerOperationQuitGuard(QuitCoordinator quit, SessionOperations operations) {
    quit.register(done ->
        done.accept(new QuitCoordinator.PreparedClose(() -> !operations.pending(), () -> {})));
  }

  /// Makes the Window menu's welcome item and a click on the Dock icon bring the welcome window
  /// back, and shows it again whenever the last window closes.
  public void installWelcomeReturn() {
    AppWindows.onWelcome(this::showWelcome);
    welcomeReturn.installDockClick();
  }

  void showStartupSites() {
    starting = true;
    startupActivation =
        new StartupActivation(
            () -> KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusedWindow() != null,
            () ->
                !reopenAfterQuit.quitting()
                    && openSites.keySet().stream().anyMatch(Window::isShowing),
            Screens::requestForeground);
    launchSavedSites(
            Objects.requireNonNull(preferences, "StudioMain opens saved sites with preferences"),
            this::showWelcome,
            site -> openWorkspace(new SiteSelection(site.path(), site.demo(), null), null))
        .whenComplete((ignored, failure) ->
            SwingUtilities.invokeLater(() -> {
              starting = false;
              Objects.requireNonNull(startupActivation, "shown just above").launched();
            }));
  }

  private static void requestForeground() {
    if (!Desktop.isDesktopSupported()) return;
    var desktop = Desktop.getDesktop();
    if (desktop.isSupported(Desktop.Action.APP_REQUEST_FOREGROUND))
      desktop.requestForeground(false);
  }

  static final class StartupActivation {
    private final BooleanSupplier focused;
    private final BooleanSupplier showing;
    private final Runnable foreground;
    private int pending;
    private boolean launched;
    private boolean opened;
    private boolean settled;

    StartupActivation(BooleanSupplier focused, BooleanSupplier showing, Runnable foreground) {
      this.focused = focused;
      this.showing = showing;
      this.foreground = foreground;
    }

    void starting() {
      pending++;
    }

    void opened() {
      opened = true;
    }

    void finished() {
      pending--;
      settle();
    }

    void launched() {
      launched = true;
      settle();
    }

    private void settle() {
      if (settled || !launched || pending != 0) return;
      settled = true;
      if (opened && showing.getAsBoolean() && !focused.getAsBoolean()) foreground.run();
    }
  }

  static CompletableFuture<Void> launchSavedSites(
      StudioPreferences preferences, Runnable welcome, Consumer<RecentSite> open) {
    return preferences
        .loaded()
        .thenCompose(ignored -> {
          var sites = preferences.startupSites();
          return CompletableFuture.supplyAsync(
                  () -> sites.stream().anyMatch(site -> Files.notExists(site.path())))
              .completeOnTimeout(true, 2, TimeUnit.SECONDS)
              .exceptionally(failure -> true)
              .thenApply(missing -> missing ? List.<RecentSite>of() : sites);
        })
        .thenAcceptAsync(
            sites -> {
              if (sites.isEmpty()) welcome.run();
              else sites.forEach(open);
              StudioDiagnostics.stage("first-window-shown");
            },
            SwingUtilities::invokeLater);
  }

  /// The welcome window: the one that is open, brought forward, or a new one.
  void showWelcome() {
    if (reopenAfterQuit.quitting()) return;
    if (welcomeFrame != null && welcomeFrame.isDisplayable()) {
      raise(welcomeFrame);
      return;
    }
    welcome().setVisible(true);
  }

  private static void raise(JFrame frame) {
    int state = frame.getExtendedState();
    if ((state & Frame.ICONIFIED) != 0) frame.setExtendedState(state & ~Frame.ICONIFIED);
    frame.toFront();
    frame.requestFocus();
  }

  public void installNativeQuitHandler() {
    QuitCoordinator.installNativeHandler(this::requestQuit);
  }

  /// The quit from Studio's own menu and keys. The system's quit ends the process itself once the
  /// handler agrees, so this one must too: leaving it to the runtime to notice that the last window
  /// has closed lets any stray Swing timer keep Studio running with no window.
  void requestQuit() {
    requestQuit(exit, () -> {});
  }

  boolean quitBlockedByWork() {
    return converting || operations.pending();
  }

  private void requestQuit(Runnable completed, Runnable cancelled) {
    if (reopenAfterQuit.quitting()) {
      cancelled.run();
      return;
    }
    List.copyOf(opening).forEach(SiteOpening::abandon);
    if (quitBlockedByWork()) {
      Messages.problem(
          null,
          "Quit Studio",
          converting
              ? "If a conversion review is open, choose Cancel there. "
                  + "Wait for Studio to finish, then quit again."
              : "Site and file operations are still running.\nWait for them to finish before quitting.");
      cancelled.run();
      return;
    }
    if (!localCommandRuns.prepareQuit()) {
      showCommandQuitProblem();
      cancelled.run();
      return;
    }
    reopenAfterQuit.beginQuit();
    var sitesAtQuit =
        openSites.entrySet().stream()
            .filter(entry -> entry.getKey().isDisplayable())
            .map(Map.Entry::getValue)
            .filter(site -> !site.example())
            .map(OpenSite::recent)
            .distinct()
            .toList();
    quit.requestQuit(
        () -> finishQuit(completed),
        () -> {
          localCommandRuns.resumeAfterQuit();
          boolean reopen = reopenAfterQuit.cancelQuit();
          cancelled.run();
          if (reopen) welcomeReturn.showIfNoWindow();
        },
        () -> {
          if (preferences != null) preferences.rememberOpenSites(sitesAtQuit);
          // Settings and native choosers do not participate in unsaved-work approval.
          for (var window : Window.getWindows()) {
            if (window.isDisplayable()) window.dispose();
          }
        },
        done -> {
          var preferencesSaved = pendingPreferences();
          preferenceWrites.shutdown();
          WorkspaceFrame.closeWrites(preferencesSaved).finishQuit(done);
        },
        hardExit == null ? null : this::forceQuit);
  }

  private void finishQuit(Runnable completed) {
    reopenAfterQuit.exiting();
    if (hardExit == null) completed.run();
    else exitProcess(completed, this::forceQuit);
  }

  private void forceQuit() {
    reopenAfterQuit.exiting();
    Objects.requireNonNull(hardExit, "force quit is offered only when there is one").run();
  }

  private void showCommandQuitProblem() {
    var owner =
        Arrays.stream(Window.getWindows())
            .filter(WorkspaceFrame.class::isInstance)
            .map(WorkspaceFrame.class::cast)
            .filter(frame ->
                frame.isShowing()
                    && frame.getRootPane().getClientProperty(WORKSPACE_SITE) instanceof Path site
                    && ownership.blocked(site))
            .findFirst()
            .orElse(null);
    var problem =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
            .heading("A command is preparing or may still be running.")
            .intro(
                "Check the command and stop it if it is running before quitting. If Studio can’t stop it, stop the process and its children. The output does not prove what changed in the world.");
    if (owner != null && owner.getContentPane() instanceof WorkspaceView view) {
      boolean worldCommand =
          owner.getRootPane().getClientProperty(WORKSPACE_SITE) instanceof Path site
              && mutationRuns.leaseHolder(site).isPresent();
      String action = worldCommand ? "server.recovery" : "view.runs";
      var run = problem.primary(worldCommand ? "Inspect saved command results" : "Open run");
      run.putClientProperty("studio.actionId", action);
      run.setName("quitOpenRun");
      run.addActionListener(event -> {
        problem.dismiss();
        owner.toFront();
        if (worldCommand || !view.showBlockingLocalRun()) MenuBars.dispatch(view, action);
      });
    }
    problem.showModal(owner, "Quit Studio");
  }

  private CompletableFuture<Void> pendingPreferences() {
    var screenWrites = CompletableFuture.runAsync(() -> {}, preferenceWrites);
    return preferences == null
        ? screenWrites
        : screenWrites.thenCompose(ignored -> preferences.flushWrites());
  }

  static void exitProcess() {
    exitProcess(() -> System.exit(0), Screens::haltProcess);
  }

  static void exitProcess(Runnable completed, Runnable hardExit) {
    // Native performQuit can call System.exit too. Keep the EDT available for a late reopen.
    Thread.ofPlatform()
        .name("studio-process-exit")
        .start(() -> completeProcessExit(completed, hardExit));
  }

  private static void completeProcessExit(Runnable completed, Runnable hardExit) {
    // A foreign JVM shutdown hook can block even after Studio has disposed its own windows.
    var timer = new Timer("studio-final-exit", true);
    timer.schedule(
        new TimerTask() {
          @Override
          public void run() {
            Thread.ofVirtual()
                .start(() ->
                    System.err.println(
                        "WARNING: Confirmed process exit exceeded its deadline; halting Studio"));
            hardExit.run();
          }
        },
        EXIT_TIMEOUT_MILLIS);
    try {
      // AppKit posts reopen callbacks to the EDT. In particular, one can be queued behind
      // window disposal while cleanup finishes and schedules this exit.
      SwingUtilities.invokeAndWait(() -> {});
      SwingUtilities.invokeAndWait(() -> {});
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      StudioDiagnostics.record("quit event queue drain interrupted");
    } catch (InvocationTargetException failure) {
      StudioDiagnostics.record("quit event queue drain failed: " + failure);
    }
    // The regular diagnostics writer is asynchronous and may not run before JVM shutdown.
    System.err.println(
        Instant.now()
            + " Studio quit initiating process exit pid="
            + ProcessHandle.current().pid());
    try {
      completed.run();
    } finally {
      timer.cancel();
    }
  }

  private static void haltProcess() {
    Runtime.getRuntime().halt(0);
  }

  public void openDemo(Path site) {
    openWorkspace(new SiteSelection(site, true, null), null);
  }

  /// The welcome screen's content.
  ///
  /// @param openSite called with the folder of the site the user chooses
  public WelcomePanel welcomePanel(Consumer<Path> openSite) {
    return new WelcomeActions(null, selection -> openSite.accept(selection.path())).createPanel();
  }

  private List<RecentSite> welcomeRecents() {
    if (preferences != null) return preferences.recentSites();
    // The preview home file is Studio's own: an object that lists the recent sites.
    var home =
        Json.object(Objects.requireNonNull(Json.read(root.resolve("demo/studio-home.json"))));
    return Json.array(Objects.requireNonNull(home.get("recent"))).stream()
        .map(path ->
            new RecentSite(root.resolve((String) path).toAbsolutePath().normalize(), null, true))
        .toList();
  }

  /// The workspace's content for a demo site, on a stand-in language server.
  public WorkspaceView workspaceView(Path site) {
    return new WorkspaceView(DemoSite.open(site));
  }

  /// The welcome window. Choosing a recent site replaces it with that site's workspace.
  public JFrame welcome() {
    return welcome(Screens::chooseWorldParent);
  }

  private static Optional<Path> chooseWorldParent(Component owner) {
    return FilePickers.folder(owner, "Where to create the world", "Choose parent folder", null);
  }

  JFrame welcome(Function<Component, Optional<Path>> chooseWorldParent) {
    var frame = new JFrame(MacWelcomeAccessibility.WELCOME_TITLE);
    welcomeFrame = frame;
    AppIcon.applyTo(frame);
    frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
    var unregister = quit.register(WelcomeClose.participant(frame::isDisplayable, frame::dispose));
    frame.addWindowListener(
        new WindowAdapter() {
          @Override
          public void windowClosed(WindowEvent event) {
            unregister.run();
          }
        });
    var actions =
        new WelcomeActions(
            frame,
            selection -> openWorkspace(selection, frame),
            moved -> WelcomeActions.chooseSiteFolder(frame, moved, worlds),
            chooseWorldParent);
    var panel = actions.createPanel();
    frame.setJMenuBar(MenuBars.build(actions));
    KeyBindings.install(
        frame.getRootPane(), JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT, actions);
    frame.setContentPane(panel);
    frame.setFocusTraversalPolicy(
        new LayoutFocusTraversalPolicy() {
          @Override
          public Component getDefaultComponent(Container container) {
            return panel.initialFocus();
          }
        });
    frame.addWindowFocusListener(
        new WindowAdapter() {
          @Override
          public void windowGainedFocus(WindowEvent event) {
            if (!reopenAfterQuit.quitting() && frame.isShowing()) panel.recheckUnreachable();
          }
        });
    frame.addWindowListener(
        new WindowAdapter() {
          @Override
          public void windowOpened(WindowEvent event) {
            StudioDiagnostics.windowPipeline(frame.getGraphicsConfiguration());
            MacWelcomeAccessibility.nameButtons();
          }

          @Override
          public void windowClosed(WindowEvent event) {
            if (!reopenAfterQuit.quitting())
              WorkspaceFrame.closeWrites(pendingPreferences()).keepAliveForWindowClose();
            actions.engine.cancelDiscovery();
            actions.siteActions().close();
          }
        });
    frame.setSize(WELCOME_WIDTH, WELCOME_HEIGHT);
    frame.setMinimumSize(new Dimension(WELCOME_MINIMUM_WIDTH, WELCOME_MINIMUM_HEIGHT));
    frame.setLocationRelativeTo(null);
    return frame;
  }

  /// Opens a real site without blocking the UI thread. Closing the loading window abandons the
  /// result.
  public void openWorkspace(Path site, @Nullable JFrame previous) {
    openWorkspace(new SiteSelection(site, false, null), previous);
  }

  enum SiteMode {
    LOCAL,
    DEMO,
    EXAMPLE
  }

  record SiteSelection(
      Path path,
      SiteMode mode,
      @Nullable Path previousLocation,
      WorldInspection.@Nullable World created,
      WorldConversion.@Nullable Layout reopening) {
    SiteSelection(
        Path path,
        SiteMode mode,
        @Nullable Path previousLocation,
        WorldInspection.@Nullable World created) {
      this(path, mode, previousLocation, created, null);
    }

    SiteSelection(Path path, SiteMode mode, @Nullable Path previousLocation) {
      this(path, mode, previousLocation, null);
    }

    SiteSelection(Path path, boolean demo, @Nullable Path previousLocation) {
      this(path, demo ? SiteMode.DEMO : SiteMode.LOCAL, previousLocation);
    }

    boolean demo() {
      return mode != SiteMode.LOCAL;
    }

    boolean example() {
      return mode == SiteMode.EXAMPLE;
    }
  }

  private record OpenSite(Path path, SiteMode mode, WorldInspection.@Nullable World world) {
    boolean example() {
      return mode == SiteMode.EXAMPLE;
    }

    boolean matches(Path requested, SiteSelection selection) {
      // The example's public location and its working copy identify the same session window.
      if (example() || selection.example()) return example() && selection.example();
      return path.equals(requested);
    }

    RecentSite recent() {
      return new RecentSite(path, null, mode == SiteMode.DEMO);
    }
  }

  private record OpenedSite(
      DemoSite site, SiteMemory.@Nullable Prepared memory, boolean showConversionNotice) {}

  private static boolean showConversionNotice(
      DemoSite site,
      SiteMemory.@Nullable Prepared memory,
      @Nullable StudioPreferences preferences) {
    var world = site.world().orElse(null);
    if (memory == null || world == null || !world.format().converted()) return false;
    try {
      return memory.store().needsConversionNotice(world.format())
          && WorldConversion.undoAvailableOnOpen(
              WorldOpening.engine(preferences, site.root()), world);
    } catch (IOException | RuntimeException unavailable) {
      return false;
    }
  }

  DemoSite readSite(SiteSelection selection) throws IOException {
    return switch (selection.mode()) {
      case EXAMPLE -> example.open();
      case DEMO -> DemoSite.open(selection.path());
      case LOCAL -> {
        if (selection.reopening() != null) yield worlds.reopen(selection.reopening(), preferences);
        yield selection.created() == null
            ? worlds.read(selection.path(), preferences)
            : DemoSite.openWorld(selection.created());
      }
    };
  }

  /// Layouts are keyed by site folder. A sample window has no persistent site preferences because
  /// its folder expires with this session. The theme action still uses Studio's preferences.
  @Nullable StudioPreferences workspacePreferences(SiteSelection selection) {
    return selection.example() ? null : preferences;
  }

  private void openWorkspace(SiteSelection selection, @Nullable JFrame previous) {
    if (reopenAfterQuit.quitting()) return;
    if (converting) {
      Messages.inform(previous, openTitle(), "Wait for the conversion review to finish.");
      return;
    }
    // A site may have been converted since its window opened. Inspect before matching its path.
    if ((worlds == WorldOpening.LEGACY || selection.demo())
        && raiseOpenSite(selection.path().toAbsolutePath().normalize(), selection, previous))
      return;
    if (operations.formatLocked()) {
      Messages.inform(
          previous,
          openTitle(),
          "Studio is formatting and reloading design files.\nWait for it to finish before opening another folder.");
      return;
    }
    var operation = operations.beginRead();
    try {
      new SiteOpening(selection, previous, operation).start();
    } catch (RuntimeException | Error failure) {
      operation.workerExited();
      operation.published();
      throw failure;
    }
  }

  private boolean raiseOpenSite(Path root, SiteSelection selection, @Nullable JFrame previous) {
    return raiseOpenSite(root, selection, previous, null);
  }

  private boolean raiseOpenSite(
      Path root,
      SiteSelection selection,
      @Nullable JFrame previous,
      WorldInspection.@Nullable World world) {
    for (var entry : openSites.entrySet()) {
      var frame = entry.getKey();
      var open = entry.getValue();
      if (!frame.isDisplayable() || !open.matches(root, selection)) continue;
      if (worlds == WorldOpening.WORLDS
          && !selection.demo()
          && (open.world() == null
              ? world != null
              : world == null || !open.world().sameScope(world))) {
        Messages.inform(
            previous,
            openTitle(),
            "The folder has changed since Studio opened it. Close the existing window before opening "
                + root
                + ".");
        return true;
      }
      if (previous != null && previous == welcomeFrame) previous.dispose();
      raise(frame);
      rememberSite(open, selection.previousLocation(), frame);
      return true;
    }
    return false;
  }

  /// Owns one loading dialog and its read on the EDT. The task holds the operation through
  /// publication, including any unsaved-work prompt after the loading dialog closes.
  private final class SiteOpening {
    private final SiteSelection selection;
    private final @Nullable JFrame previous;
    private final @Nullable StartupActivation startup;
    private final DialogScaffold loading;
    private final SiteOpenTask<OpenedSite> worker;

    private SiteOpening(
        SiteSelection selection, @Nullable JFrame previous, SessionOperations.Token operation) {
      this.selection = selection;
      this.previous = previous;
      startup = starting && previous == null ? startupActivation : null;
      loading =
          selection.example()
              ? openingPanel("Studio is opening the example.", null)
              : worlds == WorldOpening.WORLDS && !selection.demo()
                  ? openingPanel(
                      "Studio is opening this folder.",
                      selection.path().toAbsolutePath().normalize().toString())
                  : openingPanel(selection.path());
      worker =
          new SiteOpenTask<>(
              operation, this::readSite, this::isWaiting, this::siteRead, this::readFailed);
    }

    private void start() {
      var unregister =
          quit.register(done ->
              done.accept(new QuitCoordinator.PreparedClose(this::isWaiting, this::abandon)));
      loading.onDismiss(() -> loadingClosed(unregister));
      opening.add(this);
      if (startup != null) startup.starting();
      try {
        var dialog = loading.show(previous, openTitle());
        StudioDiagnostics.windowPipeline(dialog.getGraphicsConfiguration());
        worker.execute();
      } catch (RuntimeException | Error failure) {
        abandon();
        throw failure;
      }
    }

    private boolean isWaiting() {
      return loading.dialog() != null && loading.dialog().isDisplayable();
    }

    private void abandon() {
      loading.dismiss();
    }

    private void loadingClosed(Runnable unregister) {
      if (startup != null) SwingUtilities.invokeLater(startup::finished);
      worker.cancel();
      opening.remove(this);
      unregister.run();
      // Check after disposal and after any workspace publication already queued on the EDT.
      SwingUtilities.invokeLater(() -> showWelcomeIfNoWindows(previous));
    }

    private OpenedSite readSite() throws IOException {
      var opened = Screens.this.readSite(selection);
      if (worlds == WorldOpening.WORLDS && !selection.demo() && ownership.blocked(opened.root()))
        throw new IOException("A command still owns " + opened.root() + ". Wait for it to finish.");
      var memory =
          preferences == null || opened.isDemo()
              ? null
              : SiteMemory.prepare(preferences.siteStatesDirectory(), new SiteScope(opened));
      return new OpenedSite(opened, memory, showConversionNotice(opened, memory, preferences));
    }

    private void siteRead(OpenedSite opened, Runnable publicationDone) {
      var world = opened.site().world().orElse(null);
      var memory = opened.memory();
      if (world != null
          && memory != null
          && opened.showConversionNotice()
          && conversionNotices.add(memory.store().directory())) {
        Messages.inform(
            loading.dialog(),
            "Converted world",
            "Undo conversion ends at the first change, including a design edit. "
                + "Studio keeps the old site’s checkpoints and window settings for use after undo.");
        memory.store().rememberConversionNotice(world.format());
        if (!isWaiting()) {
          publicationDone.run();
          return;
        }
      }
      // The canonical root may already be open even though the selected path did not match.
      if (raiseOpenSite(
          opened.site().root(), selection, previous, opened.site().world().orElse(null))) {
        loading.dismiss();
        publicationDone.run();
        return;
      }
      Runnable publish =
          () -> {
            try {
              // Closing the previous window can let another open publish this site first.
              if (!raiseOpenSite(
                  opened.site().root(), selection, previous, opened.site().world().orElse(null)))
                showWorkspace(opened);
            } finally {
              publicationDone.run();
            }
          };
      if (previous instanceof WorkspaceFrame workspace) {
        loading.dismiss();
        workspace.requestClose(publish, publicationDone);
      } else {
        if (previous != null) previous.dispose();
        // Queue publication before dismissal queues the check for whether to show Welcome.
        SwingUtilities.invokeLater(publish);
        loading.dismiss();
      }
    }

    private void showWorkspace(OpenedSite opened) {
      var site = opened.site();
      var frame =
          new WorkspaceFrame(
              site,
              Screens.this::openAnother,
              Screens.this::saveTheme,
              quit,
              Screens.this::requestQuit,
              workspacePreferences(selection),
              mutationRuns,
              localCommandRuns,
              operations,
              opened.memory(),
              Screens.this::pendingPreferences);
      var open = new OpenSite(site.root(), selection.mode(), site.world().orElse(null));
      trackWorkspaceWindow(frame, open);
      if (worlds == WorldOpening.WORLDS && !selection.demo()) {
        var action =
            open.world() == null ? WorldConversionDialog.CONVERT : WorldConversionDialog.UNDO;
        frame.registerAction(
            action
                .action(() -> reviewConversion(frame, open.path(), action))
                .availableWhen(() ->
                    open.world() != null && !open.world().format().converted()
                        ? "This world was created in the current format."
                        : null));
      }
      frame.place(previous);
      frame.setVisible(true);
      if (startup != null) startup.opened();
      raise(frame);
      SwingUtilities.invokeLater(() -> focusWorkspace(frame));
      StudioDiagnostics.windowPipeline(frame.getGraphicsConfiguration());
      rememberSite(open, selection.previousLocation(), frame);
    }

    private void readFailed(Throwable failure) {
      StudioDiagnostics.record("site open failed type=" + failure.getClass().getSimpleName());
      loading.dismiss();
      if (selection.example()
          && previous != null
          && previous.getContentPane() instanceof WelcomePanel panel) {
        panel.showFeedback(
            "Studio couldn’t open the example. You can still open a site or plan folder.");
        return;
      }
      if (failure instanceof WorldOpening.Interrupted interrupted) {
        var dialog =
            new DialogScaffold(DialogScaffold.Width.WIDE, DialogScaffold.Risk.ORDINARY)
                .heading("Conversion interrupted")
                .intro(Objects.requireNonNull(interrupted.getMessage()))
                .closeLabel("Close");
        dialog
            .primary("Review recovery")
            .addActionListener(event -> {
              dialog.dismiss();
              SwingUtilities.invokeLater(() ->
                  reviewConversion(previous, interrupted.root(), WorldConversionDialog.RECOVER));
            });
        dialog.showModal(previous, openTitle());
        SwingUtilities.invokeLater(() -> showWelcomeIfNoWindows(previous));
        return;
      }
      if (failure.getCause() instanceof NewerWorld.Refused) {
        // Nothing to retry and no advice: only a newer Studio opens it.
        ProblemDetails.show(
            previous,
            openTitle(),
            NewerWorld.TITLE,
            NewerWorld.TEXT,
            failure instanceof IOException ? failure.getMessage() : selection.path().toString(),
            "file.open-site",
            null);
        SwingUtilities.invokeLater(() -> showWelcomeIfNoWindows(previous));
        return;
      }
      boolean timedOut = failure instanceof TimeoutException;
      ProblemDetails.show(
          previous,
          openTitle(),
          (timedOut ? "Studio couldn’t finish reading " : "Studio couldn’t open ")
              + selection.path()
              + ".",
          failure instanceof IOException ? failure.getMessage() : readFailureAdvice(timedOut),
          failure.toString(),
          "file.open-site",
          selection.created() == null ? () -> openWorkspace(selection, previous) : null);
      SwingUtilities.invokeLater(() -> showWelcomeIfNoWindows(previous));
    }

    private String readFailureAdvice(boolean timedOut) {
      if (timedOut) return "Check that the folder is responding.";
      if (worlds == WorldOpening.WORLDS && !selection.demo())
        return "Check that you can read the folder and its files.";
      return selection.demo()
          ? "Check that the recorded demo files are available."
          : "Check that you can read the folder and its site.ae file.";
    }
  }

  private void trackWorkspaceWindow(WorkspaceFrame frame, OpenSite site) {
    var path = site.path();
    frame.getRootPane().putClientProperty(WORKSPACE_SITE, path);
    openSites.put(frame, site);
    if (worlds == WorldOpening.WORLDS && site.mode() == SiteMode.LOCAL)
      writers.track(path, frame.writerShutdown());
    frame.addWindowListener(
        new WindowAdapter() {
          @Override
          public void windowClosed(WindowEvent event) {
            openSites.remove(frame);
            if (welcomeFrame != null && welcomeFrame.isDisplayable())
              ((WelcomePanel) welcomeFrame.getContentPane()).recheckClosedSite(path);
            welcomeReturn.windowClosed();
          }
        });
  }

  private static void focusWorkspace(WorkspaceFrame frame) {
    if (!frame.isFocused()
        || KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner() != null) return;
    // Focus is briefly null while the workspace's own request for the editor is in flight. Asking
    // for the window's first control here would replace that request with the toolbar's site
    // button, and a dialog opened next would then give focus back to it.
    if (frame.focusWork()) return;
    var initial = frame.getFocusTraversalPolicy().getDefaultComponent(frame);
    if (initial != null) initial.requestFocusInWindow();
  }

  /// The window shown while Studio reads a site. Cancel abandons the scan without waiting.
  static DialogScaffold openingPanel(Path site) {
    return openingPanel(
        "Studio is opening this site.", site.toAbsolutePath().normalize().toString());
  }

  private static DialogScaffold openingPanel(String heading, @Nullable String location) {
    var scaffold =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
            .heading(heading);
    if (location != null) scaffold.intro(location);
    scaffold
        .body(Prose.small("Cancel to stop opening this folder.", "text-secondary"))
        .closeLabel("Cancel");
    scaffold.closeButton().setToolTipText("Cancel opening this folder.");
    return scaffold;
  }

  private void showWelcomeIfNoWindows(@Nullable JFrame previous) {
    if (previous == null) welcomeReturn.showIfNoWindow();
  }

  private void openAnother(Path site) {
    openWorkspace(site, null);
  }

  private void reviewConversion(@Nullable JFrame owner, Path folder, WorldConversionDialog action) {
    if (converting
        || reopenAfterQuit.quitting()
        || operations.pending()
        || operations.formatLocked()) {
      Messages.inform(owner, action.title(), "Wait for site and file operations to finish.");
      return;
    }
    if (preferences == null) {
      Messages.problem(
          owner, action.title(), "Studio needs its settings folder to check pending work.");
      return;
    }
    String assembly = null;
    if (action == WorldConversionDialog.CONVERT) {
      if (owner == null) return;
      assembly = action.chooseAssembly(owner, folder);
      if (assembly == null || converting || !owner.isDisplayable() || reopenAfterQuit.quitting())
        return;
    }
    converting = true;
    var task = new ConversionTask(action, folder, assembly, preferences);
    Thread.startVirtualThread(task::run);
  }

  /// The worker owns the review and the lease. The event thread owns the windows and the admission
  /// gate, including while a close prompt or a confirmation runs a nested event loop.
  private final class ConversionTask {
    private final WorldConversionDialog action;
    private final Path folder;
    private final @Nullable String assembly;
    private final StudioPreferences settings;
    private WorldConversion.@Nullable Layout reopening;
    private boolean closed;

    ConversionTask(
        WorldConversionDialog action,
        Path folder,
        @Nullable String assembly,
        StudioPreferences settings) {
      this.action = action;
      this.folder = folder;
      this.assembly = assembly;
      this.settings = settings;
    }

    void run() {
      String result = null;
      try {
        result = review();
      } catch (IOException | RuntimeException failure) {
        result = "Studio couldn’t complete the review for " + folder + ".\n" + failure.getMessage();
        for (var extra : failure.getSuppressed()) result += "\n" + extra.getMessage();
      }
      var message = result;
      SwingUtilities.invokeLater(() -> finish(message));
    }

    private @Nullable String review() throws IOException {
      var root = folder.toRealPath();
      var engine = WorldOpening.engine(settings, root);
      // An old Engine cannot inspect a site. Leave its window and any unsaved work alone.
      // The authoritative inspection still runs under the lease after shutdown.
      var inspected = new WorldInspect().readRoot(engine, root);
      if (inspected instanceof WorldInspection.Invalid invalid)
        throw new IOException(root.resolve(invalid.path()) + ": " + invalid.reason());
      if (inspected instanceof WorldInspection.Newer) throw new NewerWorld.Refused();
      switch (action) {
        case CONVERT -> {
          if (!(inspected instanceof WorldInspection.Convertible))
            throw new IOException("Choose an original site folder to convert.");
        }
        case UNDO -> {
          if (!(inspected instanceof WorldInspection.World))
            throw new IOException("Choose a converted world folder to restore.");
        }
        case RECOVER -> {
          if (!(inspected instanceof WorldInspection.Interrupted))
            throw new IOException("Choose a folder with an interrupted conversion or undo.");
        }
      }
      var shutdown = new CompletableFuture<Boolean>();
      var session =
          new ConversionSession(settings, shutdown, writers, layout -> reopening = layout);
      var conversion = new WorldConversion(engine, root, mutationRuns, session);
      SwingUtilities.invokeLater(() -> close(root, shutdown));
      closed = shutdown.join();
      try (var review = action.prepare(conversion, assembly)) {
        var confirmed =
            CompletableFuture.supplyAsync(
                () -> action.confirm(welcomeFrame, review), SwingUtilities::invokeLater);
        if (!confirmed.join()) return null;
        var outcome = review.confirm();
        if (!outcome.refusals().isEmpty())
          return WorldConversionDialog.findings(outcome.refusals());
        var report = outcome.report().orElseThrow();
        return root + "\n" + report.status() + "\n" + report.reason();
      }
    }

    private void close(Path root, CompletableFuture<Boolean> shutdown) {
      if (operations.pending() || operations.formatLocked() || ownership.blocked(root)) {
        shutdown.completeExceptionally(
            new IOException("Wait for the current operation to finish."));
        return;
      }
      var frames =
          openSites.entrySet().stream()
              .filter(
                  entry -> entry.getKey().isDisplayable() && entry.getValue().path().equals(root))
              .map(Map.Entry::getKey)
              .toList();
      if (frames.size() > 1) {
        shutdown.completeExceptionally(new IOException("Close the other windows for " + root));
      } else if (frames.isEmpty()) {
        shutdown.complete(false);
      } else {
        try {
          frames
              .getFirst()
              .requestClose(
                  () -> shutdown.complete(true),
                  () ->
                      shutdown.completeExceptionally(
                          new IOException("Closing the site was cancelled.")));
        } catch (RuntimeException failure) {
          shutdown.completeExceptionally(failure);
        }
      }
    }

    private void finish(@Nullable String message) {
      converting = false;
      var layout = reopening;
      if (layout != null && !ownership.blocked(layout.root())) {
        openWorkspace(new SiteSelection(layout.root(), SiteMode.LOCAL, null, null, layout), null);
      } else if (closed) {
        message =
            Objects.toString(message, "")
                + "\nStudio kept the folder closed. Check "
                + folder
                + " before opening it again.";
      }
      if (message != null) Messages.inform(welcomeFrame, action.title(), message);
      welcomeReturn.showIfNoWindow();
    }
  }

  private void rememberSite(OpenSite site, @Nullable Path previousLocation, JFrame owner) {
    if (preferences == null || site.example()) return;
    var openedAt = Instant.now();
    PreferenceWrite write =
        () ->
            preferences.recordSuccessfulOpen(
                site.path(), openedAt, site.mode() == SiteMode.DEMO, previousLocation);
    latestRecentWrite = write;
    persist(owner, write, () -> write == latestRecentWrite);
  }

  private void saveTheme(Theme theme) {
    StudioTheme.switchTo(theme);
    if (preferences != null) {
      PreferenceWrite write = () -> preferences.setSelectedTheme(theme.id());
      latestThemeWrite = write;
      persist(null, write, () -> write == latestThemeWrite);
    }
  }

  @FunctionalInterface
  private interface PreferenceWrite {
    void run() throws IOException;
  }

  private void persist(@Nullable JFrame owner, PreferenceWrite write, BooleanSupplier current) {
    if (reopenAfterQuit.quitting() || !current.getAsBoolean()) return;
    preferenceWrites.execute(() -> {
      try {
        write.run();
      } catch (IOException failure) {
        SwingUtilities.invokeLater(() -> {
          if (reopenAfterQuit.quitting() || !current.getAsBoolean()) return;
          var cause = failure.getCause();
          ProblemDetails.show(
              owner,
              "Save Studio preferences",
              "Studio couldn’t save your preferences.",
              "Check that you can write to Studio’s settings folder.",
              cause == null ? failure.toString() : failure + "\n" + cause,
              "status.retry",
              () -> persist(owner, write, current));
        });
      }
    });
  }

  /// Only a cancellation with complete cleanup needs no dialog.
  static @Nullable String worldCreationFailure(Throwable failure) {
    var cleanup = failure.getSuppressed();
    if (failure instanceof NewWorld.Cancelled && cleanup.length == 0) return null;
    var detail = new StringBuilder(failure.toString());
    for (var retained : cleanup) detail.append("\n").append(retained.getMessage());
    return detail.toString();
  }

  /// Welcomes without starting any process; discovery only inspects engine files.
  final class WelcomeActions implements ActionContext {
    private final @Nullable JFrame frame;
    private final Consumer<SiteSelection> open;
    private final WorkspaceEngine engine;
    private final Function<@Nullable Path, Optional<Path>> browseSite;
    private final Function<Component, Optional<Path>> chooseWorldParent;
    private final SiteActions actions = new SiteActions();
    private @Nullable WelcomePanel panel;

    private WelcomeActions(@Nullable JFrame frame, Consumer<SiteSelection> open) {
      this(frame, open, moved -> chooseSiteFolder(frame, moved, worlds));
    }

    WelcomeActions(
        @Nullable JFrame frame,
        Consumer<SiteSelection> open,
        Function<@Nullable Path, Optional<Path>> browseSite) {
      this(frame, open, browseSite, Screens::chooseWorldParent);
    }

    private WelcomeActions(
        @Nullable JFrame frame,
        Consumer<SiteSelection> open,
        Function<@Nullable Path, Optional<Path>> browseSite,
        Function<Component, Optional<Path>> chooseWorldParent) {
      this.frame = frame;
      this.open = open;
      this.browseSite = browseSite;
      this.chooseWorldParent = chooseWorldParent;
      engine = WorkspaceEngine.forWindow(preferences, frame, this::status);
      engine.bindSettings(() -> run("engine.settings"));
      if (worlds == WorldOpening.WORLDS) {
        for (var action : WorldConversionDialog.values()) {
          actions.register(
              action
                  .action(() -> {
                    var owner = window();
                    FilePickers.folder(owner, action.title(), "Choose folder", null)
                        .ifPresent(folder -> reviewConversion(owner, folder, action));
                  })
                  .availableWhen(this::newWorldUnavailable));
        }
        actions.register(
            SiteActions.SiteAction.of(NewWorldDialog.ID, "New world…", this::newWorld)
                .withKeys("shift meta N", "shift ctrl N")
                .inMenu("File")
                .availableWhen(this::newWorldUnavailable));
      }
      // A window-local registration limits the example's shortcut to Welcome.
      actions.register(
          SiteActions.SiteAction.of(
                  WelcomePanel.OPEN_EXAMPLE,
                  "Open sample",
                  () ->
                      open.accept(new SiteSelection(example.sourceSite(), SiteMode.EXAMPLE, null)))
              .withKeys("shift meta E", "shift ctrl E")
              .inMenu("File"));
    }

    WelcomePanel createPanel() {
      var loaded = preferences == null ? null : preferences.loaded();
      boolean loading = loaded != null && !loaded.isDone();
      panel = new WelcomePanel(loading ? null : welcomeRecents(), this, worlds);
      Runnable refreshRecents =
          () -> {
            if (frame == null || frame.isDisplayable()) {
              Objects.requireNonNull(panel).updateRecents(welcomeRecents());
            }
          };
      if (preferences != null) {
        var unsubscribe = preferences.onRecentSitesChanged(refreshRecents);
        if (frame != null)
          frame.addWindowListener(
              new WindowAdapter() {
                @Override
                public void windowClosed(WindowEvent event) {
                  unsubscribe.run();
                }
              });
      }
      if (loading)
        Objects.requireNonNull(loaded).thenRunAsync(refreshRecents, SwingUtilities::invokeLater);
      else if (preferences != null) {
        Objects.requireNonNull(panel).updateRecents(welcomeRecents());
      }
      engine.onChange(() ->
          Objects.requireNonNull(panel)
              .refreshActions(
                  preferences != null && !engine.searching() && engine.current().isEmpty()));
      engine.locate();
      return panel;
    }

    @Override
    public Runnable onAvailabilityChanged(Runnable listener) {
      return engine.onChange(listener);
    }

    @Override
    public @Nullable Window actionWindow() {
      return frame;
    }

    @Override
    public String actionName(StudioAction action) {
      return worlds == WorldOpening.WORLDS ? WorldLabels.opening(action) : action.name();
    }

    @Override
    public SiteActions siteActions() {
      return actions;
    }

    @Override
    public boolean isActionSelected(String id) {
      return switch (id) {
        case "app.reopen-sites" -> preferences == null || preferences.reopenSitesAtStartup();
        case "view.show-commands" -> preferences != null && preferences.showCommands();
        case "app.skip-solve-preview" -> preferences != null && preferences.skipSolvePreview();
        case ReduceMotion.ID -> ReduceMotion.selected();
        default -> false;
      };
    }

    @Override
    public void run(String id) {
      if (unavailableReason(id) != null) return;
      status(null);
      if (actions.has(id)) {
        actions.run(id);
        return;
      }
      switch (id) {
        case "window.close",
            "window.minimize",
            "window.zoom",
            "window.full-screen",
            "window.bring-all-to-front",
            "window.welcome",
            "window.next" ->
            MenuBars.runWindowAction(id, this);
        case "app.palette" -> CommandPalette.show(window(), this);
        case "app.settings" -> showSettings(null);
        case "app.reopen-sites" -> {
          try {
            savedPreferences().setReopenSitesAtStartup(!savedPreferences().reopenSitesAtStartup());
          } catch (IOException failure) {
            status("Studio couldn’t save your startup setting.");
          }
        }
        case "view.show-commands" ->
            savedPreferences().setShowCommands(!savedPreferences().showCommands());
        case "app.skip-solve-preview" ->
            savedPreferences().setSkipSolvePreview(!savedPreferences().skipSolvePreview());
        case ReduceMotion.ID -> ReduceMotion.toggle();
        case "help.keymap" -> HelpDialogs.showShortcuts(frame, this);
        case "help.view-controls" -> HelpDialogs.showViewControls(frame, this);
        case "help.findings" -> HelpDialogs.showFindingDocumentation(frame);
        case "help.engine" -> HelpDialogs.showEngineDocumentation(frame);
        case "help.about" -> HelpDialogs.showAbout(frame);
        case "file.open-plan" -> PlanBrowser.chooseDirectory(frame, this);
        case "file.start-from-server" ->
            StartFromServer.show(
                frame,
                savedPreferences(),
                ownership,
                site -> open.accept(new SiteSelection(site, false, null)));
        case "file.open-site" -> chooseSite(null);
        case "file.open-recent-site" -> {
          // unavailableReason has refused these commands without a selected site.
          var site = Objects.requireNonNull(Objects.requireNonNull(panel).selectedRecent()).site();
          open.accept(new SiteSelection(site.path(), site.demo(), null));
        }
        case "file.locate-recent-site" ->
            chooseSite(
                Objects.requireNonNull(Objects.requireNonNull(panel).selectedRecent()).site());
        case "file.retry-recent-site" -> Objects.requireNonNull(panel).retrySelectedRecent();
        case "file.toggle-missing-sites" -> Objects.requireNonNull(panel).toggleMissingSites();
        case "file.remove-missing-site" ->
            removeMissingSites(
                List.of(
                    Objects.requireNonNull(Objects.requireNonNull(panel).selectedRecent())
                        .site()
                        .path()));
        case "file.remove-missing-sites" ->
            removeMissingSites(Objects.requireNonNull(panel).missingSites());
        case "engine.settings", "language.choose-engine" ->
            showSettings(SettingsDialog.Page.ENGINE);
        case "language.use-default-engine" -> engine.useDefault();
        case "view.theme-dark" -> saveTheme(Theme.DARK);
        case "view.theme-light" -> saveTheme(Theme.LIGHT);
        case "view.theme-hc" -> saveTheme(Theme.HIGH_CONTRAST);
        case "app.quit" -> requestQuit();
        default -> throw new IllegalArgumentException("No welcome action " + id);
      }
    }

    // Only a test makes the panel without a window, and it opens neither the palette nor Settings.
    private JFrame window() {
      return Objects.requireNonNull(frame, "this command opens over the welcome window");
    }

    // Null opens the real window; a test replaces it to see which page a command asks for.
    private @Nullable Consumer<SettingsDialog.Page> settingsOpener;

    private void showSettings(SettingsDialog.@Nullable Page page) {
      if (settingsOpener != null) {
        settingsOpener.accept(page);
        return;
      }
      SettingsDialog.show(
          window(),
          this,
          engine,
          () -> preferences == null ? null : preferences.agentCommand().orElse(null),
          page);
    }

    /// Replaces what opens the Settings window, so a test can see which page a command asks for.
    void configureSettings(Consumer<SettingsDialog.Page> opener) {
      settingsOpener = opener;
    }

    private void chooseSite(@Nullable RecentSite moved) {
      var oldPath = moved == null ? null : moved.path();
      browseSite
          .apply(oldPath)
          .ifPresent(site -> open.accept(new SiteSelection(site, false, oldPath)));
    }

    private @Nullable String newWorldUnavailable() {
      if (converting) return "Wait for the conversion review to finish.";
      if (operations.formatLocked()) return "Wait for formatting to finish.";
      if (engine.current().isPresent()) return null;
      return engine.searching()
          ? "Looking for the engine…"
          : "Choose an engine before creating a world.";
    }

    private void newWorld() {
      var selected = engine.current().orElseThrow();
      chooseWorldParent
          .apply(window())
          .flatMap(parent -> NewWorldDialog.review(window(), selected, parent))
          .ifPresent(request -> {
            if (reopenAfterQuit.quitting() || !window().isDisplayable()) return;
            if (operations.formatLocked() || !engine.current().equals(Optional.of(selected))) {
              status("Review the world again when the engine is ready.");
              return;
            }
            createWorld(request, selected);
          });
    }

    private void createWorld(NewWorld request, Engine selected) {
      var creation = request.creation(selected);
      var loading =
          new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
              .heading("Creating world")
              .intro(request.root().toString())
              .closeLabel("Cancel");
      loading.onDismiss(creation::cancel);
      loading.show(window(), "New world");
      // A cancelled publication still owns the files until verification or cleanup has finished.
      var operation = operations.begin();
      CompletableFuture.supplyAsync(
              () -> {
                try {
                  return creation.create();
                } catch (IOException failure) {
                  throw new UncheckedIOException(failure);
                }
              },
              Thread.ofVirtual()::start)
          .whenCompleteAsync(
              (world, failure) -> {
                operation.workerExited();
                try {
                  boolean cancelled = loading.dismissed();
                  loading.dismiss();
                  if (failure != null) {
                    var cause = Objects.requireNonNullElse(failure.getCause(), failure);
                    if (cause instanceof UncheckedIOException io)
                      cause = Objects.requireNonNull(io.getCause());
                    String detail = worldCreationFailure(cause);
                    if (detail == null) return;
                    ProblemDetails.show(
                        frame,
                        "New world",
                        cause instanceof NewWorld.Cancelled
                            ? "Studio couldn’t finish cleaning up " + request.root() + "."
                            : "Studio couldn’t create " + request.root() + ".",
                        cause.getMessage(),
                        detail,
                        NewWorldDialog.ID,
                        null);
                  } else if (!cancelled) {
                    open.accept(new SiteSelection(request.root(), SiteMode.LOCAL, null, world));
                  }
                } finally {
                  operation.published();
                }
              },
              SwingUtilities::invokeLater);
    }

    private static Optional<Path> chooseSiteFolder(
        @Nullable Component parent, @Nullable Path moved, WorldOpening worlds) {
      var title = worlds == WorldOpening.WORLDS ? "Open world or site" : "Open site";
      if (moved == null) return FilePickers.folder(parent, title, title, null);
      var name = moved.getFileName();
      return FilePickers.folder(
          parent,
          "Locate " + (name == null ? moved : name),
          worlds == WorldOpening.WORLDS ? "Locate folder" : "Locate site",
          moved.getParent());
    }

    @Override
    public @Nullable String unavailableReason(String id) {
      if (actions.has(id)) return actions.unavailableReason(id);
      Actions.get(id);
      return switch (id) {
        case "window.close",
            "window.minimize",
            "window.zoom",
            "window.full-screen",
            "window.bring-all-to-front",
            "window.welcome",
            "window.next" ->
            MenuBars.windowActionUnavailableReason(id, this);
        case "file.start-from-server" -> serverUnavailableReason();
        case ReduceMotion.ID -> ReduceMotion.unavailableReason();
        case "app.reopen-sites", "view.show-commands", "app.skip-solve-preview" ->
            preferences == null
                ? "Studio can’t save preferences without its settings folder."
                : null;
        case "language.choose-engine" ->
            preferences == null
                ? "Studio can’t save an engine choice without its settings folder."
                : null;
        case "language.use-default-engine" -> engine.defaultEngineUnavailable();
        case "file.open-recent-site", "file.locate-recent-site", "file.retry-recent-site" ->
            recentUnavailableReason(id);
        case "file.toggle-missing-sites" ->
            panel != null && panel.hasMissingGroup() ? null : "No group of missing sites is shown.";
        case "file.remove-missing-site" ->
            preferences == null
                ? "Studio can’t save the list of sites without its settings folder."
                : panel == null
                        || panel.selectedRecent() == null
                        || !(panel.selectedRecent().missing()
                            || panel.selectedRecent().needsNewerStudio())
                    ? "Select a missing site."
                    : null;
        case "file.remove-missing-sites" ->
            preferences == null
                ? "Studio can’t save the list of sites without its settings folder."
                : panel == null || panel.missingSites().isEmpty()
                    ? "No missing site matches the current list."
                    : null;
        case "app.palette",
            "app.settings",
            "engine.settings",
            "help.keymap",
            "help.view-controls",
            "help.findings",
            "help.engine",
            "help.about",
            "file.open-site",
            "file.open-plan",
            "app.quit",
            "view.theme-dark",
            "view.theme-light",
            "view.theme-hc" ->
            null;
        default -> "Open a site to use this command.";
      };
    }

    // StudioMain's windows have preferences, and unavailableReason refuses the toggles without
    // them.
    private StudioPreferences savedPreferences() {
      return Objects.requireNonNull(preferences, "this command needs saved preferences");
    }

    private void removeMissingSites(List<Path> gone) {
      try {
        savedPreferences().forgetRecentSites(gone);
      } catch (IOException failure) {
        status("Studio couldn’t save the list of sites.");
      }
    }

    private @Nullable String recentUnavailableReason(String id) {
      var recent = panel == null ? null : panel.selectedRecent();
      if (recent == null) return "Select a recent site.";
      if (recent.needsNewerStudio()) return NewerWorld.TITLE + ".";
      return switch (id) {
        case "file.open-recent-site" ->
            recent.available()
                ? null
                : recent.unreachable()
                    ? "Can’t reach this folder: " + recent.site().path()
                    : recent.checking()
                        ? "Checking this folder."
                        : worlds == WorldOpening.WORLDS
                            ? "Choose a site, world or assembly folder."
                            : "Choose the folder that contains site.ae.";
        case "file.retry-recent-site" ->
            recent.unreachable()
                ? null
                : recent.checking()
                    ? "Checking this folder."
                    : "Retry is available only when Studio can’t reach the folder.";
        default -> recent.available() ? "The folder is available." : null;
      };
    }

    private @Nullable String serverUnavailableReason() {
      if (preferences == null)
        return "Studio needs its settings folder to start a world from a server.";
      if (engine.current().isPresent()) return null;
      return engine.searching()
          ? "Looking for the engine…"
          : "Choose an engine before fetching a region from a server.";
    }

    @Override
    public @Nullable String commandLine(String id) {
      return null;
    }

    @Override
    public void status(@Nullable String text) {
      if (panel != null && (text == null || !text.equals(serverUnavailableReason()))) {
        panel.showFeedback(text);
      }
    }
  }
}
