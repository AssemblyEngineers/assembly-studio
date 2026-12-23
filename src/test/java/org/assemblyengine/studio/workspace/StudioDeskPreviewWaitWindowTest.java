package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Motion;
import org.assemblyengine.studio.ui.Splitter;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.CutRegion;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.drawing.DrawingTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/// Commands that bring a hidden preview forward, in a real window with the dividers moving. A pane
/// has a size only there, and only there does a divider glide.
@EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
class StudioDeskPreviewWaitWindowTest {
  private static final Camera AWAY = new Camera(5000, 80, 5000, 0, 0.5, 40);

  /// How the preview stands as the window opens.
  private enum Opening {
    SHOWING,
    PREVIEW_CLOSED,
    SOURCE_FOCUSED
  }

  private WorkspaceView view;
  private StudioDesk desk;
  private JFrame frame;
  private boolean motion;

  @AfterEach
  void closeWorkspace() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      Motion.enable(motion);
      StudioDeskTest.closeWorkspace(view, frame);
    });
  }

  @Test
  void aSelectionFramedAsThePreviewGlidesBackIsFittedToTheSizeItSettlesAt() throws Exception {
    openWorkspace(Opening.SHOWING);
    edt(() -> {
      desk.showPane("inspector");
      return null;
    });
    selectPlatform();
    settle();
    edt(() -> {
      Motion.enable(true);
      view.run("studio.source");
      return null;
    });
    settle();
    lookAway();

    edt(() -> {
      var pane = view.view3dPane();
      assertFalse(pane.isShowing(), "the source has the window");
      view.run("view.show-selection");
      // It has had a size, so the change is made at once, against the size it is going back to.
      assertNotEquals(AWAY, pane.camera());
      return null;
    });
    // The layout that follows starts the glide.
    until("glide the preview back", () -> gliding(view));
    settle();
    assertFramedForTheSettledPreview();
  }

  @Test
  void aSelectionShownBeforeThePreviewHasASizeWaitsOutTheGlide() throws Exception {
    openWorkspace(Opening.SOURCE_FOCUSED);
    selectPlatform();
    settle();
    cutTheSelectionAway();
    lookAway();
    var glided = new AtomicBoolean();
    var framedMidGlide = new AtomicBoolean();
    var watch =
        new Timer(
            2,
            event -> {
              if (!gliding(view)) return;
              glided.set(true);
              if (!view.view3dPane().camera().equals(AWAY)) framedMidGlide.set(true);
            });
    edt(() -> {
      var pane = view.view3dPane();
      assertEquals(0, pane.getWidth(), "the preview has never been laid out");
      Motion.enable(true);
      watch.start();
      view.run("view.show-selection");
      assertEquals(AWAY, pane.camera(), "nothing to fit yet");
      return null;
    });
    until("frame the selection", () -> !view.view3dPane().camera().equals(AWAY));
    settle();
    edt(() -> {
      watch.stop();
      return null;
    });

    assertTrue(glided.get(), "the preview glided in");
    assertFalse(framedMidGlide.get(), "framed while the divider was still moving");
    assertFramedForTheSettledPreview();
  }

  @Test
  void threeDThenTopWithThePreviewHiddenEndsInTop() throws Exception {
    openWorkspace(Opening.PREVIEW_CLOSED);
    edt(() -> {
      Motion.enable(true);
      view.run("scene.mode-3d");
      view.run("scene.mode-plan");
      return null;
    });
    settle();

    edt(() -> {
      assertEquals(ViewMode.PLAN, view.view3dPane().mode());
      return null;
    });
  }

  @Test
  void renderedViewsChosenAfterAWaitingModeStayChosen() throws Exception {
    openWorkspace(Opening.PREVIEW_CLOSED);
    edt(() -> {
      view.run("scene.mode-plan");
      view.run("scene.mode-render");
      return null;
    });
    settle();

    edt(() -> {
      assertEquals(ViewMode.RENDER, view.view3dPane().mode());
      return null;
    });
  }

  @Test
  void aStartedToolAsksForTheCanvasOfTheModeItChangesTo() throws Exception {
    openWorkspace(Opening.PREVIEW_CLOSED);
    var asked = new ArrayList<Component>();
    var tool =
        new ToolClient.ToolInfo("fixture.gate", "drag", List.of(), List.of(), List.of(), List.of());
    edt(() -> {
      var pane = view.view3dPane();
      DrawingTestHooks.focusRequest(view.toolsForTest(), asked::add);
      pane.setMode(ViewMode.PLAN);
      Motion.enable(true);
      DrawingTestHooks.showWorkerDrawing(view.toolsForTest(), tool);
      assertEquals(List.of(), asked, "the mode has not changed yet");
      // With the keyboard elsewhere, the request is made whatever the reveal did with it.
      view.editorPanel().requestFocus();
      return null;
    });
    until("ask for the keyboard", () -> !asked.isEmpty());
    settle();

    edt(() -> {
      var pane = view.view3dPane();
      assertEquals(ViewMode.SCENE, pane.mode());
      assertEquals(List.of(pane), asked, "the 3D view and not the slice view");
      // Once the preview has had a size, the mode changes before the request.
      pane.setMode(ViewMode.ELEVATION);
      desk.closePane("view3d");
      asked.clear();
      DrawingTestHooks.showWorkerDrawing(view.toolsForTest(), tool);
      assertEquals(List.of(pane), asked);
      return null;
    });
  }

  @Test
  void aPreviewHiddenBeforeItSettlesDropsWhatWasWaiting() throws Exception {
    openWorkspace(Opening.PREVIEW_CLOSED);
    selectPlatform();
    // A preview with no size can't tell what is out of view, but it can tell what is cut away.
    cutTheSelectionAway();
    lookAway();
    edt(() -> {
      view.run("view.show-selection");
      view.run("scene.mode-plan");
      desk.closePane("view3d");
      return null;
    });
    // Far longer than the two looks a settled pane takes.
    Thread.sleep(500);

    edt(() -> {
      assertEquals(AWAY, view.view3dPane().camera());
      assertEquals(ViewMode.SCENE, view.view3dPane().mode());
      return null;
    });
    until("offer to show it again", () -> view.unavailableReason("view.show-selection") == null);
    edt(() -> {
      view.run("view.show-selection");
      return null;
    });
    until("frame the selection", () -> !view.view3dPane().camera().equals(AWAY));
  }

  @Test
  void aSiteClosedBeforeThePreviewSettlesMakesNoChange() throws Exception {
    openWorkspace(Opening.PREVIEW_CLOSED);
    edt(() -> {
      view.run("scene.mode-plan");
      view.dispose();
      return null;
    });
    Thread.sleep(500);

    edt(() -> {
      assertEquals(ViewMode.SCENE, view.view3dPane().mode());
      return null;
    });
  }

  private void cutTheSelectionAway() throws Exception {
    edt(() -> {
      view.view3dPane().cutRegion(CutRegion.above(-64));
      return null;
    });
  }

  /// Turns the camera from the selection, which is when the window offers to show it.
  private void lookAway() throws Exception {
    edt(() -> {
      view.view3dPane().moveTo(AWAY);
      return null;
    });
    until("offer to show it", () -> view.unavailableReason("view.show-selection") == null);
  }

  /// Framing again over a preview at rest gives what a fit for its settled size is.
  private void assertFramedForTheSettledPreview() throws Exception {
    edt(() -> {
      var pane = view.view3dPane();
      var framed = pane.camera();
      pane.showSelectionInView();
      assertEquals(pane.camera(), framed);
      return null;
    });
  }

  private void selectPlatform() throws Exception {
    edt(() -> {
      view.reveal("platform_deck");
      return null;
    });
    until("select the element", () -> "platform_deck".equals(view.selectedElementForTest()));
  }

  private void openWorkspace(Opening opening) throws Exception {
    var loaded = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      motion = Motion.enabled();
      Motion.enable(false);
      StudioTheme.install(Theme.DARK);
      var previousHost = WorkspaceView.hostFactory;
      StudioDesk.install();
      try {
        view =
            new WorkspaceView(DemoSite.open(Path.of("demo/sites/neotrains-east").toAbsolutePath()));
      } finally {
        WorkspaceView.hostFactory = previousHost;
      }
      desk = (StudioDesk) view.dockHost();
      view.onStateChanged(() -> {
        if (!view.loading()) loaded.countDown();
      });
      if (!view.loading()) loaded.countDown();
      frame = new JFrame("Preview wait test");
      frame.setContentPane(view);
      if (opening == Opening.PREVIEW_CLOSED) desk.closePane("view3d");
      if (opening == Opening.SOURCE_FOCUSED) view.run("studio.source");
      frame.setSize(1280, 860);
      frame.setVisible(true);
      frame.toFront();
    });
    assertTrue(loaded.await(10, TimeUnit.SECONDS), "The demo site did not open");
  }

  /// Waits for the dividers to stop and the preview to keep its size, with time after for what
  /// waited on that to have run.
  private void settle() throws Exception {
    var seen = new ArrayList<>();
    until(
        "settle",
        () -> {
          var now = gliding(view) ? null : List.of(view.view3dPane().getSize(), view.getSize());
          if (now == null) seen.clear();
          else if (!seen.isEmpty() && !seen.getLast().equals(now)) seen.clear();
          if (now != null) seen.add(now);
          return seen.size() > 10;
        });
  }

  private static boolean gliding(Container root) {
    if (root instanceof Splitter split && split.moving()) return true;
    for (var child : root.getComponents())
      if (child instanceof Container container && gliding(container)) return true;
    return false;
  }

  private static <T> T edt(Callable<T> call) throws Exception {
    var task = new FutureTask<>(call);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }

  private static void until(String what, Callable<Boolean> condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!edt(condition)) {
      assertTrue(System.nanoTime() < deadline, () -> "did not " + what);
      Thread.sleep(20);
    }
  }
}
