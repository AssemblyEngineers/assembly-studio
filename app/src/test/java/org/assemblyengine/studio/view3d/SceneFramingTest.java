package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.studio.view3d.SliceSource.Extent;
import org.junit.jupiter.api.Test;

class SceneFramingTest {
  private static final Extent DESIGN = new Extent(110, 60, 248, 128, 75, 264);
  private static final Camera WORLD = new Camera(700, 43, 800, 2.5, 0.5, 1200);
  private static final double GROUND = 43.75;

  private final List<Camera> placements = new ArrayList<>();
  private Camera pose = Camera.initial();
  private final SceneFraming framing =
      new SceneFraming(
          pose,
          false,
          next -> {
            pose = next;
            placements.add(next);
          },
          () -> {});

  @Test
  void worldBeforeOutlinesNeverShowsTheRoughSuggestion() {
    assertTrue(framing.worldArrived(WORLD, GROUND, true, null, null, scene()));
    framing.layout(() -> null, scene(), true);
    assertTrue(framing.waitingForOutlines());
    assertEquals(List.of(), placements);

    framing.outlinesPublished(DESIGN, null, true, scene());
    assertFalse(framing.waitingForOutlines());
    assertEquals(List.of(pose), placements);
    assertGroundAwareDesignFrame();
  }

  @Test
  void outlinesBeforeWorldFitTheirOwnHeightThenIncludeTheGround() {
    framing.outlinesPublished(DESIGN, null, true, scene());
    var first = pose;
    assertEquals(68, first.y());
    assertFalse(framing.worldArrived(WORLD, GROUND, true, null, DESIGN, scene()));
    assertEquals(List.of(first, pose), placements);
    assertGroundAwareDesignFrame();
  }

  private void assertGroundAwareDesignFrame() {
    assertEquals(119.5, pose.x());
    assertEquals(59.5, pose.y());
    assertEquals(256.5, pose.z());
    assertEquals(Camera.initial().yaw(), pose.yaw());
    assertEquals(pose, framing.reset());
  }

  @Test
  void aFrameEstablishedInTopCanBeSavedAfterTheFirstVisitTo3d() {
    framing.outlinesPublished(DESIGN, null, true, view(ViewMode.PLAN));
    var provisional = pose;
    assertTrue(framing.framed());
    assertFalse(framing.remember(ViewMode.PLAN));
    assertFalse(framing.remember(ViewMode.RENDER));

    framing.frameDesignIfPending(() -> DESIGN, scene());
    assertNotEquals(provisional, pose);
    assertTrue(framing.remember(ViewMode.ELEVATION));
    assertEquals(pose, framing.reset());
  }

  @Test
  void resetInSideKeepsTheRoughTerrainHomeProvisionalUntilItFitsIn3d() {
    var ground = new Extent(0, 43, 0, 24, 43, 18);
    framing.worldArrived(WORLD, GROUND, false, ground, null, view(ViewMode.ELEVATION));
    assertEquals(WORLD, pose);
    assertFalse(framing.readyToDraw());

    framing.builderMoved();
    assertTrue(framing.readyToDraw());
    pose = framing.reset();
    assertFalse(framing.readyToDraw());
    framing.openingInterrupted(null, view(ViewMode.ELEVATION));
    assertFalse(framing.readyToDraw());

    framing.layout(() -> null, scene(), true);
    assertTrue(framing.readyToDraw());
    assertTrue(scene().fits(ground));
    assertNotEquals(WORLD, pose);
  }

  @Test
  void theHeldSuggestionCanServeResetButItsDeadlineRespectsAMove() {
    framing.worldArrived(WORLD, GROUND, true, null, null, scene());
    framing.builderMoved();
    pose = pose.pan(0.4, 0).zoom(1.25);
    var moved = pose;
    framing.finishWaitingForOutlines(null, scene());
    assertFalse(framing.waitingForOutlines());
    assertEquals(List.of(), placements);
    assertEquals(moved, pose);
    assertTrue(framing.remember(ViewMode.PLAN));
    assertEquals(WORLD, framing.reset());
  }

  @Test
  void onlyAResetWaitingForHomeTakesALaterHomeOffer() {
    framing.offer(WORLD);
    framing.awaitingHome();
    assertEquals(WORLD, framing.reset());
    assertFalse(framing.framed());

    var fresh = WORLD.lookingAt(35, 90, 50);
    framing.offerHome(fresh, null, null, scene());
    assertEquals(List.of(WORLD, fresh), placements);
    assertTrue(framing.framed());
    framing.offerHome(WORLD, null, null, scene());
    assertEquals(fresh, pose);
    assertEquals(WORLD, framing.reset());
  }

  @Test
  void cancellingTheWaitRetiresItsDeadlineEvenWithNoScene() {
    framing.worldArrived(WORLD, GROUND, true, null, null, view(ViewMode.RENDER));
    framing.cancelWait();
    framing.finishWaitingForOutlines(null, view(ViewMode.RENDER));
    assertFalse(framing.waitingForOutlines());
    assertFalse(framing.framed());
    assertEquals(List.of(), placements);
  }

  @Test
  void worldOnlyFitStaysWithinCameraLimitsAndYieldsToDesign() {
    var world =
        new Extent(
            Integer.MIN_VALUE, 43, Integer.MIN_VALUE, Integer.MAX_VALUE, 43, Integer.MAX_VALUE);
    framing.worldArrived(WORLD, GROUND, false, world, null, scene());
    assertEquals(0, pose.x());
    assertEquals(0, pose.z());
    assertEquals(Camera.MAX_DISTANCE, pose.distance());
    assertEquals(pose, framing.reset());

    framing.outlinesPublished(DESIGN, null, true, scene());
    assertGroundAwareDesignFrame();
  }

  @Test
  void firstElementOfACheckedEmptyDesignCanReframeAnEstablishedViewOnce() {
    framing.outlinesPublished(DESIGN, null, true, scene());
    var original = pose;
    framing.outlinesPublished(null, null, false, scene());
    framing.noDesignElements(null, scene());
    var first = new Extent(900, 50, 950, 900, 50, 950);
    framing.outlinesPublished(first, null, true, scene());
    var focused = pose;
    assertNotEquals(original, focused);

    framing.outlinesPublished(DESIGN, null, true, scene());
    assertEquals(List.of(original, focused), placements);
    assertEquals(original, framing.reset(), "the element does not become the site's home");
  }

  @Test
  void aNewTerrainPlaneNeedsAnOutlinePublicationToJoinTheAutomaticFrame() {
    var original = new Extent(110, 80, 248, 128, 80, 264);
    var resolved = new Extent(110, 48, 248, 128, 48, 264);
    var unmeasured = new SceneProjection(pose, 0, 0, new Rectangle());
    framing.outlinesPublished(
        null, original, true, new SceneFraming.View(ViewMode.SCENE, unmeasured, 8));
    framing.groundedExtentChanged(() -> resolved);
    framing.layout(() -> null, scene(), true);
    assertEquals(List.of(), placements);
    assertEquals(48.5, framing.fitWithCurrentFootprints(null, resolved, scene()).y());

    framing.outlinesPublished(null, resolved, true, scene());
    assertEquals(48.5, pose.y());
  }

  private SceneFraming.View scene() {
    return view(ViewMode.SCENE);
  }

  private SceneFraming.View view(ViewMode mode) {
    var projection = new SceneProjection(pose, 600, 500, new Rectangle(40, 30, 560, 420));
    return new SceneFraming.View(mode, projection, 8);
  }
}
