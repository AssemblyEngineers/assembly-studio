package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The 3D view's hint is tied to Studio's preferences by the workspace: a builder who has orbited
/// in one site is not told how in the next.
final class CameraHintWorkspaceTest {
  @TempDir Path temporaryDirectory;

  @Test
  void orbitingInAWorkspaceIsRememberedForEverySite() throws Exception {
    var site = temporaryDirectory.resolve("site");
    Files.createDirectories(site);
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    var file = temporaryDirectory.resolve("config/preferences.properties");
    var preferences = new StudioPreferences(file);
    var opened = DemoSite.openLocal(site);
    var runs = new MutationRuns();
    var viewRef = new AtomicReference<WorkspaceView>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      viewRef.set(
          new WorkspaceView(
              opened,
              path -> {},
              theme -> {},
              null,
              preferences,
              runs,
              new LocalCommandRuns(runs.ownership()),
              new SessionOperations(),
              LanguageStartup::forWorkspace,
              WorkspaceEngine.none()));
    });
    var view = viewRef.get();
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> {
        // Panning is found by trying, so it does not count as having learned the controls.
        view.view3dPane().panSteps(1, 0);
        assertFalse(preferences.viewControlsUsed());
        view.view3dPane().orbitSteps(1, 0);
        assertTrue(preferences.viewControlsUsed());
      });
      StudioPreferences.flushPendingWrites().get(5, java.util.concurrent.TimeUnit.SECONDS);
      assertTrue(new StudioPreferences(file).viewControlsUsed(), "the next launch knows too");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }
}
