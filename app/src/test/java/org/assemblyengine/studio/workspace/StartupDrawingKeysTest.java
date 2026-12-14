package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Dialog;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.swing.AbstractButton;
import javax.swing.JDialog;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.StartupFocusBridge;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StartupDrawingKeysTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  @TempDir Path temporary;

  @Test
  void drawingStartedWhileAnotherWindowHasFocusReceivesKeysAfterActivation() throws Exception {
    var fixture =
        Path.of(
            System.getenv()
                .getOrDefault(
                    "AE_EARTHWORKS_FIXTURE",
                    ROOT.resolve("../assembly-earthworks/build/fixture").toString()));
    var engine = TestEngine.earthworksRuntime().resolve("ae");
    assertTrue(Files.isRegularFile(fixture.resolve("ae.lock")) && Files.isExecutable(engine));
    var site = temporary.resolve("site");
    try (var files = Files.walk(fixture)) {
      for (var file : files.toList()) {
        var relative = fixture.relativize(file);
        if (relative.startsWith(".ae/jobs") || relative.startsWith(".ae/plans")) continue;
        var target = site.resolve(relative);
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
    site = site.toRealPath();
    var state = Files.createDirectories(temporary.resolve("state"));
    var pins = Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
    var consent = Files.createDirectories(state.resolve("extension-consent"));
    Files.writeString(
        consent.resolve(((String) pins.get("earthworks")).substring(7) + ".decision"), "allowed\n");
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(site, true);
    preferences.setEnginePath(engine.toAbsolutePath());
    preferences.rememberOpenSites(List.of(new StudioPreferences.RecentSite(site, null, false)));
    preferences.flushWrites().get(5, TimeUnit.SECONDS);
    var restored = StudioPreferences.deferred(state.resolve("preferences.properties"));
    try {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        StartupFocusBridge.open(ROOT, restored);
      });
      await(() -> edt(() -> frame() != null), "workspace frame");
      var frame = edt(StartupDrawingKeysTest::frame);
      await(
          () ->
              edt(() ->
                  KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusedWindow()
                      == frame),
          "restored workspace activation");
      var view = (WorkspaceView) frame.getContentPane();
      WorkspaceTestSupport.awaitLoaded(view);
      edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> {
        view.editorPanel().open(Path.of("grade.ae"), 1, 1);
        view.view3dPane().setMode(ViewMode.PLAN);
      });
      await(
          () ->
              edt(() -> {
                view.reveal("grade");
                var add = (AbstractButton) named(view.elementInspector(), "add-areas");
                return add != null && add.isEnabled();
              }),
          "enabled Add area");
      var dialog =
          edt(() -> new JDialog((Window) null, "Loading", Dialog.ModalityType.APPLICATION_MODAL));
      SwingUtilities.invokeLater(() -> {
        dialog.setSize(240, 100);
        dialog.setVisible(true);
      });
      await(
          () ->
              edt(() ->
                  KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusedWindow()
                      == dialog),
          "loading dialog focus");
      SwingUtilities.invokeAndWait(() -> {
        assertSame(
            dialog,
            KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusedWindow(),
            "the first drawing starts while the dialog owns focus");
        ((AbstractButton) named(view.elementInspector(), "add-areas")).doClick(0);
        assertNull(view.unavailableReason("tools.cancel"));
        dialog.dispose();
      });
      SwingUtilities.invokeAndWait(() -> {
        frame.toFront();
        frame.requestFocus();
      });
      await(
          () ->
              edt(() ->
                  KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusedWindow()
                      == frame),
          "workspace activation");
      await(
          () ->
              edt(() ->
                  KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner()
                      == view.view3dPane().sliceView()),
          "drawing canvas focus after activation");
      key(KeyEvent.VK_ESCAPE, (char) 27);
      await(
          () -> edt(() -> view.unavailableReason("tools.cancel") != null),
          "Escape cancels the drawing");
      SwingUtilities.invokeAndWait(
          () -> ((AbstractButton) named(view.elementInspector(), "add-areas")).doClick(0));
      await(() -> edt(() -> view.unavailableReason("tools.cancel") == null), "second drawing");
      SwingUtilities.invokeAndWait(() -> {
        var session = view.toolsForTest().session();
        session.addCell(new org.assemblyengine.studio.serve.Point(5, -56, 5));
        session.oppositeCorner(new org.assemblyengine.studio.serve.Point(9, -56, 9));
      });
      await(() -> edt(() -> view.unavailableReason("tools.commit") == null), "height step");
      await(
          () ->
              edt(() ->
                  KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner()
                      == view.view3dPane().sliceView()),
          "height canvas focus");
      key(KeyEvent.VK_ENTER, '\n');
      SwingUtilities.invokeAndWait(() -> {
        var session = view.toolsForTest().session();
        assertTrue(
            session.hostDraft() == null || session.busy(),
            () ->
                "Return left drawing active: "
                    + session.message()
                    + ", notice="
                    + session.notice()
                    + ", commit="
                    + view.unavailableReason("tools.commit")
                    + ", focus="
                    + KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner());
      });
      await(
          () -> edt(() -> view.unavailableReason("tools.cancel") != null),
          "Return finishes the drawing");
    } finally {
      SwingUtilities.invokeAndWait(() ->
          Arrays.stream(Window.getWindows())
              .filter(Window::isDisplayable)
              .forEach(Window::dispose));
    }
  }

  private static WorkspaceFrame frame() {
    return Arrays.stream(Window.getWindows())
        .filter(WorkspaceFrame.class::isInstance)
        .filter(Window::isShowing)
        .map(WorkspaceFrame.class::cast)
        .findFirst()
        .orElse(null);
  }

  private static void key(int code, char character) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var manager = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      var owner = manager.getFocusOwner();
      assertNotNull(owner);
      for (int id : new int[] {KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED})
        manager.dispatchEvent(
            new KeyEvent(owner, id, System.currentTimeMillis(), 0, code, character));
    });
  }

  private interface Condition {
    boolean ready() throws Exception;
  }

  private static void await(Condition condition, String description) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (!condition.ready()) {
      if (System.nanoTime() >= deadline) fail("Timed out waiting for " + description);
      Thread.sleep(20);
    }
  }
}
