package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.SettingsDialog;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Which page of the Settings window each command asks a workspace for.
class WorkspaceSettingsRoutingTest {
  @TempDir Path directory;

  @Test
  void settingsOpensOnTheLastPageAndEveryEngineCommandOnTheEnginePage() throws Exception {
    Files.writeString(directory.resolve("site.ae"), "site = {}\n");
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new WorkspaceView(DemoSite.openLocal(directory));
      try {
        var opened = new ArrayList<SettingsDialog.Page>();
        view.configureSettings(opened::add);

        view.run("app.settings");
        view.run("engine.settings");
        view.run("language.choose-engine");

        assertEquals(
            Arrays.asList(null, SettingsDialog.Page.ENGINE, SettingsDialog.Page.ENGINE), opened);
        assertNull(view.unavailableReason("engine.connection"));
      } finally {
        view.dispose();
      }
    });
  }

  @Test
  void theRecordedDemoOpensTheEnginePageWhichExplainsThereIsNoEngine() throws Exception {
    var demo =
        DemoSite.open(
            Path.of(System.getProperty("studio.root", ".")).resolve("demo/sites/neotrains-east"));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new WorkspaceView(demo);
      try {
        var opened = new ArrayList<SettingsDialog.Page>();
        view.configureSettings(opened::add);

        assertNull(view.unavailableReason("engine.settings"));
        view.run("engine.settings");

        assertEquals(java.util.List.of(SettingsDialog.Page.ENGINE), opened);
        assertNotNull(view.unavailableReason("engine.connection"));
      } finally {
        view.dispose();
      }
    });
  }
}
