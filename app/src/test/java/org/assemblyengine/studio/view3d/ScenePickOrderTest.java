package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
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
