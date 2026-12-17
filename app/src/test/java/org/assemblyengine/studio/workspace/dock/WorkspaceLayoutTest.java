package org.assemblyengine.studio.workspace.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.DockAreaTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkspaceLayoutTest {
  @TempDir Path temporary;

  @Test
  void aCompactPinRequestAndResetWinOverRepliesAlreadyOnTheEventQueue() throws Exception {
    var preferences = new StudioPreferences(temporary.resolve("config/preferences.properties"));
    var store = LayoutStore.forSite(preferences, temporary.resolve("site"), "Site");
    var oldSizes = new PaneLayout.Sizes(300, 395, .62, .39);
    store.saveSizes(oldSizes).get(5, TimeUnit.SECONDS);
    store.saveInspectorPin(false).get(5, TimeUnit.SECONDS);

    var host = new DockArea[1];
    var owner = new WorkspaceLayout[1];
    var afterReset = new PaneLayout.Sizes[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var panes = DockAreaTest.registry(new ToolWindow("site", "Site", "folder"));
      host[0] = new DockArea(panes, new NoActions());
      var pending = new ArrayDeque<Runnable>();
      owner[0] = new WorkspaceLayout(store, panes, host[0], new StatusBar(), pending::add);
      host[0].setSize(960, 640);
      host[0].doLayout();
      owner[0].restore();

      // Run both tiny fixture reads while still in this event, before either reply can apply.
      pending.forEach(Runnable::run);
      owner[0].reset();
      afterReset[0] = host[0].sizes();
      owner[0].pinInspector(true);
      assertFalse(owner[0].inspectorPinned());
    });
    try {
      SwingUtilities.invokeAndWait(() -> {
        assertNotEquals(oldSizes, host[0].sizes());
        assertEquals(afterReset[0], host[0].sizes());
        host[0].setSize(1440, 900);
      });
      SwingUtilities.invokeAndWait(() -> assertTrue(owner[0].inspectorPinned()));
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        owner[0].close();
        host[0].dispose();
      });
    }
    assertEquals(Boolean.TRUE, store.readInspectorPin());
    assertEquals(afterReset[0], store.readSizes());
  }

  private static final class NoActions implements ActionContext {
    @Override
    public void run(String id) {}

    @Override
    public String commandLine(String id) {
      return null;
    }

    @Override
    public void status(String text) {}
  }
}
