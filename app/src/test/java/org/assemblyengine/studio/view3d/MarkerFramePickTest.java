package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.serve.DesignCellsFile.Run;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class MarkerFramePickTest {
  private static final Camera CAMERA = new Camera(4.5, 4.5, 4.5, 0, 0.5, 16);

  @Test
  void aBuiltFindingCannotClaimAClickBeforeItsFirstFrame() throws Exception {
    var picked = new ArrayList<Integer>();
    var annotationRays = new ArrayList<Optional<Ray>>();
    var annotating = new AtomicBoolean();
    var scene = new LayeredScene(new TestScene());
    var view = open(scene);
    try {
      var published = new CountDownLatch(1);
      scene.onChange(() -> {
        if (!scene.findings().meshes().isEmpty()) published.countDown();
      });
      SwingUtilities.invokeAndWait(() -> scene.findings().show(List.of(finding(4))));
      assertTrue(published.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(view.hasFrame());
        view.onPickClaim(
            ray -> scene.findings().pick(ray, view.cutRegion()).map(picked::add).orElse(false));
        view.onAnnotationLocationClick(annotating::get, annotationRays::add);
        annotating.set(true);
        clickCenter(view);
        assertEquals(List.of(Optional.empty()), annotationRays);
        assertEquals(List.of(), picked);
      });
      View3dPaneTest.awaitCurrentSceneFrame(view);
      SwingUtilities.invokeAndWait(() -> {
        clickCenter(view);
        assertEquals(2, annotationRays.size());
        assertTrue(annotationRays.getLast().isPresent());
        assertEquals(List.of(), picked);
        annotating.set(false);
        clickCenter(view);
        assertEquals(List.of(7), picked);
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        view.close();
        scene.close();
      });
    }
  }

  @Test
  void aFindingCanReuseItsIdWhileAnOlderPublicationIsWaiting() throws Exception {
    var held = new HeldPublications();
    var notifications = new AtomicInteger();
    try (var layer = new FindingLayer(notifications::incrementAndGet, held)) {
      layer.show(List.of(finding(4)));
      var older = held.take();
      layer.show(List.of(finding(9)));
      var current = held.take();

      assertTrue(layer.isBuilding());
      assertEquals(1, layer.count());
      assertEquals(Optional.of(new FindingLayer.Cell(9, 4, 4)), layer.focus(7));
      assertTrue(layer.pick(down(4), null).isEmpty());
      assertTrue(layer.pick(down(9), null).isEmpty());

      SwingUtilities.invokeAndWait(current);
      var meshes = layer.meshes();
      assertEquals(Optional.of(7), layer.pick(down(9), null));
      SwingUtilities.invokeAndWait(older);
      assertSame(meshes, layer.meshes());
      assertTrue(layer.pick(down(4), null).isEmpty());

      int before = notifications.get();
      layer.show(List.of(finding(9)));
      assertEquals(before + 1, notifications.get(), "a reused marker still retires the old frame");
      assertSame(meshes, layer.meshes());
      assertFalse(layer.isBuilding());
    }
  }

  @Test
  void clearingAndClosingReviewDiscardDelayedPublications() throws Exception {
    var held = new HeldPublications();
    var notifications = new AtomicInteger();
    var layer = new ReviewLayer(notifications::incrementAndGet, held);
    try (layer) {
      layer.showChanges(List.of(reviewBox(4)));
      var removed = held.take();
      layer.clear();
      int afterClear = notifications.get();
      SwingUtilities.invokeAndWait(removed);
      assertEquals(afterClear, notifications.get());
      assertTrue(layer.meshes().isEmpty());
      assertTrue(layer.boxes().isEmpty());
      assertFalse(layer.isBuilding());

      layer.showCells(
          List.of(
              new Run(9, 4, 4, 1, Role.WRITE, List.of("deck"), "minecraft:stone", false, false)));
      var closed = held.take();
      assertEquals("deck", layer.boxes().getFirst().element());
      assertTrue(layer.pick(down(9), null).isEmpty());
      layer.close();
      int afterClose = notifications.get();
      SwingUtilities.invokeAndWait(closed);
      assertEquals(afterClose, notifications.get());
      assertTrue(layer.meshes().isEmpty());
      assertTrue(layer.boxes().isEmpty());
      assertTrue(layer.pick(down(9), null).isEmpty());
    }
  }

  @Test
  void aHiddenBuildCanFinishWithoutBecomingPickable() throws Exception {
    var held = new HeldPublications();
    try (var layer = new ReviewLayer(() -> {}, held)) {
      var box = reviewBox(4);
      layer.showChanges(List.of(box));
      Runnable ready = held.take();
      layer.setVisible(false);
      assertFalse(layer.isBuilding());
      SwingUtilities.invokeAndWait(ready);
      assertTrue(layer.meshes().isEmpty());
      assertTrue(layer.pick(down(4), null).isEmpty());
      layer.setVisible(true);
      assertFalse(layer.isBuilding());
      assertFalse(layer.meshes().isEmpty());
      assertEquals(Optional.of(box), layer.pick(down(4), null));
    }
  }

  @Test
  void clicksWaitForBothTheReplacementMeshAndItsPresentedFrame() throws Exception {
    try (var scene = new HeldReviewScene()) {
      var view = open(scene);
      var clicks = new Clicks();
      try {
        SwingUtilities.invokeAndWait(() -> {
          clicks.listen(view, scene.review);
          scene.review.showChanges(List.of(reviewBox(4)));
        });
        SwingUtilities.invokeAndWait(scene.held.take());
        View3dPaneTest.awaitCurrentSceneFrame(view);
        int withMarker = centerPixel(view);
        SwingUtilities.invokeAndWait(() -> {
          clickCenter(view);
          assertEquals(List.of("review at 4"), clicks.events);
          view.updating(true);
          scene.review.showChanges(List.of(reviewBox(9)));
          clicks.assertIgnored(view);
        });
        assertEquals(withMarker, centerPixel(view), "the old review marker is still displayed");
        SwingUtilities.invokeAndWait(() -> view.updating(false));

        View3dPaneTest.awaitCurrentSceneFrame(view);
        assertNotEquals(withMarker, centerPixel(view), "the base frame has no review marker");
        SwingUtilities.invokeAndWait(() -> {
          assertTrue(view.canPickSceneCells(), "the base scene has already been presented");
          clicks.assertIgnored(view);
          view.updating(true);
        });
        SwingUtilities.invokeAndWait(scene.held.take());
        assertTrue(view.awaitRest(View3dPaneTest.WAIT_MILLIS));
        SwingUtilities.invokeAndWait(() -> {
          assertFalse(scene.review.isBuilding());
          clicks.assertIgnored(view);
          view.updating(false);
        });

        View3dPaneTest.awaitCurrentSceneFrame(view);
        SwingUtilities.invokeAndWait(() -> {
          clickCenter(view);
          assertEquals(List.of("review at 4", "design"), clicks.events);
        });
        checkCameraAndCut(view, clicks);
      } finally {
        SwingUtilities.invokeAndWait(view::close);
      }
    }
  }

  private static void checkCameraAndCut(View3dPane view, Clicks clicks) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      view.updating(true);
      view.moveTo(new Camera(9.5, 4.5, 4.5, CAMERA.yaw(), CAMERA.pitch(), CAMERA.distance()));
      clicks.assertIgnored(view);
      view.updating(false);
    });
    View3dPaneTest.awaitCurrentSceneFrame(view);
    SwingUtilities.invokeAndWait(() -> {
      clickCenter(view);
      assertEquals(List.of("review at 4", "design", "review at 9"), clicks.events);
      view.updating(true);
      view.setSize(620, 460);
      View3dPaneTest.layoutAfresh(view);
      clicks.assertIgnored(view);
      view.updating(false);
    });
    View3dPaneTest.awaitCurrentSceneFrame(view);
    SwingUtilities.invokeAndWait(() -> {
      view.updating(true);
      view.cutAbove(3);
      clicks.assertIgnored(view);
      view.updating(false);
    });
    View3dPaneTest.awaitCurrentSceneFrame(view);
    SwingUtilities.invokeAndWait(() -> {
      clickCenter(view);
      clicks.annotating = true;
      clickCenter(view);
      assertEquals(
          List.of("review at 4", "design", "review at 9", "design", "annotation"), clicks.events);
    });
  }

  private static FindingLayer.Marker finding(int x) {
    return new FindingLayer.Marker(7, "error", List.of(new FindingLayer.Cell(x, 4, 4)));
  }

  private static ReviewLayer.Box reviewBox(int x) {
    return new ReviewLayer.Box("deck", 0, ReviewLayer.Kind.ADDED, x, 4, 4, 1, 1);
  }

  private static Ray down(int x) {
    return new Ray(new double[] {x + 0.5, 10, 4.5}, new double[] {0, -1, 0});
  }

  private static final class Clicks {
    final List<String> events = new ArrayList<>();
    boolean annotating;
    int unavailable;

    void listen(View3dPane view, ReviewLayer review) {
      view.onAnnotationLocationClick(
          () -> annotating,
          ray -> {
            if (ray.isPresent()) events.add("annotation");
            else unavailable++;
          });
      view.onPickClaim(
          ray ->
              review
                  .pick(ray, view.cutRegion())
                  .map(box -> events.add("review at " + box.x()))
                  .orElse(false),
          review::isBuilding);
      view.onScenePick((ray, keep) -> events.add("design"));
    }

    void assertIgnored(View3dPane view) {
      var before = List.copyOf(events);
      int previousUnavailable = unavailable;
      clickCenter(view);
      annotating = true;
      clickCenter(view);
      annotating = false;
      assertEquals(before, events, "neither selection nor an armed annotation gets the click");
      assertEquals(previousUnavailable + 1, unavailable, "the annotation can offer coordinates");
    }
  }

  private static final class HeldPublications implements Executor {
    private final LinkedBlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();

    @Override
    public void execute(Runnable publication) {
      queue.add(publication);
    }

    Runnable take() throws InterruptedException {
      var next = queue.poll(5, TimeUnit.SECONDS);
      assertNotNull(next, "the CPU mesh build reached publication");
      return next;
    }
  }

  private static final class HeldReviewScene implements SceneSource, AutoCloseable {
    private final SceneSource base = new TestScene();
    private final HeldPublications held = new HeldPublications();
    private Runnable changed = () -> {};
    private final ReviewLayer review = new ReviewLayer(() -> changed.run(), held);

    @Override
    public TextureAtlas atlas() {
      return base.atlas();
    }

    @Override
    public List<TileMesh> meshes() {
      return base.meshes();
    }

    @Override
    public List<TileMesh> planMeshes() {
      return review.meshes();
    }

    @Override
    public void onChange(Runnable listener) {
      changed = listener;
    }

    @Override
    public void close() {
      review.close();
    }
  }

  private static View3dPane open(SceneSource scene) throws Exception {
    var pane = new AtomicReference<View3dPane>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new View3dPane(scene, ignored -> {}, CAMERA);
      view.setSize(520, 460);
      View3dPaneTest.layoutAfresh(view);
      pane.set(view);
    });
    return pane.get();
  }

  private static void clickCenter(View3dPane view) {
    view.click(view.getWidth() / 2, view.getHeight() / 2);
  }

  private static int centerPixel(View3dPane view) throws Exception {
    var image = View3dPaneTest.paint(view);
    return image.getRGB(image.getWidth() / 2, image.getHeight() / 2);
  }
}
