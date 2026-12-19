package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ViewPoseTest {
  private static final Camera HOME = new Camera(5, 70.5, 3, 0.6, 0.8, 14);

  @Test
  void aCutStartsFromTheCameraHeightAndReportsChanges() {
    var pose = new ViewPose(HOME);
    assertFalse(pose.isCut());
    assertEquals(CutRegion.above(72), pose.cutSteppedBy(2));
    assertTrue(pose.cutRegion(CutRegion.above(72)));
    assertFalse(pose.cutRegion(CutRegion.above(72)));
    assertEquals("72", pose.lastCutHeight());
    assertEquals(CutRegion.above(70), pose.cutSteppedBy(-2));
    assertTrue(pose.cutRegion(null));
    assertEquals("72", pose.lastCutHeight(), "the prompt offers the last height again");
  }

  @Test
  void aMoveProposesACameraWithoutPlacingIt() {
    var pose = new ViewPose(HOME);
    var next = pose.pannedBySteps(1, 0);
    assertEquals(HOME, pose.camera());
    pose.place(next);
    assertEquals(next, pose.camera());
  }

  @Test
  void goingToTwoNumbersKeepsTheHeightAndNeverLandsInsideTheTerrain() {
    var pose = new ViewPose(new Camera(0, 70, 0, 0, Math.toRadians(5), 3));
    var next = pose.lookingAt(Coordinates.parse("12, -20"));
    assertEquals(70, next.y());
    assertEquals(24, next.distance());
    assertEquals(Math.toRadians(30), next.pitch(), 1e-9);
  }

  @Test
  void walkingKeepsTheOrbitCameraAndLeavingGivesItBack() {
    var pose = new ViewPose(HOME);
    assertEquals(NavigationStyle.ORBIT, pose.style());
    assertEquals(null, pose.leaveWalk());
    pose.beginWalk();
    pose.place(Camera.walking(1, 70, 1, 0, 0));
    pose.beginWalk();
    assertTrue(pose.walking());
    assertEquals(NavigationStyle.WALK, pose.style());
    assertEquals(1, pose.walkingEye()[0], 1e-9);
    assertEquals(HOME, pose.leaveWalk());
    assertFalse(pose.walking());
    assertEquals(null, pose.walkingEye());
  }

  @Test
  void aSectionWhileWalkingCutsWhatLiesBetweenTheWalkerAndThePointLookedAt() {
    var pose = new ViewPose(HOME);
    var orbitSection = pose.sectionSeenFromHere();
    assertTrue(orbitSection.activeAt() > 0, "the orbit camera looks at x 5, z 3");

    pose.beginWalk();
    pose.place(Camera.walking(-30, 70, -20, 0, 0));
    var section = pose.sectionSeenFromHere();

    assertTrue(section.activeAt() < -10, "the plane is at the walker, not the orbit view");
    // The walker looks along +z, so the eye is on the -z side of the point looked at.
    assertEquals(CutRegion.Face.MAX_Z, section.active());
    double[] eye = pose.camera().eye();
    double targetZ = pose.camera().z();
    assertTrue(targetZ > eye[2], "the point looked at is ahead of the walker");
    assertEquals((int) Math.floor(targetZ) - 1, section.activeAt());
    // A cell in front of the walker, between the eye and the point looked at, is cut.
    assertTrue(section.hidesCell(-30, 70, (long) Math.floor(eye[2]) + 1), "a cell ahead is cut");
    assertTrue(section.hidesCell(-30, 70, (long) Math.floor(eye[2]) - 1), "a cell behind is cut");
    assertFalse(section.hidesCell(-30, 70, (long) Math.floor(targetZ) + 1), "the target stays");
  }

  @Test
  void aSectionNeverGivesTheHeightPromptACoordinate() {
    var pose = new ViewPose(HOME);
    pose.cutRegion(CutRegion.above(72));
    pose.cutRegion(pose.sectionSeenFromHere());
    assertEquals("72", pose.lastCutHeight(), "an x or z plane is no height");
  }

  @Test
  void seeThroughReportsChanges() {
    var pose = new ViewPose(HOME);
    assertTrue(pose.seeThrough(true));
    assertFalse(pose.seeThrough(true));
  }
}
