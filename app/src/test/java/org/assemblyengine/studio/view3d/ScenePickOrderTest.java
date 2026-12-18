package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.serve.DesignCellsFile.Role;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Who gets a completed click on the 3D view, in order: an armed annotation, then a marker claim,
/// then a declaration outline unless a drawn element is under the ray, then the live design.
class ScenePickOrderTest {
  // Looks down at the declared platform, cells 4 to 10 on x and z, so the center ray crosses it.
  private static final Camera CAMERA = new Camera(7.5, -59, 7.5, 0.4, 0.9, 30);

  @TempDir Path temp;

  @Test
  void aCompletedClickGoesToTheFirstPickInOrder() throws Exception {
    var events = new ArrayList<String>();
    var annotationRays = new ArrayList<Optional<Ray>>();
    var armed = new AtomicBoolean();
    var claims = new AtomicBoolean();
    var building = new AtomicBoolean();
    var drawn = new AtomicBoolean();
    var view = open();
    try {
      SwingUtilities.invokeAndWait(() -> {
        view.onAnnotationLocationClick(armed::get, annotationRays::add);
        view.onPickClaim(
            ray -> {
              if (!claims.get()) return false;
              events.add("claim");
              return true;
            },
            building::get);
        view.onDeclarationPick(
            pick -> events.add("declaration " + pick.name() + " " + pick.line()));
        view.onScenePick((ray, near) -> events.add("design"));
        view.elementPickSource(
            () -> List.of("platform"),
            ray ->
                drawn.get()
                    ? Optional.of(
                        new DesignLayer.Picked(
                            7, -60, 7, List.of("platform"), Role.WRITE, false, false))
                    : Optional.empty());
      });
      View3dPaneTest.awaitCurrentSceneFrame(view);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(view.canPickSceneCells(), "the frame on screen answers picks");
        assertTrue(view.hasSceneDeclarationsToPick(), "the platform's outline can be picked");

        // An armed annotation beats a marker claim.
        armed.set(true);
        claims.set(true);
        clickCenter(view);
        assertEquals(1, annotationRays.size());
        assertTrue(annotationRays.getFirst().isPresent());
        assertEquals(List.of(), events);

        // A claim beats a declaration outline.
        armed.set(false);
        clickCenter(view);
        assertEquals(List.of("claim"), events);

        // With no claim, the outline under the ray is chosen.
        claims.set(false);
        events.clear();
        clickCenter(view);
        assertEquals(List.of("declaration platform 3"), events);

        // A drawn element under the ray takes the click from the outline.
        drawn.set(true);
        events.clear();
        clickCenter(view);
        assertEquals(List.of("design"), events);

        // A claim still building holds back mesh-backed picks, but not the annotation's
        // coordinate fallback.
        building.set(true);
        claims.set(true);
        events.clear();
        clickCenter(view);
        assertEquals(List.of(), events);
        armed.set(true);
        clickCenter(view);
        assertEquals(2, annotationRays.size());
        assertEquals(Optional.empty(), annotationRays.getLast());
        assertEquals(List.of(), events);
      });
    } finally {
      SwingUtilities.invokeAndWait(view::close);
    }
  }

  @Test
  void aClickDuringAComparisonReachesNoPick() throws Exception {
    var events = new ArrayList<String>();
    var annotationRays = new ArrayList<Optional<Ray>>();
    var view = open();
    try {
      SwingUtilities.invokeAndWait(() -> listen(view, events, annotationRays));
      View3dPaneTest.awaitCurrentSceneFrame(view);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(view.hasSceneDeclarationsToPick(), "the platform's outline can be picked");
        view.compareReview(review(), List.of(), ReviewMarks.NONE, null, false);
        assertFalse(view.canPickSceneCells(), "the comparison covers the scene");
        assertFalse(view.hasSceneDeclarationsToPick(), "the comparison covers the outlines");

        // The two views of the review are the whole preview, so even an armed annotation waits.
        clickCenter(view);
        assertEquals(List.of(), annotationRays);
        assertEquals(List.of(), events);

        view.compareReview(null, List.of(), ReviewMarks.NONE, null, false);
        clickCenter(view);
        assertEquals(1, annotationRays.size(), "the annotation takes clicks again");
      });
    } finally {
      SwingUtilities.invokeAndWait(view::close);
    }
  }

  @Test
  void aClickWhileTheSiteOpensPicksOutlinesButNoCells() throws Exception {
    var events = new ArrayList<String>();
    var annotationRays = new ArrayList<Optional<Ray>>();
    var view = open();
    try {
      SwingUtilities.invokeAndWait(() -> {
        listen(view, events, annotationRays);
        // No frame has been drawn: the renderer has not started, so the opening stays.
        view.siteOpening("Site", false, 0, 4);
        assertFalse(view.canPickSceneCells(), "no frame answers a pick while the site opens");
        assertTrue(view.hasSceneDeclarationsToPick(), "the placed outlines can be picked");

        // The annotation gets coordinates without a cell.
        clickCenter(view);
        assertEquals(List.of(Optional.<Ray>empty()), annotationRays);
        assertEquals(List.of(), events);

        // Without the annotation, the outline is picked and no claim or cell is offered.
        view.onAnnotationLocationClick(() -> false, annotationRays::add);
        clickCenter(view);
        assertEquals(List.of("declaration platform 3"), events);
        assertEquals(1, annotationRays.size());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::close);
    }
  }

  // Every pick armed: an annotation, a claim that would take any ray, the declaration outlines,
  // the live design, and a drawn element under every ray.
  private static void listen(
      View3dPane view, List<String> events, List<Optional<Ray>> annotationRays) {
    view.onAnnotationLocationClick(() -> true, annotationRays::add);
    view.onPickClaim(
        ray -> {
          events.add("claim");
          return true;
        },
        () -> false);
    view.onDeclarationPick(pick -> events.add("declaration " + pick.name() + " " + pick.line()));
    view.onScenePick((ray, near) -> events.add("design"));
    view.elementPickSource(
        () -> List.of("platform"),
        ray ->
            Optional.of(
                new DesignLayer.Picked(7, -60, 7, List.of("platform"), Role.WRITE, false, false)));
  }

  private static Review review() {
    return new Review(
        1,
        Instant.EPOCH,
        List.of(),
        Optional.empty(),
        "",
        Optional.empty(),
        Optional.empty(),
        List.of());
  }

  private View3dPane open() throws Exception {
    var members = new CompletableFuture<Object>();
    var pane = new AtomicReference<View3dPane>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new View3dPane(new TestScene(), ignored -> {}, CAMERA);
      view.setSize(520, 460);
      View3dPaneTest.layoutAfresh(view);
      view.refreshDesign(View3dPaneTest.declaring(members), temp, List.of(Path.of("design.ae")));
      pane.set(view);
    });
    members.complete(View3dPaneTest.membersReply());
    SwingUtilities.invokeAndWait(() -> {});
    SwingUtilities.invokeAndWait(() -> assertNotNull(pane.get().outlinesExtent()));
    return pane.get();
  }

  private static void clickCenter(View3dPane view) {
    view.click(view.getWidth() / 2, view.getHeight() / 2);
  }
}
