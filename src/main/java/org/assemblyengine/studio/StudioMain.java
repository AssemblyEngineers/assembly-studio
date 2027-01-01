package org.assemblyengine.studio;

import java.net.URISyntaxException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Objects;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.ReduceMotion;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.diagnostics.StudioLog;
import org.assemblyengine.studio.lifecycle.CaretBlink;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.AppIcon;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.workspace.StudioDesk;
import org.jspecify.annotations.Nullable;

/// Starts Studio.
///
/// `--site <dir>` opens a local site, `--demo-site <dir>` opens recorded demo data, and `--theme
/// dark|light|hc` overrides the saved theme. `--classic` keeps the earlier workspace.
public final class StudioMain {
  private StudioMain() {}

  /// What the command line asked for; a null site means the welcome screen.
  private enum SiteMode {
    LOCAL,
    DEMO
  }

  record Launch(@Nullable Path site, @Nullable Theme theme, SiteMode mode, boolean classic) {}

  /// Reads the command line and schedules the first window on the event dispatch thread.
  ///
  /// @param args the command-line options described on this class
  public static void main(String[] args) {
    StudioLog.start();
    Launch launch;
    try {
      launch = parse(args);
    } catch (InvalidPathException failure) {
      System.err.println("Invalid site folder: " + failure.getInput() + ".");
      System.exit(2);
      return;
    } catch (IllegalArgumentException failure) {
      System.err.println(failure.getMessage());
      System.exit(2);
      return;
    }
    System.setProperty("apple.laf.useScreenMenuBar", "true");
    System.setProperty("apple.awt.application.appearance", "system");
    StudioDiagnostics.start();
    var root = applicationRoot();
    var preferences =
        StudioPreferences.deferred(
            Path.of(
                System.getProperty("user.home"),
                ".config",
                "assembly-studio",
                "preferences.properties"));
    CommandBlock.remember(preferences::showCommands, preferences::setShowCommands);
    // Only a running Studio animates. Tests and captures never call main, so what they paint right
    // after a change is its end state. Motion waits for the preferences, so a person who turned on
    // Reduce motion never sees a transition. -Dstudio.reducedMotion=true keeps Studio still as
    // well.
    preferences
        .loaded()
        .thenRun(() -> SwingUtilities.invokeLater(() -> ReduceMotion.use(preferences)));
    // Covers an exit that never reaches the quit flow. It only kills, without waiting, so it cannot
    // hold the exit up.
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(ChildProcesses.shared()::killAll, "studio-kill-child-processes"));
    StudioDiagnostics.stage("first-window-queued");
    SwingUtilities.invokeLater(() -> {
      StudioDiagnostics.observeEdt();
      SwingUtilities.invokeLater(() -> open(launch, root, preferences));
    });
  }

  /// The distribution places the main JAR under lib and its example beside lib. The shell's working
  /// directory still determines the meaning of paths passed explicitly on the command line.
  static Path applicationRoot() {
    try {
      var location =
          Path.of(StudioMain.class.getProtectionDomain().getCodeSource().getLocation().toURI());
      // The distribution has the jar in its lib folder, so both parents exist.
      if (location.getFileName().toString().endsWith(".jar")) {
        var lib = Objects.requireNonNull(location.getParent());
        return Objects.requireNonNull(lib.getParent());
      }
      return Path.of("").toAbsolutePath();
    } catch (URISyntaxException invalidLocation) {
      throw new IllegalStateException("Studio couldn’t locate its installation.", invalidLocation);
    }
  }

  /// @throws IllegalArgumentException if an argument is not one of the options above, or an option
  ///   is missing its value
  static Launch parse(String[] args) {
    Path site = null;
    Theme theme = null;
    boolean classic = false;
    SiteMode mode = SiteMode.LOCAL;
    for (int i = 0; i < args.length; i++) {
      var option = args[i];
      switch (option) {
        case "--site", "--demo-site" -> {
          if (site != null) throw new IllegalArgumentException("Choose one site to open.");
          site = Path.of(valueOf(args, ++i, option));
          mode = option.equals("--demo-site") ? SiteMode.DEMO : SiteMode.LOCAL;
        }
        case "--classic" -> classic = true;
        case "--theme" -> theme = Theme.byId(valueOf(args, ++i, option));
        default ->
            throw new IllegalArgumentException(
                "Unknown option: "
                    + option
                    + ". Use --site <dir>, --demo-site <dir> or --theme dark|light|hc.");
      }
    }

    return new Launch(site, theme, mode, classic);
  }

  /// The value that follows an option, at `index`.
  ///
  /// @throws IllegalArgumentException if the option is the last argument
  private static String valueOf(String[] args, int index, String option) {
    if (index >= args.length) {
      throw new IllegalArgumentException("Enter a value for " + option + ".");
    }
    return args[index];
  }

  /// Installs the theme and shows the first window. Runs on the event dispatch thread.
  private static void open(Launch launch, Path root, StudioPreferences preferences) {
    StudioDiagnostics.stage("installing-theme");
    var theme = launch.theme();
    if (theme == null) {
      try {
        theme = Theme.byId(preferences.selectedTheme().orElse("dark"));
      } catch (IllegalArgumentException invalidSavedTheme) {
        theme = Theme.DARK;
      }
    }
    StudioTheme.install(theme);
    StudioDiagnostics.stage("showing-first-window");
    CaretBlink.install();
    AppIcon.installTaskbarIcon();
    if (launch.theme() == null) {
      preferences
          .loaded()
          .thenRunAsync(
              () -> {
                try {
                  Theme saved = Theme.byId(preferences.selectedTheme().orElse("dark"));
                  if (StudioTheme.current() != saved) StudioTheme.switchTo(saved);
                } catch (IllegalArgumentException invalidSavedTheme) {
                  // The startup default is already installed.
                }
              },
              SwingUtilities::invokeLater);
    }
    if (!launch.classic()) StudioDesk.install();
    var screens = new Screens(root, preferences);
    screens.installNativeQuitHandler();
    screens.installWelcomeReturn();
    MenuBars.installNativeAppMenu();
    if (launch.site() == null) {
      screens.showStartupSites();
      return;
    }
    if (launch.mode() == SiteMode.DEMO) {
      screens.openDemo(launch.site().toAbsolutePath());
    } else {
      screens.openWorkspace(launch.site().toAbsolutePath(), null);
    }
    StudioDiagnostics.stage("first-window-shown");
  }
}
