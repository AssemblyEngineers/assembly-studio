package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.SiteActions.SiteAction;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkspaceSiteActionsTest {
  @TempDir Path temporaryDirectory;

  @Test
  void aWorkspaceRunsAndReportsItsLayerActionsBeforeTheBuiltInSwitch() throws Exception {
    var root = site("one");
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new WorkspaceView(DemoSite.openLocal(root));
      try {
        var ran = new ArrayList<String>();
        var reason = new String[] {"No run profile."};
        view.siteActions()
            .register(
                SiteAction.of("run.start", "Start the run", () -> ran.add("start"))
                    .availableWhen(() -> reason[0]));

        assertEquals("No run profile.", view.unavailableReason("run.start"));
        view.run("run.start");
        assertTrue(ran.isEmpty());

        reason[0] = null;
        assertNull(view.unavailableReason("run.start"));
        assertNull(view.commandLine("run.start"));
        view.run("run.start");
        assertEquals(List.of("start"), ran);

        // Built-in ids still answer from the switch.
        assertNull(view.unavailableReason("app.palette"));
        assertNotNull(view.unavailableReason("agent.cancel"));
      } finally {
        view.dispose();
      }
    });
  }

  @Test
  void closingTheWorkspaceRemovesItsLayerActions() throws Exception {
    var root = site("closing");
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new WorkspaceView(DemoSite.openLocal(root));
      var ran = new ArrayList<String>();
      view.siteActions().register(SiteAction.of("run.start", "Start", () -> ran.add("start")));

      view.dispose();

      assertTrue(view.siteActions().actions().isEmpty());
      assertFalse(view.siteActions().has("run.start"));
      assertThrows(
          IllegalStateException.class,
          () -> view.siteActions().register(SiteAction.of("run.stop", "Stop", () -> {})));
      assertTrue(ran.isEmpty());
    });
  }

  @Test
  void twoWorkspacesDoNotShareALayer() throws Exception {
    var first = site("first");
    var second = site("second");
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var one = new WorkspaceView(DemoSite.openLocal(first));
      var two = new WorkspaceView(DemoSite.openLocal(second));
      try {
        assertNotSame(one.siteActions(), two.siteActions());
        var ranOne = new ArrayList<String>();
        var ranTwo = new ArrayList<String>();
        one.siteActions().register(SiteAction.of("run.start", "Start", () -> ranOne.add("1")));

        assertFalse(two.siteActions().has("run.start"));
        assertThrows(IllegalArgumentException.class, () -> two.unavailableReason("run.start"));
        // The same id is free in the second window, because the layers are separate.
        two.siteActions().register(SiteAction.of("run.start", "Start", () -> ranTwo.add("2")));
        two.run("run.start");
        assertEquals(List.of("2"), ranTwo);
        assertTrue(ranOne.isEmpty());

        // Closing one window leaves the other's layer alone.
        one.dispose();
        assertTrue(one.siteActions().actions().isEmpty());
        assertTrue(two.siteActions().has("run.start"));
        assertNull(two.unavailableReason("run.start"));
      } finally {
        one.dispose();
        two.dispose();
      }
    });
  }

  @Test
  void aLayerCannotTakeABuiltInIdOfTheWorkspace() throws Exception {
    var root = site("builtin");
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new WorkspaceView(DemoSite.openLocal(root));
      try {
        var id = Actions.all().getFirst().id();
        assertThrows(
            IllegalStateException.class,
            () -> view.siteActions().register(SiteAction.of(id, "Shadow", () -> {})));
      } finally {
        view.dispose();
      }
    });
  }

  private Path site(String name) throws Exception {
    var root = Files.createDirectory(temporaryDirectory.resolve(name));
    Files.writeString(root.resolve("site.ae"), "site = {}\n");
    return root;
  }
}
