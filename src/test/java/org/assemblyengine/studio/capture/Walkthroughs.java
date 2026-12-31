package org.assemblyengine.studio.capture;

import java.awt.Dimension;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.swing.JFrame;
import org.assemblyengine.studio.actions.ReduceMotion;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.StudioDesk;
import org.assemblyengine.studio.workspace.WorkspaceFrame;
import org.assemblyengine.studio.workspace.WorkspaceView;

/// Walks four people through their main tasks in the running workspace, then records motion.
///
/// The Gradle task `walkthrough` runs this with the home directory pointed at a folder under
/// `build/tmp`, and the run refuses any other home, so preferences, recent sites, layouts and
/// extension decisions are all written there. The bundled demo is copied into that folder first and
/// every site opens from the copy, so a step that saves a file never changes the checkout. Images
/// go to `build/visual-review/walkthrough/<persona>` and `build/visual-review/motion/<name>`.
public final class Walkthroughs {
  static final Dimension SIZE = new Dimension(1440, 900);
  private static final long CLOSE_SECONDS = 10;

  private final Path home;
  private final Path checkout;
  private final Path output;
  private int opened;

  private Walkthroughs(Path home, Path checkout, Path output) {
    this.home = home;
    this.checkout = checkout;
    this.output = output;
  }

  /// Runs the walks named by `studio.walk.only` (all when unset), then ends the process.
  public static void main(String[] arguments) {
    int status = 1;
    try {
      status = run();
    } catch (Exception failure) {
      failure.printStackTrace();
    }
    System.exit(status == 0 ? 0 : 1);
  }

  private static int run() throws Exception {
    if (GraphicsEnvironment.isHeadless())
      throw new IllegalStateException("A walkthrough needs a desktop session.");
    var home = Path.of(System.getProperty("user.home")).toAbsolutePath().normalize();
    // The run writes preferences under the home directory. Only a scratch home may take them.
    if (!home.toString().contains("/build/tmp/"))
      throw new IllegalStateException("Run the walkthrough with a home under build/tmp: " + home);
    var root = Path.of(System.getProperty("studio.capture.root", ".")).toAbsolutePath().normalize();
    var walks = new Walkthroughs(home, copyDemo(root, home), root.resolve("build/visual-review"));
    StudioDesk.install();
    var only =
        List.of(System.getProperty("studio.walk.only", "mina,tomas,priya,sam,motion").split(","));
    int failures = 0;
    try (var focus = new WalkFocus()) {
      for (var name : only) {
        try {
          walks.walk(name.strip(), focus);
        } catch (Exception | AssertionError failure) {
          // One person's walk breaking must not hide the others.
          failures++;
          System.err.println("FAILED walk " + name.strip());
          failure.printStackTrace();
        }
      }
    }
    return failures;
  }

  private void walk(String name, WalkFocus focus) throws Exception {
    switch (name) {
      case "mina" -> Personas.mina(this, focus);
      case "tomas" -> Personas.tomas(this, focus);
      case "priya" -> ReviewWalks.priya(this, focus);
      case "sam" -> ReviewWalks.sam(this, focus);
      case "motion" -> MotionBursts.record(this, focus);
      default -> throw new IllegalArgumentException("There is no walk named " + name + ".");
    }
  }

  /// A copy of the bundled demo under the scratch home, laid out as the checkout lays it out, so
  /// Welcome finds the sample and recorded sites find their replies.
  private static Path copyDemo(Path root, Path home) throws IOException {
    var checkout = home.resolve("checkout");
    var source = root.resolve("demo");
    try (var files = Files.walk(source)) {
      for (var file : files.toList()) {
        var target = checkout.resolve("demo").resolve(source.relativize(file).toString());
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else if (!Files.exists(target)) Files.copy(file, target);
      }
    }
    return checkout;
  }

  /// A copy of a site folder under the scratch home, so the walk never writes to the original.
  Path copy(Path source, String name) throws IOException {
    var target = home.resolve("sites").resolve(name);
    try (var files = Files.walk(source)) {
      for (var file : files.toList()) {
        var relative = source.relativize(file);
        if (relative.startsWith(".ae/jobs")
            || relative.startsWith(".ae/plans") && name.equals("earthworks")) continue;
        var copy = target.resolve(relative.toString());
        if (Files.isDirectory(file)) Files.createDirectories(copy);
        else Files.copy(file, copy);
      }
    }
    return target.toRealPath();
  }

  Path checkout() {
    return checkout;
  }

  Path output(String kind, String name) {
    return output.resolve(kind).resolve(name);
  }

  /// Fresh preferences for one window, in a folder of their own under the scratch home. Motion
  /// follows them, as it does when Studio starts.
  StudioPreferences preferences() throws Exception {
    var state = Files.createDirectories(home.resolve("state-" + ++opened));
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    CaptureStage.ask(() -> {
      StudioTheme.install(Theme.DARK);
      ReduceMotion.use(preferences);
      return null;
    });
    return preferences;
  }

  /// Opens a workspace window at the walk's size and waits for its site to load.
  CaptureStage workspace(JFrame frame) throws Exception {
    CaptureStage.ask(() -> {
      show(frame);
      return null;
    });
    var stage = new CaptureStage(frame, SIZE);
    if (frame.getContentPane() instanceof WorkspaceView view)
      stage.await("the site to load", () -> !view.loading());
    CaptureStage.settle();
    return stage;
  }

  /// As the capture harness shows a window, except that the window can hold keyboard focus. It
  /// still never asks the desktop for it.
  static void show(JFrame frame) {
    frame.setMinimumSize(null);
    if (frame.isDisplayable()) frame.removeNotify();
    frame.setUndecorated(true);
    frame.getRootPane().setPreferredSize(SIZE);
    frame.setAutoRequestFocus(false);
    frame.pack();
    frame.setLocation(0, 0);
    frame.setVisible(true);
  }

  static void close(JFrame frame) throws Exception {
    CaptureStage.ask(() -> {
      for (var window : frame.getOwnedWindows()) window.dispose();
      frame.dispose();
      return null;
    });
    CaptureStage.settle();
    WorkspaceFrame.closeWrites(StudioPreferences.flushPendingWrites())
        .completion()
        .get(CLOSE_SECONDS, TimeUnit.SECONDS);
  }
}
