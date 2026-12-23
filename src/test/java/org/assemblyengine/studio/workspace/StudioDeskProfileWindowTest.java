package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Window;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.QuickPicker;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.SliceSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/// The profile panel where only a real window shows it: pane sizes, keyboard focus and floating.
@EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
class StudioDeskProfileWindowTest {
  private WorkspaceView view;
  private StudioDesk desk;
  private JFrame frame;
  private final Bridge bridge = new Bridge();
  private Registration registration;

  @AfterEach
  void closeWorkspace() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioDeskTest.closeWorkspace(view, frame));
  }

  @Test
  void aMarkerPickedWhileThePreviewHasNoSizeBringsItForwardAndFramesItsCells() throws Exception {
    // A preview that was closed as the window opened has never been laid out.
    openWorkspace(true);
    var before =
        edt(() -> {
          assertEquals(0, view.view3dPane().getWidth());
          return view.view3dPane().camera();
        });
    pickFromTheKeyboard();
    until("tell the source", () -> !bridge.picks.isEmpty());
    edt(() -> {
      var pane = view.view3dPane();
      assertTrue(pane.isShowing(), "the preview came forward");
      var framed = pane.camera();
      assertNotEquals(before, framed, "and its camera moved");
      pane.moveTo(before);
      pane.frameFinding(new SliceSource.Extent(4, -61, 4, 10, -58, 10));
      assertEquals(pane.camera(), framed, "to the marker's cells");
      return null;
    });
  }

  // Picks and findings bring the preview forward the way Show in view does.
  @Test
  void showingTheSelectionWithThePreviewClosedFramesItOnceThePreviewHasASize() throws Exception {
    openWorkspace(false);
    edt(() -> {
      view.reveal("platform_deck");
      return null;
    });
    until("select the element", () -> "platform_deck".equals(view.selectedElementForTest()));
    var away = new Camera(5000, 80, 5000, 0, 0.5, 40);
    edt(() -> {
      desk.closePane("view3d");
      view.view3dPane().moveTo(away);
      return null;
    });
    until("offer to show it", () -> view.unavailableReason("view.show-selection") == null);
    edt(() -> {
      view.run("view.show-selection");
      return null;
    });
    until(
        "frame the selection",
        () -> view.view3dPane().isShowing() && !away.equals(view.view3dPane().camera()));
  }

  @Test
  void aMarkerPickedFromTheKeyboardInProfileModeLeavesTheFocusWithTheView() throws Exception {
    openWorkspace(false);
    edt(() -> {
      view.run("scene.mode-profile");
      return null;
    });
    // The chart's view takes the focus, as a click on the chart gives it.
    var chart =
        edt(() -> {
          var part = named(view.view3dPane(), "profileChart");
          while (!part.isFocusable() || !part.getClass().getSimpleName().equals("ProfileView"))
            part = part.getParent();
          return (JComponent) part;
        });
    until("show the chart", () -> chart.isShowing() && chart.getWidth() > 0);
    edt(() -> chart.requestFocusInWindow());
    until("focus the chart", chart::isFocusOwner);
    pickFromTheKeyboard();
    until("leave Profile mode", () -> !chart.isShowing());
    until(
        "give the view the keyboard",
        () -> focusOwner() == view.view3dPane() && !bridge.picks.isEmpty());
  }

  @Test
  void aFloatingProfileComesBackFromAReloadWithoutTheKeyboardAndDockedAfterReopening()
      throws Exception {
    openWorkspace(false);
    var chart = edt(() -> view.view3dPane().profilePanel());
    var moved = new Rectangle(160, 140, 520, 300);
    edt(() -> {
      desk.floatPane("profile");
      SwingUtilities.getWindowAncestor(chart).setBounds(moved);
      frame.toFront();
      view.editorPanel().requestFocus();
      return null;
    });
    until("focus the workspace", () -> focusOwner() != null && inFrame(focusOwner()));
    // Focus passes between windows over several events, so it is read once they are through.
    Thread.sleep(500);
    var working = edt(StudioDeskProfileWindowTest::focusOwner);
    assertTrue(working != null && inFrame(working), "the workspace has the keyboard");

    edt(() -> {
      registration.close();
      registration = view.view3dPane().extensionProfile("section", bridge);
      return null;
    });
    until("float again", () -> desk.isFloating("profile") && chart.isShowing());
    // A window that takes the focus does so some events after it is shown.
    Thread.sleep(500);
    edt(() -> {
      assertEquals(moved, SwingUtilities.getWindowAncestor(chart).getBounds());
      assertEquals(working, focusOwner(), "the builder keeps the keyboard");
      return null;
    });

    var saved = edt(() -> desk.captureLayout());
    edt(() -> {
      registration.close();
      desk.resetLayout();
      try {
        desk.applySnapshot(DeskLayouts.decode(saved), true);
      } catch (IOException e) {
        throw new AssertionError(e);
      }
      registration = view.view3dPane().extensionProfile("section", bridge);
      return null;
    });
    Thread.sleep(500);
    edt(() -> {
      assertFalse(desk.isFloating("profile"), "no window of its own after reopening");
      assertEquals("profile", desk.selectedDrawerPane());
      for (var window : frame.getOwnedWindows()) assertFalse(window.isShowing());
      return null;
    });
  }

  @Test
  void aFloatingProfileWhoseScreenIsGoneComesBackOverTheWorkspace() throws Exception {
    openWorkspace(false);
    var chart = edt(() -> view.view3dPane().profilePanel());
    edt(() -> {
      desk.floatPane("profile");
      var window = SwingUtilities.getWindowAncestor(chart);
      // The system keeps a window that is showing on a screen, so it is moved while it is not.
      window.setVisible(false);
      window.setBounds(-30_000, -30_000, 520, 300);
      registration.close();
      registration = view.view3dPane().extensionProfile("section", bridge);
      return null;
    });
    until("float again", () -> desk.isFloating("profile") && chart.isShowing());

    edt(() -> {
      var window = SwingUtilities.getWindowAncestor(chart).getBounds();
      var middle = new Point((int) window.getCenterX(), (int) window.getCenterY());
      assertTrue(frame.getBounds().contains(middle), () -> "placed at " + window);
      return null;
    });
  }

  /// Runs the command that opens the marker list, and chooses the list's first marker.
  private void pickFromTheKeyboard() throws Exception {
    edt(() -> {
      view.run("view.pick-profile-marker");
      return null;
    });
    var picker = new AtomicReference<QuickPicker<?>>();
    until(
        "open the list",
        () -> {
          for (var window : frame.getOwnedWindows())
            if (window.isShowing() && window instanceof JDialog dialog)
              picker.set(pickerIn(dialog.getContentPane()));
          return picker.get() != null;
        });
    // A choice is made with the keyboard, which the list has only once its field does.
    until(
        "focus the list",
        () -> focusOwner() != null && "profileMarkerSearch".equals(focusOwner().getName()));
    edt(() -> {
      if (!view.view3dPane().profileShowing()) {
        throw new AssertionError("the list opens over a chart that is on screen");
      }
      picker.get().chooseSelected();
      return null;
    });
  }

  private void openWorkspace(boolean previewClosed) throws Exception {
    var loaded = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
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
      frame = new JFrame("Profile panel test");
      frame.setContentPane(view);
      if (previewClosed) desk.closePane("view3d");
      frame.setSize(1440, 900);
      frame.setVisible(true);
      frame.toFront();
    });
    assertTrue(loaded.await(10, TimeUnit.SECONDS), "The demo site did not open");
    edt(() -> {
      // The recorded site has a profile of its own, whose markers would join the list.
      view.view3dPane().useProfile(null);
      registration = view.view3dPane().extensionProfile("section", bridge);
      return null;
    });
  }

  private static QuickPicker<?> pickerIn(Container root) {
    if (root instanceof QuickPicker<?> picker) return picker;
    for (var child : root.getComponents())
      if (child instanceof Container container) {
        var found = pickerIn(container);
        if (found != null) return found;
      }
    return null;
  }

  private static Component named(Container root, String name) {
    if (name.equals(root.getName())) return root;
    for (var child : root.getComponents())
      if (child instanceof Container container) {
        var found = named(container, name);
        if (found != null) return found;
      }
    return null;
  }

  private boolean inFrame(Component component) {
    Window window = SwingUtilities.getWindowAncestor(component);
    return window == frame;
  }

  private static Component focusOwner() {
    return KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
  }

  private static <T> T edt(Callable<T> call) throws Exception {
    var task = new FutureTask<>(call);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }

  private static void until(String what, Callable<Boolean> condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!edt(condition)) {
      assertTrue(
          System.nanoTime() < deadline,
          () -> "did not " + what + ", the focus is on " + focusOwner());
      Thread.sleep(20);
    }
  }

  /// A source with one support, whose cells are away from where the camera opens.
  private static final class Bridge implements ProfileSource {
    final List<Pick> picks = new ArrayList<>();

    @Override
    public List<Line> lines() {
      return List.of(new Line("Deck", List.of(new Point(0, 9), new Point(14, 9))));
    }

    @Override
    public List<Marker> markers() {
      var cells = new Jobs.Box(new Jobs.Cell(4, -61, 4), new Jobs.Cell(10, -58, 10));
      return List.of(new Marker("p1", 2, 0, 9, "P1", MarkerState.NORMAL, Optional.of(cells)));
    }

    @Override
    public void picked(Pick pick) {
      picks.add(pick);
    }

    @Override
    public Registration listen(Runnable changed) {
      return () -> {};
    }
  }
}
