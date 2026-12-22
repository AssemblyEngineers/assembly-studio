package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The test extension's overlays in a whole window, which opens without an engine.
class OverlayLayersWorkspaceTest {
  private static final String GUIDE = "fixture.test/guide";
  // Puts the middle of the extension's pickable support at the middle of the view.
  private static final Camera AT_SUPPORT = new Camera(10.5, 5.5, 6.5, Math.PI, 0.3, 10);

  @TempDir Path temporary;

  @Test
  void pickingTheTestExtensionsMarkerCallsTheModule() throws Exception {
    var view = ExtensionUiFixture.open(temporary, Theme.DARK).view();
    try {
      var pane = edt(view::view3dPane);
      edt(() -> look(pane));
      edt(() -> {
        assertNull(pane.overlayPickUnavailableReason(), "the support is on screen");
        pane.click(pane.getWidth() / 2, pane.getHeight() / 2);
        var status = (JLabel) ExtensionUiFixture.named(paneOf(view), "fixture.test.status");
        assertEquals("Support picked", status.getText());
        return null;
      });
    } finally {
      close(view);
    }
  }

  @Test
  void aPickThatThrowsIsReportedAsTheExtensionsFailure() throws Exception {
    var view = ExtensionUiFixture.open(temporary, Theme.DARK).view();
    try {
      var pane = edt(view::view3dPane);
      edt(() -> {
        var broken =
            new Viewport.Pickable(
                List.of(
                    new Viewport.Line(
                        new Workspace.Point(40, 5, 40),
                        new Workspace.Point(44, 5, 40),
                        "cad-snap",
                        "stroke-selection")),
                "Fail",
                () -> {
                  throw new IllegalStateException("The module refused");
                });
        view.extensionSession()
            .loadedModules()
            .getFirst()
            .context()
            .overlay("broken", () -> new Viewport.Overlay(List.of(broken)));
        return null;
      });
      edt(() -> null);
      edt(() -> {
        pane.setSize(640, 480);
        lay(pane);
        pane.moveTo(new Camera(42, 5, 40, Math.PI, 0, 10));
        paint(pane);
        pane.click(320, 240);
        return null;
      });
      edt(() -> {
        var notice = ExtensionUiFixture.named(view, "extensionProblem");
        assertNotNull(notice, "the failure is reported where the extension's others are");
        assertTrue(text(notice).contains("fixture.test couldn’t finish the action."), text(notice));
        return null;
      });
    } finally {
      close(view);
    }
  }

  @Test
  void aLayerSwitchedOffStaysOffWhenTheSiteOpensAgain() throws Exception {
    var open = ExtensionUiFixture.open(temporary, Theme.DARK);
    var first = open.view();
    try {
      var pane = edt(first::view3dPane);
      edt(() -> look(pane));
      // What moving the camera saves is written first, so the save waited for below is the
      // switch's own. A window saves 800 ms after its last change.
      Thread.sleep(2000);
      // The check box is placed over the key after the pass that painted it.
      edt(() -> {
        var box = (JCheckBox) ExtensionUiFixture.named(pane, "overlayLayer " + GUIDE);
        assertNotNull(box, "the key has the layer's check box");
        box.doClick();
        assertEquals(Set.of(GUIDE), pane.hiddenOverlays());
        return null;
      });
      var store =
          SiteStateStore.open(
              new StudioPreferences(temporary.resolve("state/preferences.properties"))
                  .siteStatesDirectory(),
              open.site().root());
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
      while (!store.remembered().hiddenOverlays().contains(GUIDE)) {
        assertTrue(System.nanoTime() < deadline, "the switch is saved with the window open");
        Thread.sleep(50);
      }
    } finally {
      close(first);
    }
    var second = reopen(open.site().root());
    try {
      assertEquals(Set.of(GUIDE), edt(() -> second.view3dPane().hiddenOverlays()));
    } finally {
      close(second);
    }
  }

  private WorkspaceView reopen(Path site) throws Exception {
    var preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    var model = DemoSite.openLocal(site);
    return edt(() ->
        WorkspaceView.of(model)
            .onQuit(() -> {})
            .preferences(preferences)
            .mutationRuns(new MutationRuns())
            .engine(WorkspaceEngine.none())
            .build());
  }

  private static Void look(View3dPane pane) {
    pane.setSize(640, 480);
    lay(pane);
    pane.moveTo(AT_SUPPORT);
    paint(pane);
    return null;
  }

  private static void lay(java.awt.Container container) {
    container.doLayout();
    for (var child : container.getComponents())
      if (child instanceof java.awt.Container nested) lay(nested);
  }

  private static void paint(View3dPane pane) {
    var image = new BufferedImage(pane.getWidth(), pane.getHeight(), BufferedImage.TYPE_INT_RGB);
    var g = image.createGraphics();
    try {
      pane.paint(g);
    } finally {
      g.dispose();
    }
  }

  private static String text(java.awt.Component component) {
    var text = new StringBuilder();
    if (component instanceof JLabel label) text.append(label.getText()).append('\n');
    if (component instanceof JTextComponent area) text.append(area.getText()).append('\n');
    if (component instanceof java.awt.Container container)
      for (var child : container.getComponents()) text.append(text(child));
    return text.toString();
  }

  private static java.awt.Component paneOf(WorkspaceView view) {
    return view.extensionPanes().find("extension.fixture.test.status").component();
  }

  private static void close(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(view::dispose);
  }
}
