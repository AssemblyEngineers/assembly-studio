package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JComponent;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.CameraActions;
import org.assemblyengine.studio.view3d.LayeredScene;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.junit.jupiter.api.Test;

class RenderCameraKeysTest {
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
