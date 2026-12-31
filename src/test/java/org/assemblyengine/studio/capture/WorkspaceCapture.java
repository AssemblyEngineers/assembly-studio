package org.assemblyengine.studio.capture;

import java.awt.Dimension;
import java.awt.GraphicsEnvironment;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.JFrame;
import org.assemblyengine.studio.Screens;
import org.assemblyengine.studio.capture.CaptureScenario.SiteKind;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.StudioDesk;
import org.assemblyengine.studio.workspace.WorkspaceFrame;
import org.assemblyengine.studio.workspace.WorkspaceView;

/// Opens the shipped desktop workspace in known states and writes a PNG of each.
///
/// The Gradle task `screenshots` runs this. It needs a desktop session, because popups and dialogs
/// are windows. Preferences, layouts and generated sites live in a temporary folder that also
/// stands in for the home directory, so a run neither reads nor changes a builder's own state. It
/// exits with 1 when any capture failed, and names every one that did.
public final class WorkspaceCapture {
  private static final long CLOSE_SECONDS = 10;

  private final CaptureOptions options;
  private final Path workspaceRoot;
  private final AtomicReference<Throwable> uncaught = new AtomicReference<>();
  private int opened;

  private WorkspaceCapture(CaptureOptions options, Path workspaceRoot) {
    this.options = options;
    this.workspaceRoot = workspaceRoot;
  }

  /// Runs the captures the `studio.capture.*` properties describe, then ends the process.
  public static void main(String[] arguments) {
    int failures = 1;
    try {
      failures = run(CaptureOptions.fromProperties());
    } catch (Exception failure) {
      failure.printStackTrace();
    }
    // Render threads and queued preference writers must not hold a finished run open.
    System.exit(failures == 0 ? 0 : 1);
  }

  private static int run(CaptureOptions options) throws Exception {
    var chosen = choose(options.scenarios());
    if (options.listOnly()) {
      for (var scenario : chosen)
        System.out.printf("%-20s %s%n", scenario.name(), scenario.shows());
      return 0;
    }
    if (GraphicsEnvironment.isHeadless())
      throw new IllegalStateException("Screenshots need a desktop session.");
    var temporary = Path.of(System.getProperty("user.home"));
    var capture = new WorkspaceCapture(options, temporary);
    Thread.setDefaultUncaughtExceptionHandler(
        (thread, failure) -> capture.uncaught.compareAndSet(null, failure));
    StudioDesk.install();
    return capture.write(chosen);
  }

  private static List<CaptureScenario> choose(List<String> names) {
    var all = CaptureScenarios.all();
    if (names.isEmpty()) return all;
    var known = all.stream().map(CaptureScenario::name).toList();
    for (var name : names)
      if (!known.contains(name))
        throw new IllegalArgumentException(
            "There is no scenario " + name + ". Choose from " + String.join(", ", known) + ".");
    return all.stream().filter(scenario -> names.contains(scenario.name())).toList();
  }

  private int write(List<CaptureScenario> scenarios) throws Exception {
    var failures = new ArrayList<String>();
    int written = 0;
    for (var theme : options.themes())
      for (var scenario : scenarios)
        for (var size : options.sizes().isEmpty() ? scenario.sizes() : options.sizes()) {
          var name = scenario.name() + "-" + size.width + "x" + size.height;
          var file = options.output().resolve(theme.id()).resolve(name + suffix() + ".png");
          try {
            // An image left from an earlier run must not stand in for one that failed.
            Files.deleteIfExists(file);
            save(captureOne(scenario, theme, size), file);
            written++;
          } catch (Exception failure) {
            failures.add(theme.id() + "/" + name + ": " + reason(failure));
          }
        }
    System.out.println("Wrote " + written + " screenshots to " + options.output());
    for (var failure : failures) System.err.println("FAILED " + failure);
    return failures.size();
  }

  private String suffix() {
    return options.scale() == 1 ? "" : "@" + options.scale() + "x";
  }

  private static String reason(Throwable failure) {
    var cause = failure;
    while (cause.getCause() != null) cause = cause.getCause();
    var at = cause.getStackTrace().length == 0 ? "" : " (" + cause.getStackTrace()[0] + ")";
    return cause.getMessage() == null ? cause + at : cause.getMessage();
  }

  private static void save(BufferedImage image, Path file) throws IOException {
    Files.createDirectories(file.getParent());
    if (!ImageIO.write(image, "png", file.toFile()))
      throw new IOException("No PNG writer could write " + file);
  }

  private BufferedImage captureOne(CaptureScenario scenario, Theme theme, Dimension size)
      throws Exception {
    uncaught.set(null);
    var state = Files.createDirectories(workspaceRoot.resolve("state-" + ++opened));
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    var frame =
        CaptureStage.ask(() -> {
          StudioTheme.install(theme);
          CaptureMotion.attach(preferences);
          return open(scenario.site(), preferences);
        });
    var stage = new CaptureStage(frame, size, preferences.directory());
    try {
      CaptureStage.ask(() -> {
        show(frame, size);
        return null;
      });
      if (frame.getContentPane() instanceof WorkspaceView view)
        stage.await("the site to load", () -> !view.loading());
      CaptureStage.settle();
      scenario.steps().arrange(stage);
      var image = stage.capture(options.scale());
      if (uncaught.get() != null) throw new IllegalStateException(uncaught.get());
      return image;
    } finally {
      try {
        close(frame);
      } finally {
        CaptureStage.ask(() -> {
          CaptureMotion.detach();
          return null;
        });
      }
    }
  }

  private static void show(JFrame frame, Dimension size) {
    frame.setMinimumSize(null);
    // macOS shortens a titled window to fit between the menu bar and the Dock.
    // Opening a local site already gave its window a peer, and only one without a peer can lose
    // its title bar. Disposing of the window instead would close the site.
    if (frame.isDisplayable()) frame.removeNotify();
    frame.setUndecorated(true);
    frame.getRootPane().setPreferredSize(size);
    frame.setFocusableWindowState(false);
    frame.setAutoRequestFocus(false);
    frame.pack();
    frame.setLocation(0, 0);
    frame.setVisible(true);
  }

  private JFrame open(SiteKind kind, StudioPreferences preferences) throws IOException {
    var root = options.root();
    return switch (kind) {
      case WELCOME -> new Screens(root, preferences).welcome();
      case RAILWAY ->
          workspace(DemoSite.open(root.resolve("demo/sites/neotrains-east")), preferences);
      case PAVILION ->
          workspace(
              DemoSite.openSample(
                  root.resolve("demo/starter/sites/pavilion"), Path.of("pavilion.ae")),
              preferences);
      case EMPTY ->
          workspace(DemoSite.openLocal(CaptureSites.empty(preferences.directory())), preferences);
      case DEEP ->
          workspace(DemoSite.openLocal(CaptureSites.deep(preferences.directory())), preferences);
      case AGENT_WORKING -> withAgent(CaptureAgent.Pause.WORKING, preferences);
      case AGENT_ASKING -> withAgent(CaptureAgent.Pause.ASKING, preferences);
      case EXTENSION ->
          withEngine(CaptureSites.extension(root, preferences.directory()), preferences);
      case EXTENSION_HELD -> {
        var site = CaptureSites.extension(root, preferences.directory());
        yield withEngine(site, CaptureHeldEngine.write(ae(), preferences.directory()), preferences);
      }
      case EXTENSION_STOPPED -> {
        var site = CaptureSites.extension(root, preferences.directory());
        yield withEngine(
            site, CaptureStoppedEngine.write(ae(), preferences.directory()), preferences);
      }
      case SPAN -> withEngine(CaptureSites.span(root, preferences.directory()), preferences);
      case KIT_SETTINGS ->
          withEngine(CaptureSites.kitSettings(root, preferences.directory()), preferences);
      case LINK -> withEngine(CaptureSites.link(root, preferences.directory()), preferences);
      case TUNNEL -> withEngine(CaptureSites.tunnel(root, preferences.directory()), preferences);
      case KITS -> withEngine(CaptureSites.kits(preferences.directory()), preferences);
      case KIT_PAINTS -> withEngine(CaptureSites.kitPaints(preferences.directory()), preferences);
    };
  }

  private JFrame withAgent(CaptureAgent.Pause pause, StudioPreferences preferences)
      throws IOException {
    preferences.setAgentCommand(CaptureAgent.command(pause));
    var pavilion = options.root().resolve("demo/starter/sites/pavilion");
    return workspace(
        DemoSite.openLocal(CaptureSites.copy(pavilion, preferences.directory())), preferences);
  }

  private JFrame withEngine(Path folder, StudioPreferences preferences) throws IOException {
    return withEngine(folder, ae(), preferences);
  }

  private static Path ae() {
    var runtime = Objects.requireNonNull(System.getenv("AE_TEST_RUNTIME"), "AE_TEST_RUNTIME");
    return Path.of(runtime, "ae");
  }

  private JFrame withEngine(Path folder, Path engine, StudioPreferences preferences)
      throws IOException {
    preferences.setEnginePath(engine);
    var world = WorldServeFixture.convert(ae(), folder);
    var site = DemoSite.openWorld(WorldServeFixture.scope(engine, world).inspection());
    preferences.setSiteTrust(site.root(), true);
    return workspace(site, preferences);
  }

  private static JFrame workspace(DemoSite site, StudioPreferences preferences) {
    return new WorkspaceFrame(site, path -> {}, StudioTheme::switchTo, null, null, preferences);
  }

  private static void close(JFrame frame) throws Exception {
    CaptureStage.ask(() -> {
      for (var window : frame.getOwnedWindows()) window.dispose();
      frame.dispose();
      return null;
    });
    CaptureStage.settle();
    // The next window must not read a layout or site state this one is still writing.
    WorkspaceFrame.closeWrites(StudioPreferences.flushPendingWrites())
        .completion()
        .get(CLOSE_SECONDS, TimeUnit.SECONDS);
  }
}
