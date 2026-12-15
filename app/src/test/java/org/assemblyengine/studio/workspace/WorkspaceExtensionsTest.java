package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(20)
class WorkspaceExtensionsTest {
  @TempDir Path temporary;

  @Test
  void openingAndClosingARealWorkspaceOwnsModuleAndItsLiveNavigationServices() throws Exception {
    WorkspaceView view = ExtensionUiFixture.open(temporary, Theme.DARK).view();
    try {
      ModuleContext context =
          edt(() -> view.extensionSession().loadedModules().getFirst().context());
      JLabel label = edt(() -> label(context.panes().getFirst().content().get()));
      assertEquals("Studio module started", edt(label::getText));
      Workspace.CameraPlace requested =
          new Workspace.CameraPlace(new Workspace.Point(10, 10, -10), new Workspace.Point(0, 0, 0));
      Workspace.CameraPlace actual =
          edt(() -> {
            context.camera().requestMove(requested);
            return context.camera().current();
          });
      assertEquals(requested.target(), actual.target());
      assertEquals(requested.eye().x(), actual.eye().x(), 0.000001);
      assertEquals(requested.eye().y(), actual.eye().y(), 0.000001);
      assertEquals(requested.eye().z(), actual.eye().z(), 0.000001);
      assertNotNull(edt(() -> context.selection().current()));
      edt(() -> {
        view.dispose();
        return null;
      });
      assertEquals("Studio module closed", edt(label::getText));
      assertFalse(edt(label::isEnabled));
      assertTrue(edt(() -> view.extensionSession().loadedModules().isEmpty()));
    } finally {
      edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  private static JLabel label(Component component) {
    if (component instanceof JLabel label && "fixture.test.status".equals(label.getName()))
      return label;
    if (component instanceof Container container) {
      for (Component child : container.getComponents()) {
        JLabel found = label(child);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static <T> T edt(Callable<T> call) throws Exception {
    var task = new FutureTask<>(call);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }
}
