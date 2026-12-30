package org.assemblyengine.studio.workspace;

import java.awt.Dimension;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.SiteActions.SiteAction;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lifecycle.CloseWrites;
import org.assemblyengine.studio.lifecycle.QuitCoordinator;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.AppIcon;
import org.assemblyengine.studio.workspace.command.AssetArchiveStore;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.dock.LayoutStore;
import org.assemblyengine.studio.workspace.dock.WindowPlacement;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.assemblyengine.studio.workspace.worldchange.PendingOperationStore;
import org.jspecify.annotations.Nullable;

/// The window around a workspace: its menu bar and title.
public final class WorkspaceFrame extends JFrame {
  private final WorkspaceView view;
  private final Supplier<CompletableFuture<Void>> pendingPreferences;
  private final Runnable unregister;
  private final CompletableFuture<Void> writerShutdown = new CompletableFuture<>();
  private boolean detached;
  private boolean quitting;
  private static final Dimension INITIAL_SIZE = new Dimension(1440, 900);
  private static final Dimension MINIMUM_SIZE = new Dimension(960, 640);

  /// Opens a window on the workspace of `site`. The window is not shown.
  public WorkspaceFrame(DemoSite site) {
    this(site, path -> {}, StudioTheme::switchTo);
  }

  public WorkspaceFrame(DemoSite site, Consumer<Path> openSite, Consumer<Theme> changeTheme) {
    this(site, openSite, changeTheme, null, null);
  }

  public WorkspaceFrame(
      DemoSite site,
      Consumer<Path> openSite,
      Consumer<Theme> changeTheme,
      @Nullable QuitCoordinator quit,
      @Nullable Runnable appQuit) {
    this(site, openSite, changeTheme, quit, appQuit, null);
  }

  public WorkspaceFrame(
      DemoSite site,
      Consumer<Path> openSite,
      Consumer<Theme> changeTheme,
      @Nullable QuitCoordinator quit,
      @Nullable Runnable appQuit,
      @Nullable StudioPreferences preferences) {
    this(site, openSite, changeTheme, quit, appQuit, preferences, new MutationRuns());
  }

  public WorkspaceFrame(
      DemoSite site,
      Consumer<Path> openSite,
      Consumer<Theme> changeTheme,
      @Nullable QuitCoordinator quit,
      @Nullable Runnable appQuit,
      @Nullable StudioPreferences preferences,
      MutationRuns mutationRuns) {
    this(
        site,
        openSite,
        changeTheme,
        quit,
        appQuit,
        preferences,
        mutationRuns,
        new LocalCommandRuns(mutationRuns.ownership()));
  }

  public WorkspaceFrame(
      DemoSite site,
      Consumer<Path> openSite,
      Consumer<Theme> changeTheme,
      @Nullable QuitCoordinator quit,
      @Nullable Runnable appQuit,
      @Nullable StudioPreferences preferences,
      MutationRuns mutationRuns,
      LocalCommandRuns localCommandRuns) {
    this(
        site,
        openSite,
        changeTheme,
        quit,
        appQuit,
        preferences,
        mutationRuns,
        localCommandRuns,
        new SessionOperations());
  }

  public WorkspaceFrame(
      DemoSite site,
      Consumer<Path> openSite,
      Consumer<Theme> changeTheme,
      @Nullable QuitCoordinator quit,
      @Nullable Runnable appQuit,
      @Nullable StudioPreferences preferences,
      MutationRuns mutationRuns,
      LocalCommandRuns localCommandRuns,
      SessionOperations operations) {
    this(
        site,
        openSite,
        changeTheme,
        quit,
        appQuit,
        preferences,
        mutationRuns,
        localCommandRuns,
        operations,
        null);
  }

  public WorkspaceFrame(
      DemoSite site,
      Consumer<Path> openSite,
      Consumer<Theme> changeTheme,
      @Nullable QuitCoordinator quit,
      @Nullable Runnable appQuit,
      @Nullable StudioPreferences preferences,
      MutationRuns mutationRuns,
      LocalCommandRuns localCommandRuns,
      SessionOperations operations,
      SiteMemory.@Nullable Prepared siteMemory) {
    this(
        site,
        openSite,
        changeTheme,
        quit,
        appQuit,
        preferences,
        mutationRuns,
        localCommandRuns,
        operations,
        siteMemory,
        preferences == null
            ? () -> CompletableFuture.completedFuture(null)
            : preferences::flushWrites);
  }

  public WorkspaceFrame(
      DemoSite site,
      Consumer<Path> openSite,
      Consumer<Theme> changeTheme,
      @Nullable QuitCoordinator quit,
      @Nullable Runnable appQuit,
      @Nullable StudioPreferences preferences,
      MutationRuns mutationRuns,
      LocalCommandRuns localCommandRuns,
      SessionOperations operations,
      SiteMemory.@Nullable Prepared siteMemory,
      Supplier<CompletableFuture<Void>> pendingPreferences) {
    this.pendingPreferences = pendingPreferences;
    view =
        WorkspaceView.of(site)
            .openSite(openSite)
            .changeTheme(changeTheme)
            .onQuit(appQuit)
            .preferences(preferences)
            .mutationRuns(mutationRuns)
            .commandRuns(localCommandRuns)
            .operations(operations)
            .memory(siteMemory)
            .build();
    unregister =
        quit == null
            ? (Runnable) () -> {}
            : quit.register(done ->
                view.prepareQuit(
                    done,
                    () -> {
                      quitting = true;
                      dispose();
                    }));
    view.onStateChanged(() -> setTitle(view.title()));
    setTitle(view.title());
    AppIcon.applyTo(this);
    setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
    addWindowListener(
        new WindowAdapter() {
          @Override
          public void windowClosing(WindowEvent event) {
            view.requestClose(WorkspaceFrame.this::dispose);
          }
        });
    setJMenuBar(MenuBars.build(view));
    setContentPane(view);
    setSize(INITIAL_SIZE);
    setMinimumSize(MINIMUM_SIZE);

    // Focus asked for when the window opens is lost to the first focusable button once the
    // window is activated, so the editor takes it when the window first gains focus.
    addWindowFocusListener(
        new WindowAdapter() {
          @Override
          public void windowGainedFocus(WindowEvent e) {
            removeWindowFocusListener(this);
            view.focusEditor();
          }
        });
  }

  /// Gives focus to the window's work, the editor, when nothing holds it yet, and says whether it
  /// asked. The first control of the window, the toolbar's site button, is never that place.
  public void registerAction(SiteAction action) {
    view.siteActions().register(action);
  }

  public boolean focusWork() {
    return view.focusEditor();
  }

  /// Puts the window where its site's window last was, on the screen it was on, or beside
  /// `previous` when the site has no saved place or that screen is gone. From then on the site's
  /// state keeps where the window is.
  public void place(java.awt.@Nullable Component previous) {
    var saved = view.savedWindowBounds(WindowPlacement.screens());
    if (saved != null) setBounds(saved);
    else setLocationRelativeTo(previous);
    view.windowPlaced(
        () -> (getExtendedState() & ICONIFIED) != 0 ? null : getBounds(), WindowPlacement::screens);
    addComponentListener(
        new java.awt.event.ComponentAdapter() {
          @Override
          public void componentMoved(java.awt.event.ComponentEvent event) {
            view.windowChanged();
          }

          @Override
          public void componentResized(java.awt.event.ComponentEvent event) {
            view.windowChanged();
          }
        });
  }

  public static CloseWrites closeWrites(CompletableFuture<Void> preferencesSaved) {
    return new CloseWrites(
        Map.of(
            "preferences", preferencesSaved,
            "site state", SiteStateStore.flushWrites(),
            "asset archive choices", AssetArchiveStore.flushWrites(),
            "uncertain commands", MutationRuns.flushRecoveryWrites(),
            "verification progress", PendingOperationStore.flushWrites(),
            "layouts", LayoutStore.flushWrites()));
  }

  /// Registered before the window opens so a later review can still wait after windowClosed.
  public CompletableFuture<Void> writerShutdown() {
    return writerShutdown.copy();
  }

  @Override
  public void dispose() {
    if (!SwingUtilities.isEventDispatchThread()) {
      SwingUtilities.invokeLater(this::dispose);
      return;
    }
    if (detached) return;
    detached = true;
    try {
      // Captures the last view state before Quit takes its disk barriers.
      view.dispose();
      view.writerShutdown()
          .whenComplete((ignored, failure) -> {
            if (failure == null) writerShutdown.complete(null);
            else writerShutdown.completeExceptionally(failure);
          });
    } catch (RuntimeException | Error failure) {
      writerShutdown.completeExceptionally(failure);
      throw failure;
    } finally {
      try {
        if (!quitting) closeWrites(pendingPreferences.get()).keepAliveForWindowClose();
      } finally {
        unregister.run();
        super.dispose();
      }
    }
  }

  public void requestClose(Runnable accepted) {
    requestClose(accepted, () -> {});
  }

  public void requestClose(Runnable accepted, Runnable cancelled) {
    view.requestClose(
        () -> {
          dispose();
          accepted.run();
        },
        cancelled);
  }
}
