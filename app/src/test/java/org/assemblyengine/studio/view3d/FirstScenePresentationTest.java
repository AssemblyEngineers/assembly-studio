package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.SliceSource.Extent;
import org.assemblyengine.studio.view3d.TileStreamer.PreviewProgress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class FirstScenePresentationTest {
  private static final Camera WORLD = new Camera(14, 3, 6, 2.5, 0.5, 40);
  private static final Camera TOWER = new Camera(8.5, 6.5, 8.5, 0, 0.5, 24);
  private static final Camera EAST_BLOCK = new Camera(20.5, 4.5, 4.5, 0, 0.8, 24);
  private static final Extent GROUND = new Extent(0, 0, 0, 28, 0, 12);
  private static final String WORLD_PROGRESS = "Loading the world: 25%";
  private static final String PREPARING = "Preparing the 3D view";

  @ParameterizedTest
  @EnumSource(Theme.class)
  void provisionalWorldPixelsWaitForTheFirstFittedReadback(Theme theme) throws Exception {
    var scene = new SwitchingScene(null);
    var view = open(scene, theme);
    try {
      View3dPaneTest.awaitFrame(view);
      SwingUtilities.invokeAndWait(() -> {
        view.waitingForScene(true);
        view.showPreviewProgress(new PreviewProgress(WORLD_PROGRESS, 1, 4, null, () -> {}, null));
      });
      var loading = capture(view, theme, "loading");
      var loadingText = openingText(view);

      SwingUtilities.invokeAndWait(() -> {
        view.frameCameraHome(WORLD, GROUND);
        scene.use(new TestScene());
        view.waitingForScene(false);
        view.showPreviewProgress(null);
      });
      awaitRenderer(view);
      var provisional = capture(view, theme, "waiting-for-frame");
      var framingText = openingText(view);
      assertFalse(view.cameraFramed());

      var betweenDraws =
          whileNextRenderWaits(view, scene, () -> view.frameCamera(WORLD, 0, false, GROUND));
      awaitRenderer(view);
      var fitted = capture(view, theme, "first-frame");
      var fittedText = openingText(view);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(view.cameraFramed());
        assertTrue(view.rememberCamera());
        var first = view.camera();
        view.panSteps(1, 0);
        view.resetCamera();
        assertEquals(first, view.camera());
      });
      assertAll(
          () -> assertEquals(PREPARING, loadingText),
          () -> assertEquals(PREPARING, framingText),
          () -> assertEquals(groundPixel(loading), groundPixel(provisional), "provisional pixels"),
          () -> assertEquals(groundPixel(provisional), groundPixel(betweenDraws), "stale readback"),
          () -> assertNotEquals(groundPixel(provisional), groundPixel(fitted), "fitted pixels"),
          () -> assertNull(fittedText, "the first accepted frame takes over the canvas"));
    } finally {
      SwingUtilities.invokeAndWait(view::close);
    }
  }

  @Test
  void hiddenPreviewCanSettleAndTheOtherModesKeepTheirCards() throws Exception {
    var scene = new SwitchingScene(null);
    var view = open(scene, Theme.DARK);
    try {
      View3dPaneTest.awaitFrame(view);
      SwingUtilities.invokeAndWait(() -> {
        view.setVisible(false);
        view.setMode(ViewMode.PLAN);
        beginWorld(view);
        view.frameCamera(WORLD, 0, false, GROUND);
        view.showPreviewProgress(null);
        scene.use(new TestScene());
      });
      awaitRenderer(view);
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(view.rememberCamera(), "an unmeasured 3D pose is provisional");
        view.setVisible(true);
        for (var mode : List.of(ViewMode.PLAN, ViewMode.ELEVATION, ViewMode.PROFILE)) {
          view.setMode(mode);
          assertNull(visibleOpeningText(view), mode.toString());
        }
        view.setMode(ViewMode.SCENE);
        View3dPaneTest.layoutAfresh(view);
        assertTrue(view.rememberCamera(), "entering 3D fits the available terrain");
      });
      awaitRenderer(view);
      assertNull(openingText(view));
    } finally {
      SwingUtilities.invokeAndWait(view::close);
    }
  }

  @Test
  void cancelReleasesTheHeldTerrainAndAnEmptyRetryCanSettle() throws Exception {
    var scene = new SwitchingScene(null);
    var view = open(scene, Theme.DARK);
    try {
      View3dPaneTest.awaitFrame(view);
      SwingUtilities.invokeAndWait(() -> {
        beginWorld(view);
        view.frameCamera(WORLD, 0, true);
        assertFalse(view.cameraFramed());
        view.interruptSceneOpening();
        view.showPreviewProgress(
            new PreviewProgress("World partly loaded", 1, 4, null, null, () -> {}));
        scene.use(new TestScene());
        assertEquals(WORLD, view.camera());
        assertNull(visibleOpeningText(view));
      });
      awaitRenderer(view);
      SwingUtilities.invokeAndWait(() -> {
        view.waitingForScene(true);
        beginWorld(view);
        assertNull(visibleOpeningText(view), "progress leaves the established 3D view available");
        assertFalse(view.showsEmptyState(), "waiting for new tiles leaves it available too");
        scene.use(null);
      });
      awaitRenderer(view);
      SwingUtilities.invokeAndWait(() -> {
        view.showPreviewProgress(null);
        view.finishSceneOpening();
        assertNull(visibleOpeningText(view), "an empty result ends the opening");
        assertTrue(view.showsEmptyState());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::close);
    }
  }

  @Test
  void aRestoredPoseAndDirectDragTakeAuthorityDuringOpening() throws Exception {
    var scene = new SwitchingScene(null);
    var view = open(scene, Theme.DARK);
    try {
      View3dPaneTest.awaitFrame(view);
      SwingUtilities.invokeAndWait(() -> {
        beginWorld(view);
        scene.use(new TestScene());
      });
      awaitRenderer(view);
      var waiting = View3dPaneTest.paint(view);
      var restored = WORLD.lookingAt(12, 3, 6);
      var betweenDraws =
          whileNextRenderWaits(
              view,
              scene,
              () -> {
                view.moveTo(restored);
                view.dispatchEvent(mouse(view, MouseEvent.MOUSE_PRESSED, 320, MouseEvent.BUTTON1));
                view.dispatchEvent(mouse(view, MouseEvent.MOUSE_DRAGGED, 360, MouseEvent.NOBUTTON));
                view.dispatchEvent(mouse(view, MouseEvent.MOUSE_RELEASED, 360, MouseEvent.BUTTON1));
                var dragged = view.camera();
                assertNotEquals(restored, dragged);
                view.frameCamera(WORLD, 0, false, GROUND);
                assertEquals(
                    dragged, view.camera(), "automatic framing preserves the builder's pose");
              });
      assertEquals(groundPixel(waiting), groundPixel(betweenDraws));
      awaitRenderer(view);
      assertNull(openingText(view));
    } finally {
      SwingUtilities.invokeAndWait(view::close);
    }
  }

  @Test
  void aSceneThatHasNeverRenderedCannotReportACellOrAClickMiss() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new View3dPane(new TestScene(), ignored -> {}, TOWER);
      try {
        view.setSize(520, 460);
        View3dPaneTest.layoutAfresh(view);
        view.onScenePick((ray, keepSelection) -> {
          throw new AssertionError("An unpublished scene cannot handle a click");
        });
        assertFalse(view.hasFrame());
        assertFalse(view.canPickSceneCells());
        view.click(view.getWidth() / 2, view.getHeight() / 2);
        view.zoomIn();
        assertNotEquals(TOWER, view.camera());
      } finally {
        view.close();
      }
    });
  }

  @Test
  void returningFromSideCanPickTheTowerAfterPublicationAndDuringReload() throws Exception {
    var scene = new SwitchingScene(null);
    var view = open(scene, Theme.DARK);
    var clicked = new AtomicReference<Point>();
    try {
      View3dPaneTest.awaitFrame(view);
      SwingUtilities.invokeAndWait(() -> {
        beginWorld(view);
        view.setMode(ViewMode.ELEVATION);
        view.pointerCells(ray -> {
          var meshes = scene.meshes();
          var cut = view.cutRegion();
          return cancelled ->
              Optional.ofNullable(WorldCellPick.pick(ray, cut, meshes, cancelled))
                  .flatMap(WorldCellPick.Hit::named)
                  .map(hit -> new View3dPane.Pointed(hit.cell(), "tower", hit.exact()));
        });
        view.onScenePick((ray, keepSelection) ->
            clicked.set(WorldCellPick.pick(ray, view.cutRegion(), scene.meshes()).cell()));
      });
      whileNextRenderWaits(
          view,
          scene,
          () -> {
            view.moveTo(TOWER);
            view.setMode(ViewMode.SCENE);
            View3dPaneTest.layoutAfresh(view);
            pointAndClick(view);
            assertTrue(view.pointedCell().isEmpty(), "the renderer has yet to publish the tower");
            assertNull(
                clicked.get(), "a restored pose cannot pick cells before the first publication");
          });
      awaitRenderer(view);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(view.hasCurrentSceneFrame());
        pointAndClick(view);
        assertTowerPicked(view, clicked.get());
      });
      int towerPixel = centerPixel(View3dPaneTest.paint(view));
      SwingUtilities.invokeAndWait(() -> checkRetainedFrame(view, clicked));
      awaitRenderer(view);
      assertEquals(towerPixel, centerPixel(View3dPaneTest.paint(view)), "the old frame is held");
      SwingUtilities.invokeAndWait(() -> {
        view.showPreviewProgress(null);
        view.updating(false);
      });
      awaitRenderer(view);
      assertNotEquals(towerPixel, centerPixel(View3dPaneTest.paint(view)));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(view.hasCurrentSceneFrame());
        pointAndClick(view);
        assertEquals(new Point(20, 4, 4), clicked.get());
        assertEquals(clicked.get(), view.pointedCell().orElseThrow());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::close);
    }
  }

  private static void checkRetainedFrame(View3dPane view, AtomicReference<Point> clicked) {
    view.showPreviewProgress(null);
    beginWorld(view);
    view.updating(true);
    view.setMode(ViewMode.ELEVATION);
    view.setMode(ViewMode.SCENE);
    View3dPaneTest.layoutAfresh(view);
    assertFalse(view.isOpeningShown(), "reload retains the established drawing");
    clicked.set(null);
    pointAndClick(view);
    assertTowerPicked(view, clicked.get());

    view.cutAbove(4);
    assertRetainedClickIgnored(view, clicked);
    view.cutAbove(null);
    view.setSeeThrough(true);
    assertRetainedClickIgnored(view, clicked);
    view.setSeeThrough(false);
    view.moveTo(EAST_BLOCK);
    assertRetainedClickIgnored(view, clicked);
  }

  @Test
  void aReplacementSceneCannotClaimAClickOnTheRetainedFrameAtTheSamePose() throws Exception {
    var scene = new SwitchingScene(new TestScene());
    var view = open(scene, Theme.DARK);
    var claims = new java.util.concurrent.atomic.AtomicInteger();
    try {
      SwingUtilities.invokeAndWait(() -> {
        view.moveTo(TOWER);
        view.onPickClaim(ray -> {
          claims.incrementAndGet();
          return true;
        });
      });
      View3dPaneTest.awaitCurrentSceneFrame(view);
      SwingUtilities.invokeAndWait(() -> {
        pointAndClick(view);
        assertEquals(1, claims.get());
        view.updating(true);
        var block = PickMeshes.Box.block(8, 6, 8, 0x22aa77);
        scene.use(PickMeshes.scene(List.of(PickMeshes.tile("replacement", 0, 0, List.of(block)))));
        assertEquals(TOWER, view.camera());
        assertFalse(view.canPickSceneCells(), "the retained pixels belong to the previous scene");
        pointAndClick(view);
        assertEquals(1, claims.get());
      });
      awaitRenderer(view);
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(view.canPickSceneCells(), "a finished render is not a published frame");
        pointAndClick(view);
        assertEquals(1, claims.get());
        view.updating(false);
      });
      View3dPaneTest.awaitCurrentSceneFrame(view);
      SwingUtilities.invokeAndWait(() -> {
        pointAndClick(view);
        assertEquals(2, claims.get());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::close);
    }
  }

  private static void assertRetainedClickIgnored(View3dPane view, AtomicReference<Point> clicked) {
    var selected = clicked.get();
    assertFalse(
        view.canPickSceneCells(), "the retained pixels were drawn with other view settings");
    view.click(view.getWidth() / 2, view.getHeight() / 2);
    assertSame(selected, clicked.get(), "a direct click obeys the same frame guard");
    pointAndClick(view);
    assertSame(selected, clicked.get(), "clicking the canvas preserves the selection");
    assertTrue(view.readoutText().startsWith("3D "), view.readoutText());
  }

  private static int centerPixel(BufferedImage image) {
    return image.getRGB(image.getWidth() / 2, image.getHeight() / 2);
  }

  private static void assertTowerPicked(View3dPane view, Point clicked) {
    var cell = view.pointedCell().orElseThrow();
    assertEquals(6, cell.y());
    assertEquals(cell, clicked);
  }

  private static void pointAndClick(View3dPane view) {
    int x = view.getWidth() / 2;
    int y = view.getHeight() / 2;
    var target = SwingUtilities.getDeepestComponentAt(view, x, y);
    assertNotSame(view, target, "use the canvas and its hit testing");
    var at = SwingUtilities.convertPoint(view, x, y, target);
    target.dispatchEvent(
        new MouseEvent(
            target, MouseEvent.MOUSE_MOVED, 0, 0, at.x, at.y, 0, false, MouseEvent.NOBUTTON));
    view.restPointerForTest();
    target.dispatchEvent(
        new MouseEvent(
            target,
            MouseEvent.MOUSE_PRESSED,
            0,
            InputEvent.BUTTON1_DOWN_MASK,
            at.x,
            at.y,
            1,
            false,
            MouseEvent.BUTTON1));
    target.dispatchEvent(
        new MouseEvent(
            target, MouseEvent.MOUSE_RELEASED, 0, 0, at.x, at.y, 1, false, MouseEvent.BUTTON1));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aFindingMovesProgressAndCancelToTheCenterWithoutDuplicatingThem(Theme theme)
      throws Exception {
    var view = open(new SwitchingScene(null), theme);
    try {
      SwingUtilities.invokeAndWait(() -> {
        var finding = new JLabel("Unrecognized block");
        finding.putClientProperty(View3dPane.FINDING_NOTICE, Boolean.TRUE);
        view.showPreviewProgress(
            new PreviewProgress(
                WORLD_PROGRESS,
                1,
                4,
                null,
                () -> {
                  view.interruptSceneOpening();
                  view.showPreviewProgress(null);
                },
                null));
        View3dPaneTest.layoutAfresh(view);
        assertEquals(PREPARING, visibleOpeningText(view));
        assertEquals(WORLD_PROGRESS, visibleProgressText(view));
        assertNull(visibleNamed(view, "previewOpeningStop"));
        var footerCancel = visibleNamed(view, "Cancel loading");
        assertTrue(footerCancel instanceof JButton);
        var footerPosition = SwingUtilities.convertPoint(footerCancel, 0, 0, view);

        view.designMessage(finding);
        View3dPaneTest.layoutAfresh(view);
        assertEquals(WORLD_PROGRESS, visibleOpeningText(view));
        assertNull(visibleProgressText(view));
        assertNull(visibleNamed(view, "Cancel loading"));
        view.designMessage(null);
        View3dPaneTest.layoutAfresh(view);
        assertEquals(PREPARING, visibleOpeningText(view));
        assertSame(footerCancel, visibleNamed(view, "Cancel loading"));
        assertEquals(footerPosition, SwingUtilities.convertPoint(footerCancel, 0, 0, view));

        view.designMessage(finding);
        View3dPaneTest.layoutAfresh(view);
        var stop = (JButton) visibleNamed(view, "previewOpeningStop");
        assertEquals(PreviewLoading.CANCEL, stop.getClientProperty("studio.actionId"));
        assertEquals(WORLD_PROGRESS, visibleOpeningText(view));
        stop.doClick(0);
        assertNull(visibleOpeningText(view));
        assertNull(visibleNamed(view, "previewOpeningStop"));
      });
    } finally {
      SwingUtilities.invokeAndWait(view::close);
    }
  }

  @Test
  void designCellsAloneCanSupplyTheFirstDrawing() throws Exception {
    var source = new SwitchingScene(null);
    var view = open(source, Theme.DARK);
    try {
      View3dPaneTest.awaitFrame(view);
      SwingUtilities.invokeAndWait(() -> {
        beginWorld(view);
        source.use(new DesignOnlyScene());
        view.showPreviewProgress(null);
        view.frameResidentDesign();
        assertTrue(view.rememberCamera());
      });
      awaitRenderer(view);
      assertNull(openingText(view));
      assertTrue(View3dPaneTest.distinctColors(View3dPaneTest.paint(view)) > 30, "design pixels");
    } finally {
      SwingUtilities.invokeAndWait(view::close);
    }
  }

  private static final class DesignOnlyScene implements SceneSource {
    private final TestScene scene = new TestScene();

    @Override
    public TextureAtlas atlas() {
      return scene.atlas();
    }

    @Override
    public List<TileMesh> meshes() {
      return List.of();
    }

    @Override
    public List<TileMesh> designMeshes() {
      return scene.meshes();
    }

    @Override
    public void onChange(Runnable listener) {}
  }

  private static MouseEvent mouse(View3dPane pane, int type, int x, int button) {
    return new MouseEvent(pane, type, 0, 0, x, 300, 1, false, button);
  }

  private static void beginWorld(View3dPane view) {
    view.showPreviewProgress(new PreviewProgress(WORLD_PROGRESS, 1, 4, null, () -> {}, null));
  }

  private static BufferedImage whileNextRenderWaits(
      View3dPane view, SwitchingScene scene, Runnable cameraChange) throws Exception {
    try (var paused = new PausedRender()) {
      SwingUtilities.invokeAndWait(() -> scene.use(paused));
      assertTrue(paused.entered.await(5, TimeUnit.SECONDS), "renderer reached the next sync");
      SwingUtilities.invokeAndWait(cameraChange);
      return View3dPaneTest.paint(view);
    }
  }

  private static final class PausedRender implements SceneSource, AutoCloseable {
    private final TestScene scene = new TestScene();
    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);

    @Override
    public TextureAtlas atlas() {
      entered.countDown();
      try {
        if (!release.await(10, TimeUnit.SECONDS))
          throw new IllegalStateException("Draw stayed held");
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(interrupted);
      }
      return scene.atlas();
    }

    @Override
    public List<TileMesh> meshes() {
      return scene.meshes();
    }

    @Override
    public void onChange(Runnable listener) {}

    @Override
    public void close() {
      release.countDown();
    }
  }

  private static View3dPane open(SceneSource source, Theme theme) throws Exception {
    var pane = new AtomicReference<View3dPane>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var view = new View3dPane(source, ignored -> {});
      view.setSize(520, 460);
      View3dPaneTest.layoutAfresh(view);
      view.startForTest();
      pane.set(view);
    });
    return pane.get();
  }

  private static void awaitRenderer(View3dPane view) throws Exception {
    assertTrue(view.awaitRest(View3dPaneTest.WAIT_MILLIS), "the staged draw did not finish");
    SwingUtilities.invokeAndWait(() -> {});
  }

  private static BufferedImage capture(View3dPane pane, Theme theme, String stage)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> View3dPaneTest.layoutAfresh(pane));
    var image = View3dPaneTest.paint(pane);
    View3dPaneTest.write(image, "first-scene-" + stage + "-" + theme.id());
    return image;
  }

  private static int groundPixel(BufferedImage image) {
    return image.getRGB(image.getWidth() / 2, image.getHeight() * 3 / 5);
  }

  private static String openingText(View3dPane pane) throws Exception {
    var text = new AtomicReference<String>();
    SwingUtilities.invokeAndWait(() -> text.set(visibleOpeningText(pane)));
    return text.get();
  }

  private static String visibleOpeningText(Component component) {
    var label = (JLabel) visibleNamed(component, "previewOpeningText");
    return label == null ? null : label.getText();
  }

  private static String visibleProgressText(Component component) {
    var text = (JTextComponent) visibleNamed(component, "previewLoadingText");
    return text == null ? null : text.getText();
  }

  private static Component visibleNamed(Component component, String name) {
    if (!component.isVisible()) return null;
    if (name.equals(component.getName())
        || component instanceof JButton button && name.equals(button.getText())) return component;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var match = visibleNamed(child, name);
        if (match != null) return match;
      }
    return null;
  }
}
