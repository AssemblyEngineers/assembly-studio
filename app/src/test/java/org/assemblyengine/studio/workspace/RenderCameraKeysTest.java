package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JComponent;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.artifacts.RenderInspection.Camera;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.CameraActions;
import org.assemblyengine.studio.ui.CameraRunner;
import org.assemblyengine.studio.view3d.LayeredScene;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.junit.jupiter.api.Test;

class RenderCameraKeysTest {
  private static final class NoCamera implements CameraRunner {
    @Override
    public String unavailable() {
      return null;
    }

    @Override
    public java.nio.file.Path archive() {
      return null;
    }

    @Override
    public Result run(
        String plan, String view, String image, java.nio.file.Path archive, Camera camera) {
      return new Result(false, "", "", "");
    }

    @Override
    public void cancel() {}
  }

  @Test
  void theCameraKeysAreBoundToTheRenderImageAndRunTheirActions() throws Exception {
    var run = new ArrayList<String>();
    var context =
        new ActionContext() {
          @Override
          public void run(String id) {
            run.add(id);
          }

          @Override
          public String commandLine(String id) {
            return null;
          }

          @Override
          public void status(String text) {}
        };
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new LayeredScene(new SwitchingScene(null)), ignored -> {});
      pane.attachActions(context);
      var target = pane.renders().cameraKeyTarget();
      var keys = target.getInputMap(JComponent.WHEN_FOCUSED);
      // Without a camera runner (a demo, a read-only view) the keys are not taken from the image,
      // so Page up, Page down and Home reach the scroll pane.
      for (var id : CameraActions.ids()) {
        assertFalse(target.getActionMap().get(id).isEnabled(), id);
        var press =
            new KeyEvent(
                target,
                KeyEvent.KEY_PRESSED,
                0L,
                Actions.get(id).keyStroke().getModifiers(),
                Actions.get(id).keyStroke().getKeyCode(),
                KeyEvent.CHAR_UNDEFINED);
        // The viewport's own binding may take the key, but no camera action runs.
        SwingUtilities.processKeyBindings(press);
      }
      assertEquals(List.of(), run);
      pane.renders().onCameraRun(new NoCamera());
      for (var id : CameraActions.ids())
        assertEquals(true, target.getActionMap().get(id).isEnabled(), id);
      for (var id : CameraActions.ids()) {
        KeyStroke key = Actions.get(id).keyStroke();
        assertEquals(id, keys.get(key), id);
        var action = target.getActionMap().get(id);
        assertNotNull(action, id);
        action.actionPerformed(new ActionEvent(target, ActionEvent.ACTION_PERFORMED, id));
      }
      assertEquals(CameraActions.ids(), List.copyOf(run));
      // Plain keys stay off the window and the 3D canvas, where they would reach the editor.
      var window = pane.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
      assertNull(window.get(Actions.get("render.orbit-right").keyStroke()));
      assertNull(
          pane.getInputMap(JComponent.WHEN_FOCUSED)
              .get(Actions.get("render.reset-camera").keyStroke()));
      pane.close();
    });
  }
}
