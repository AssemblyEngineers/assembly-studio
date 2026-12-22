package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.KeyEvent;
import java.nio.file.Path;
import java.util.List;
import javax.swing.JComponent;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.TestProfile;
import org.assemblyengine.studio.view3d.TestScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.dock.PaneRegistry;
import org.assemblyengine.studio.workspace.dock.WorkspacePanes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The profile panel as a pane of the window.
class ProfilePaneTest {
  private static final String ACTION = "view.profile-panel";

  @TempDir Path temporary;

  @Test
  void thePanelIsThereWhileSomethingSuppliesAProfile() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new View3dPane(new TestScene(), text -> {});
      var panes = new PaneRegistry();
      var changes = new int[1];
      try {
        var panel =
            new ProfilePane(panes, view.profilePanel(), view::hasProfiles, () -> changes[0]++);
        view.onProfileSources(panel::sync);
        assertNull(panes.find(WorkspacePanes.PROFILE), "no source, no pane");
        var first = view.extensionProfile("first", new TestProfile());
        var second = view.extensionProfile("second", new TestProfile(List.of()));
        assertNotNull(panes.find(WorkspacePanes.PROFILE));
        assertTrue(changes[0] > 0, "the commands are asked again");
        first.close();
        assertNotNull(panes.find(WorkspacePanes.PROFILE), "a source with no lines yet counts");
        second.close();
        assertNull(panes.find(WorkspacePanes.PROFILE));

        var third = view.extensionProfile("third", new TestProfile());
        panel.close();
        third.close();
        assertNotNull(
            panes.find(WorkspacePanes.PROFILE),
            "sources retiring as the window closes leave the layout alone");
      } finally {
        view.close();
      }
    });
  }

  @Test
  void theTestExtensionsProfileDocksBesideTheViewAndTheViewModeStays() throws Exception {
    var view = ExtensionUiFixture.open(temporary, Theme.DARK).view();
    try {
      edt(() -> {
        var dock = view.dockHost();
        assertTrue(view.viewPaneActions().contains(ACTION));
        assertNull(view.unavailableReason(ACTION));
        assertNull(dock.selectedDrawerPane());

        view.run(ACTION);
        assertEquals(WorkspacePanes.PROFILE, dock.selectedDrawerPane());
        assertEquals(ViewMode.SCENE, view.view3dPane().mode(), "the 3D view stays");
        assertTrue(dock.isOpen("view3d"));

        view.run("scene.mode-profile");
        assertEquals(ViewMode.PROFILE, view.view3dPane().mode());
        assertEquals(
            WorkspacePanes.PROFILE, dock.selectedDrawerPane(), "opening one keeps the other");

        var panel = (JComponent) view.view3dPane().profilePanel().getParent().getParent();
        assertNotNull(
            panel
                .getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
                .get(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0)),
            "Escape returns to the work");
        return null;
      });
    } finally {
      edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void aSiteWithNoProfileSaysWhy() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new View3dPane(new TestScene(), text -> {});
      try {
        assertFalse(view.hasProfiles());
        view.extensionProfile("late", quiet()).close();
        assertFalse(view.hasProfiles());
      } finally {
        view.close();
      }
    });
  }

  private static ProfileSource quiet() {
    return new ProfileSource() {
      @Override
      public List<Line> lines() {
        return List.of();
      }

      @Override
      public Registration listen(Runnable changed) {
        return () -> {};
      }
    };
  }
}
