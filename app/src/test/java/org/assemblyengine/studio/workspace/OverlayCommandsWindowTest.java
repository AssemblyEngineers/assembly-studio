package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.GraphicsEnvironment;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import javax.swing.JFrame;
import javax.swing.MenuSelectionManager;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.Camera;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The overlay commands while the window has the preview covered.
class OverlayCommandsWindowTest {
  // Puts the middle of the extension's pickable support at the middle of the view.
  private static final Camera AT_SUPPORT = new Camera(10.5, 5.5, 6.5, Math.PI, 0.3, 10);

  @TempDir Path temporary;

  // Plant: a command that opens its menu or list over a preview that is not on screen.
  @Test
  void theOverlayCommandsBringThePreviewForward() throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless());
    var view = ExtensionUiFixture.open(temporary, Theme.DARK).view();
    var frame =
        edt(() -> {
          var window = new JFrame("Overlay commands");
          window.setContentPane(view);
          window.setSize(1440, 900);
          window.setVisible(true);
          return window;
        });
    try {
      var pane = edt(view::view3dPane);
      edt(() -> {
        view.run("scene.mode-3d");
        return null;
      });
      until("show the preview", () -> pane.isShowing() && pane.getWidth() > 0);
      // The list is of what the view has painted.
      until(
          "paint the support",
          () -> {
            pane.moveTo(AT_SUPPORT);
            pane.paintImmediately(0, 0, pane.getWidth(), pane.getHeight());
            return pane.overlayPickUnavailableReason() == null;
          });
      for (String command : List.of("view.overlay-layers", "view.pick-overlay-item")) {
        edt(() -> {
          view.dockHost().maximizePane("editor");
          return null;
        });
        until("cover the preview", () -> !pane.isShowing());
        int before = edt(() -> windows(frame));
        edt(() -> {
          view.run(command);
          return null;
        });
        until("open " + command, () -> pane.isShowing() && windows(frame) > before);
        edt(() -> {
          MenuSelectionManager.defaultManager().clearSelectedPath();
          for (var owned : frame.getOwnedWindows()) owned.dispose();
          return null;
        });
      }
    } finally {
      edt(() -> {
        view.dispose();
        frame.dispose();
        return null;
      });
    }
  }

  private static int windows(JFrame frame) {
    int showing = 0;
    for (var owned : frame.getOwnedWindows()) if (owned.isShowing()) showing++;
    return showing;
  }

  private static void until(String what, Callable<Boolean> condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!edt(condition)) {
      assertTrue(System.nanoTime() < deadline, "did not " + what);
      Thread.sleep(20);
    }
  }
}
