package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.List;
import javax.swing.JComponent;
import javax.swing.JLabel;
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

  // A source that gains its first marker changes whether the pick command can run.
  @Test
  void theCommandsAreAskedAgainWhenASourceThatIsThereChanges() throws Exception {
    var source = new TestProfile();
    var changes = new int[1];
    var before = new int[1];
    var view = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view[0] = new View3dPane(new TestScene(), text -> {});
      var panel =
          new ProfilePane(
              new PaneRegistry(), view[0].profilePanel(), view[0]::hasProfiles, () -> changes[0]++);
      view[0].onProfileSources(panel::sync);
      view[0].extensionProfile("first", source);
      before[0] = changes[0];
      source.set(List.of());
    });
    try {
      SwingUtilities.invokeAndWait(() -> assertTrue(changes[0] > before[0]));
    } finally {
      SwingUtilities.invokeAndWait(() -> view[0].close());
    }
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
        var refreshed = new int[1];
        var stop = view.onAvailabilityChanged(() -> refreshed[0]++);
        view.view3dPane().extensionProfile("another", new TestProfile()).close();
        stop.run();
        assertTrue(refreshed[0] > 0, "the window's commands hear of a source");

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
  void theTestExtensionsPanelShowsItsBridgeAndAPickedSupportIsFramed() throws Exception {
    var view = ExtensionUiFixture.open(temporary, Theme.DARK).view();
    try {
      edt(() -> {
        view.setSize(1440, 900);
        layout(view);
        view.run(ACTION);
        layout(view);
        var panel = view.view3dPane().profilePanel();
        assertEquals(
            "Deck, Ground, 4 markers", panel.getAccessibleContext().getAccessibleDescription());

        var chart = chartIn(panel);
        var shot =
            new BufferedImage(chart.getWidth(), chart.getHeight(), BufferedImage.TYPE_INT_RGB);
        var graphics = shot.createGraphics();
        chart.paint(graphics);
        graphics.dispose();
        // Only the support with a warning is drawn in this color.
        var support = pixel(shot, StudioTheme.color("warning-text").getRGB());
        var before = view.view3dPane().camera();
        for (int id : List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED))
          chart.dispatchEvent(
              new MouseEvent(
                  chart,
                  id,
                  0,
                  InputEvent.BUTTON1_DOWN_MASK,
                  support.x,
                  support.y,
                  1,
                  false,
                  MouseEvent.BUTTON1));
        assertNotEquals(before, view.view3dPane().camera(), "its cells are framed");
        assertEquals(ViewMode.SCENE, view.view3dPane().mode());
        var status =
            (JLabel)
                ExtensionUiFixture.named(
                    view.extensionPanes().find("extension.fixture.test.status").component(),
                    "fixture.test.status");
        assertEquals("Picked P4", status.getText(), "and the extension hears of it");
        return null;
      });
    } finally {
      edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  private static JComponent chartIn(Component component) {
    if (component.getClass().getSimpleName().equals("ProfileChart")) return (JComponent) component;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = chartIn(child);
        if (found != null) return found;
      }
    return null;
  }

  private static Point pixel(BufferedImage image, int color) {
    for (int y = 0; y < image.getHeight(); y++)
      for (int x = 0; x < image.getWidth(); x++)
        if (image.getRGB(x, y) == color) return new Point(x, y);
    throw new AssertionError("No pixel of the color was drawn");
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
