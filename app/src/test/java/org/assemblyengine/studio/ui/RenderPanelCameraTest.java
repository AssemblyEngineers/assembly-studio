package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.RenderImage;
import org.assemblyengine.studio.artifacts.RenderInspection;
import org.assemblyengine.studio.artifacts.RenderInspection.Camera;
import org.assemblyengine.studio.artifacts.RenderInspection.Position;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RenderPanelCameraTest {
  private static final String PLAN = "p-0000000000000001";
  private static final String OTHER_PLAN = "p-0000000000000002";
  private static final String ORBIT_RIGHT = "render.orbit-right";
  private static final String ORBIT_LEFT = "render.orbit-left";

  @TempDir Path folder;

  private Path archive;
  private String fingerprint;
  private Fake runner;
  private Backend backend;
  private RenderPanel panel;

  @BeforeEach
  void open() throws Exception {
    archive = Files.writeString(folder.resolve("assets.zip"), "the archive of the render");
    fingerprint =
        "sha256:"
            + HexFormat.of()
                .formatHex(
                    MessageDigest.getInstance("SHA-256")
                        .digest("the archive of the render".getBytes(StandardCharsets.UTF_8)));
    backend = new Backend();
    runner = new Fake();
    panel =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          var created = new RenderPanel(backend, id -> {});
          created.onCameraRun(runner);
          return created;
        });
  }

  @AfterEach
  void close() throws Exception {
    runner.releaseAll();
    edt(() -> {
      panel.close();
      return null;
    });
  }

  @Test
  void withoutARunnerTheCameraActionsSayWhyAndTheControlsStayHidden() throws Exception {
    var bare = edt(() -> new RenderPanel(backend, id -> {}));
    edt(() -> bare.showPlan(PLAN)).get(5, TimeUnit.SECONDS);
    assertEquals(CameraControl.NO_RUNNER, edt(() -> bare.cameraUnavailable(ORBIT_LEFT)));
    assertFalse(edt(() -> find(bare, "renderCameraBar").isVisible()));
    edt(() -> {
      bare.close();
      return null;
    });
  }

  @Test
  void aMoveRunsOnceDrawsTheMovedImageAndLeavesTheDefaultEntryAlone() throws Exception {
    var defaults = List.copyOf(backend.entries);
    show();
    assertNull(edt(() -> panel.cameraUnavailable(ORBIT_RIGHT)));
    edt(() -> {
      panel.runCamera(ORBIT_RIGHT);
      return null;
    });
    await(() -> details(panel).contains("Moved camera: orbit 15"));
    assertEquals(List.of(camera(15, 0, 100)), runner.cameras);
    assertTrue(edt(() -> caption().contains("Moved camera: orbit 15°, tilt 0°, distance 100%")));
    assertTrue(edt(() -> caption().contains("Not part of the inspection record.")));
    assertTrue(details(panel).contains("ae render"));
    // The default entries are still there, and the moved one sits beside the default of its image.
    assertEquals(3, backend.entries.size());
    assertEquals(defaults, backend.entries.subList(0, 2));
    assertEquals(camera(15, 0, 100), backend.entries.get(2).camera());
    assertTrue(edt(() -> find(panel, "renderCameraMoved").isVisible()));
  }

  @Test
  void rapidMovesLeaveOneRunningAndOneWaitingAndOnlyTheLastRunsNext() throws Exception {
    runner.hold();
    show();
    edt(() -> {
      for (int i = 0; i < 5; i++) panel.runCamera(ORBIT_RIGHT);
      return null;
    });
    await(() -> runner.started.get() == 1);
    assertTrue(edt(() -> caption().contains("Rendering moved camera")));
    runner.releaseOne();
    await(() -> runner.started.get() == 2);
    runner.releaseAll();
    await(() -> details(panel).contains("Moved camera: orbit 75"));
    assertEquals(List.of(camera(15, 0, 100), camera(75, 0, 100)), runner.cameras);
    assertEquals(1, runner.mostAtOnce.get());
    assertEquals(75, backend.entries.get(2).camera().orbit());
  }

  @Test
  void aResultAfterTheSelectionChangedNeverReplacesTheNewPicture() throws Exception {
    runner.hold();
    show();
    edt(() -> {
      panel.runCamera(ORBIT_RIGHT);
      return null;
    });
    await(() -> runner.started.get() == 1);
    // Another plan is selected while the render runs.
    backend.plans.add(OTHER_PLAN);
    edt(() -> panel.showPlan(OTHER_PLAN)).get(5, TimeUnit.SECONDS);
    runner.releaseAll();
    Thread.sleep(300);
    assertFalse(edt(() -> details(panel).contains("Moved camera")));
    assertFalse(edt(() -> caption().contains("Rendering moved camera")));
    // The running render was stopped, and nothing else started.
    assertEquals(1, runner.started.get());
    assertTrue(runner.cancelled.get() > 0);
  }

  @Test
  void changingTheViewOrImageDropsTheWaitingMove() throws Exception {
    runner.hold();
    show();
    edt(() -> {
      panel.runCamera(ORBIT_RIGHT);
      panel.runCamera(ORBIT_RIGHT);
      return null;
    });
    await(() -> runner.started.get() == 1);
    edt(() -> {
      ((JComboBox<?>) find(panel, "renderImages")).setSelectedItem("before");
      return null;
    });
    runner.releaseAll();
    Thread.sleep(300);
    assertEquals(1, runner.started.get());
    assertFalse(edt(() -> details(panel).contains("Moved camera")));
  }

  @Test
  void anArchiveThatIsNotTheOneTheRenderUsedBlocksTheMovesWithAReason() throws Exception {
    Files.writeString(archive, "another archive");
    show();
    var reason = edt(() -> panel.cameraUnavailable(ORBIT_RIGHT));
    assertEquals(CameraControl.NEEDS_RENDER, reason);
    edt(() -> {
      panel.runCamera(ORBIT_RIGHT);
      return null;
    });
    Thread.sleep(200);
    assertTrue(runner.cameras.isEmpty());
    var button = (JButton) find(panel, "renderCameraorbit-right");
    assertEquals(CameraControl.NEEDS_RENDER, edt(() -> button.getToolTipText()));
  }

  @Test
  void anArchiveReplacedAtTheSamePathIsComparedAgain() throws Exception {
    show();
    assertEquals(null, edt(() -> panel.cameraUnavailable(ORBIT_RIGHT)));
    Files.writeString(archive, "an archive that came after the render, and is longer");
    edt(() -> {
      panel.runCamera(ORBIT_RIGHT);
      return null;
    });
    await(() -> CameraControl.NEEDS_RENDER.equals(panel.cameraUnavailable(ORBIT_RIGHT)));
    Thread.sleep(200);
    assertTrue(runner.cameras.isEmpty());
    assertEquals(0, runner.started.get());
  }

  @Test
  void aSiteWithoutAnArchiveSaysToRenderAgain() throws Exception {
    runner.archive = null;
    show();
    assertEquals(CameraControl.NEEDS_RENDER, edt(() -> panel.cameraUnavailable(ORBIT_RIGHT)));
  }

  @Test
  void aRefusalIsShownInPlainWordsAndTheImageStays() throws Exception {
    runner.refusal = "Render refused: the renders folder breaks a rule (AE7002 renders_broken).";
    show();
    edt(() -> {
      panel.runCamera(ORBIT_RIGHT);
      return null;
    });
    await(() -> find(panel, "renderLoadFailure") != null);
    assertTrue(edt(() -> says(find(panel, "renderLoadFailure"), "renders_broken")));
    assertEquals(2, backend.entries.size());
    // The next move starts from the camera that last drew, not from the refused one.
    runner.refusal = null;
    edt(() -> {
      panel.runCamera(ORBIT_RIGHT);
      return null;
    });
    await(() -> details(panel).contains("Moved camera: orbit 15"));
  }

  @Test
  void resettingShowsTheDefaultImageWithoutRunningAnything() throws Exception {
    backend.entries.add(moved(camera(15, 0, 100)));
    showMoved();
    assertTrue(edt(() -> details(panel).contains("Moved camera")));
    assertNull(edt(() -> panel.cameraUnavailable(CameraActions.RESET)));
    edt(() -> {
      panel.runCamera(CameraActions.RESET);
      return null;
    });
    await(() -> !details(panel).contains("Moved camera"));
    assertTrue(runner.cameras.isEmpty());
    assertEquals(
        "The camera is already at its default.",
        edt(() -> panel.cameraUnavailable(CameraActions.RESET)));
  }

  @Test
  void aMoveThatLandsOnTheDefaultCameraIsAResetNotARun() throws Exception {
    backend.entries.add(moved(camera(15, 0, 100)));
    showMoved();
    edt(() -> {
      panel.runCamera(ORBIT_LEFT);
      return null;
    });
    await(() -> !details(panel).contains("Moved camera"));
    assertTrue(runner.cameras.isEmpty());
  }

  @Test
  void aMoveStartsFromTheRecordedCameraOfAMovedEntry() throws Exception {
    backend.entries.add(moved(camera(90, 20, 60)));
    showMoved();
    edt(() -> {
      panel.runCamera(ORBIT_RIGHT);
      return null;
    });
    await(() -> !runner.cameras.isEmpty());
    assertEquals(List.of(camera(105, 20, 60)), runner.cameras);
  }

  @Test
  void aPlanThatIsReadOnlyOffersNoCamera() throws Exception {
    var readOnly = edt(() -> RenderPanel.readOnly(backend));
    readOnly.onCameraRun(runner);
    edt(() -> readOnly.showPlan(PLAN)).get(5, TimeUnit.SECONDS);
    assertEquals(
        "This panel only shows saved renders.", edt(() -> readOnly.cameraUnavailable(ORBIT_LEFT)));
    assertFalse(edt(() -> find(readOnly, "renderCameraBar").isVisible()));
    edt(() -> {
      readOnly.close();
      return null;
    });
  }

  @Test
  void aPanFollowsTheLookOfTheViewNotItsName() throws Exception {
    // A declared view that looks from above pans on the compass, whatever its name.
    backend.look = "top";
    show();
    edt(() -> {
      panel.runCamera("render.pan-right");
      return null;
    });
    await(() -> !runner.cameras.isEmpty());
    assertEquals(new Position(1, 0, 0), runner.cameras.get(0).shift());
  }

  @Test
  void aDragTurnsTheCameraTheWayTheThreeDViewDoes() throws Exception {
    show();
    var drag = find(panel, "renderImage");
    edt(() -> {
      var press = mouse(drag, java.awt.event.MouseEvent.MOUSE_PRESSED, 10, 10);
      var release = mouse(drag, java.awt.event.MouseEvent.MOUSE_RELEASED, 50, 50);
      for (var listener : drag.getMouseListeners()) listener.mousePressed(press);
      for (var listener : drag.getMouseListeners()) listener.mouseReleased(release);
      return null;
    });
    await(() -> !runner.cameras.isEmpty());
    // Right and down by 40 pixels: the 3D view turns yaw and pitch up by the drag, and its yaw and
    // pitch are the engine's orbit and tilt, so down raises the camera.
    assertEquals(camera(10, 10, 100), runner.cameras.get(0));
    var before = new org.assemblyengine.studio.view3d.Camera(0, 0, 0, 0, 0, 10);
    var after = before.orbit(0.1, 0.1);
    assertTrue(after.eye()[0] > before.eye()[0]);
    assertTrue(after.eye()[1] > before.eye()[1]);
  }

  private static java.awt.event.MouseEvent mouse(Component source, int id, int x, int y) {
    return new java.awt.event.MouseEvent(source, id, System.currentTimeMillis(), 0, x, y, 1, false);
  }

  @Test
  void aMoveAtALimitRunsNothingAndSaysSo() throws Exception {
    // The top pose already looks straight down, so tilting up draws the same image.
    backend.look = "top";
    show();
    edt(() -> {
      panel.runCamera("render.tilt-up");
      return null;
    });
    Thread.sleep(300);
    assertEquals(0, runner.started.get());
    assertTrue(edt(() -> caption().contains("at its limit")));
    // The next move that does change the picture clears the note.
    edt(() -> {
      panel.runCamera("render.tilt-down");
      return null;
    });
    await(() -> details(panel).contains("Moved camera: orbit 0°, tilt -10°"));
    assertFalse(edt(() -> caption().contains("at its limit")));
  }

  @Test
  void theLimitNoteIsClearedByAResetAndByADrag() throws Exception {
    backend.look = "top";
    backend.entries.add(moved(camera(15, 0, 100)));
    showMoved();
    edt(() -> {
      panel.runCamera("render.tilt-up");
      return null;
    });
    assertTrue(edt(() -> caption().contains("at its limit")));
    edt(() -> {
      panel.runCamera(CameraActions.RESET);
      return null;
    });
    assertFalse(edt(() -> caption().contains("at its limit")), "after a reset");

    edt(() -> {
      panel.runCamera("render.tilt-up");
      return null;
    });
    assertTrue(edt(() -> caption().contains("at its limit")));
    var drag = find(panel, "renderImage");
    edt(() -> {
      var press = mouse(drag, java.awt.event.MouseEvent.MOUSE_PRESSED, 10, 10);
      var release = mouse(drag, java.awt.event.MouseEvent.MOUSE_RELEASED, 50, 10);
      for (var listener : drag.getMouseListeners()) listener.mousePressed(press);
      for (var listener : drag.getMouseListeners()) listener.mouseReleased(release);
      return null;
    });
    assertFalse(edt(() -> caption().contains("at its limit")), "after a drag");
  }

  /// Keyboard focus with no window. When the image is hidden while it holds focus, focus goes to
  /// another control, as the window does for its first button.
  private static final class Window extends java.awt.DefaultKeyboardFocusManager
      implements FocusReturn.Grants {
    private Component owner;
    private final JButton elsewhere = new JButton("Elsewhere");
    volatile boolean lost;

    @Override
    public Component getFocusOwner() {
      return owner;
    }

    @Override
    public Component getPermanentFocusOwner() {
      return owner;
    }

    @Override
    public void grant(Component next) {
      owner = next;
    }

    void watch(Component image) {
      image.addComponentListener(
          new java.awt.event.ComponentAdapter() {
            @Override
            public void componentHidden(java.awt.event.ComponentEvent event) {
              if (owner != null && SwingUtilities.isDescendingFrom(owner, image)) {
                owner = elsewhere;
                lost = true;
              }
            }
          });
    }
  }

  @Test
  void theImageKeepsFocusWhenAMovedRenderReplacesIt() throws Exception {
    var window = new Window();
    edt(() -> {
      java.awt.KeyboardFocusManager.setCurrentKeyboardFocusManager(window);
      return null;
    });
    try {
      show();
      var viewport = panel.cameraKeyTarget();
      edt(() -> {
        window.watch(viewport);
        panel.focusView();
        return null;
      });
      edt(() -> {
        panel.runCamera(ORBIT_RIGHT);
        return null;
      });
      await(() -> details(panel).contains("Moved camera"));
      await(() -> window.lost);
      await(() -> SwingUtilities.isDescendingFrom(window.getFocusOwner(), viewport));
    } finally {
      edt(() -> {
        java.awt.KeyboardFocusManager.setCurrentKeyboardFocusManager(null);
        return null;
      });
    }
  }

  @Test
  void theImageKeepsFocusAfterAReset() throws Exception {
    var window = new Window();
    edt(() -> {
      java.awt.KeyboardFocusManager.setCurrentKeyboardFocusManager(window);
      return null;
    });
    try {
      backend.entries.add(moved(camera(15, 0, 100)));
      showMoved();
      var viewport = panel.cameraKeyTarget();
      edt(() -> {
        window.watch(viewport);
        panel.focusView();
        panel.runCamera(CameraActions.RESET);
        return null;
      });
      await(() -> window.lost);
      await(() -> SwingUtilities.isDescendingFrom(window.getFocusOwner(), viewport));
    } finally {
      edt(() -> {
        java.awt.KeyboardFocusManager.setCurrentKeyboardFocusManager(null);
        return null;
      });
    }
  }

  @Test
  void everyCameraControlIsVisibleAtTheSmallestAndDefaultWidths() throws Exception {
    backend.entries.add(moved(camera(15, 0, 100)));
    showMoved();
    var bar = (Container) find(panel, "renderCameraBar");
    int[] widths = {
      StudioTheme.px("layout-preview-compact-min-width"),
      StudioTheme.px("dock-preview-min-width"),
      StudioTheme.px("dock-overlay-width") * 2
    };
    int rows = Integer.MAX_VALUE;
    for (int width : widths) {
      for (int pass = 0; pass < 4; pass++) {
        edt(() -> {
          panel.setSize(width, 600);
          // A panel that is on no screen is not validated by Swing, so lay it out by hand. A
          // second pass lets the bar's height follow the width the first pass gave it.
          layOut(panel);
          return null;
        });
      }
      int shown = width;
      edt(() -> {
        assertTrue(bar.isVisible());
        assertTrue(bar.getWidth() > 0 && bar.getHeight() > 0, "laid out at " + shown);
        for (var control : bar.getComponents()) {
          if (!control.isVisible()) continue;
          assertTrue(control.getWidth() > 0, String.valueOf(control.getName()) + " is laid out");
          var name = String.valueOf(control.getName());
          assertTrue(control.getX() >= 0, name + " at " + shown);
          assertTrue(control.getX() + control.getWidth() <= bar.getWidth(), name + " at " + shown);
          assertTrue(
              control.getY() + control.getHeight() <= bar.getHeight(), name + " at " + shown);
        }
        assertTrue(bar.getY() + bar.getHeight() <= panel.getHeight(), "the bar fits at " + shown);
        return null;
      });
      int height = edt(bar::getHeight);
      // The narrower the pane, the more rows the controls take.
      assertTrue(height <= rows || rows == Integer.MAX_VALUE, "taller only when narrower");
      rows = height;
    }
  }

  private static void layOut(Component component) {
    if (!(component instanceof Container container)) return;
    container.doLayout();
    for (var child : container.getComponents()) layOut(child);
  }

  @Test
  void theSiteBackendReadsTheLookOfADeclaredView() throws Exception {
    var site = Files.createDirectories(folder.resolve("site"));
    var plan = Files.createDirectories(site.resolve(".ae/plans/" + PLAN));
    Files.writeString(
        plan.resolve("views.json"),
        """
        {"views":[
          {"box":{"max":[1,1,1],"min":[0,0,0]},"look":"iso","name":"porch"},
          {"box":{"max":[1,1,1],"min":[0,0,0]},"look":"top","name":"roof"}]}
        """);
    var local = RenderPanel.local(site);
    assertEquals("top", local.look(PLAN, "roof"));
    assertEquals("iso", local.look(PLAN, "porch"));
    assertEquals("top", local.look(PLAN, "top"));
  }

  @Test
  void aPanOnAnIsoLookGoesAlongTheDiagonal() throws Exception {
    show();
    edt(() -> {
      panel.runCamera("render.pan-right");
      return null;
    });
    await(() -> !runner.cameras.isEmpty());
    assertEquals(new Position(1, 0, -1), runner.cameras.get(0).shift());
  }

  @Test
  void everyRegisteredIdHasAnEditOrIsReset() {
    for (var id : CameraActions.ids()) {
      if (CameraActions.RESET.equals(id)) continue;
      assertNotNull(CameraActions.edit(id), id);
    }
    assertEquals(13, CameraActions.ids().size());
  }

  private void show() throws Exception {
    edt(() -> panel.showPlan(PLAN)).get(5, TimeUnit.SECONDS);
    await(this::archiveSettled);
  }

  private void showMoved() throws Exception {
    edt(() -> panel.showPlan(PLAN)).get(5, TimeUnit.SECONDS);
    edt(() -> {
      panel.selectRender("iso", "after", true);
      return null;
    });
    await(() -> details(panel).contains("Moved camera") && archiveSettled());
  }

  private boolean archiveSettled() {
    var reason = panel.cameraUnavailable(ORBIT_RIGHT);
    return reason == null
        || reason.equals(CameraControl.NEEDS_RENDER)
        || reason.startsWith("Studio couldn’t read");
  }

  private String caption() {
    return ((JTextArea) find(panel, "renderCaption")).getText();
  }

  private static Camera camera(int orbit, int tilt, int distance) {
    return new Camera(orbit, tilt, distance, new Position(0, 0, 0));
  }

  private RenderInspection.Rendered rendered(String image) {
    var point = new Position(0, 0, 0);
    return new RenderInspection.Rendered(
        "iso",
        image,
        new RenderInspection.Provenance(fingerprint, "0".repeat(16)),
        new RenderInspection.Frame(point, point),
        new RenderInspection.Counts(1, 2, 3, 4));
  }

  private RenderInspection.Rendered moved(Camera camera) {
    var base = rendered("after");
    return new RenderInspection.Rendered(
        "iso", "after", base.provenance(), base.frame(), base.counts(), camera);
  }

  private final class Backend implements RenderPanel.Backend {
    final List<RenderInspection.Entry> entries = new CopyOnWriteArrayList<>();
    final List<String> plans = new CopyOnWriteArrayList<>(List.of(PLAN));
    volatile String look = "iso";

    @Override
    public String look(String id, String view) {
      return look;
    }

    Backend() {
      entries.add(rendered("after"));
      entries.add(rendered("before"));
    }

    @Override
    public RenderInspection.Result inspect(String id) {
      var shown = id.equals(PLAN) ? List.copyOf(entries) : List.<RenderInspection.Entry>of();
      var sorted = new ArrayList<>(shown);
      sorted.sort(
          java.util.Comparator.comparing(RenderInspection.Entry::image)
              .thenComparing(entry -> entry.camera() != null));
      return new RenderInspection.Result(RenderInspection.Status.UNVERIFIED, "Unverified", sorted);
    }

    @Override
    public RenderImage.Result image(String id, RenderInspection.Rendered entry) {
      return new RenderImage.Result(
          RenderImage.Status.UNVERIFIED, "Image unverified", new BufferedImage(16, 9, 1));
    }
  }

  private final class Fake implements CameraRunner {
    final List<Camera> cameras = new CopyOnWriteArrayList<>();
    final AtomicInteger started = new AtomicInteger();
    final AtomicInteger cancelled = new AtomicInteger();
    final AtomicInteger mostAtOnce = new AtomicInteger();
    private final AtomicInteger inFlight = new AtomicInteger();
    private volatile CountDownLatch gate = new CountDownLatch(0);
    volatile Path archive = RenderPanelCameraTest.this.archive;
    volatile String refusal;

    void hold() {
      gate = new CountDownLatch(1);
    }

    void releaseOne() {
      gate.countDown();
      gate = new CountDownLatch(1);
    }

    void releaseAll() {
      gate.countDown();
    }

    @Override
    public String unavailable() {
      return null;
    }

    @Override
    public Path archive() {
      return archive;
    }

    @Override
    public Result run(String plan, String view, String image, Path used, Camera camera) {
      started.incrementAndGet();
      mostAtOnce.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
      try {
        var wait = gate;
        wait.await(5, TimeUnit.SECONDS);
        cameras.add(camera);
        if (refusal != null) return new Result(false, refusal, "ae render", "");
        backend.entries.removeIf(entry -> entry.camera() != null);
        backend.entries.add(moved(camera));
        return new Result(true, "Render finished.", "ae render " + camera, "");
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return new Result(false, "Stopped.", "", "");
      } finally {
        inFlight.decrementAndGet();
      }
    }

    @Override
    public void cancel() {
      cancelled.incrementAndGet();
    }
  }

  private static void await(java.util.function.BooleanSupplier condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
    while (System.nanoTime() < deadline) {
      if (edt(condition::getAsBoolean)) return;
      Thread.sleep(10);
    }
    fail("Timed out waiting for the camera state");
  }

  private static <T> T edt(Callable<T> task) throws Exception {
    var result = new AtomicReference<T>();
    SwingUtilities.invokeAndWait(() -> {
      try {
        result.set(task.call());
      } catch (RuntimeException e) {
        throw e;
      } catch (Exception e) {
        throw new RuntimeException(e);
      }
    });
    return result.get();
  }

  private static String details(Container root) {
    return ((JTextArea) find(root, "renderDetails")).getText();
  }

  private static Component find(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container container) {
        var found = find(container, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static boolean says(Component root, String words) {
    if (root instanceof javax.swing.JLabel label
        && label.getText() != null
        && label.getText().contains(words)) return true;
    if (root instanceof javax.swing.text.JTextComponent text && text.getText().contains(words))
      return true;
    if (root instanceof Container container)
      for (var child : container.getComponents()) if (says(child, words)) return true;
    return false;
  }
}
