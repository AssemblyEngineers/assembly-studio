package org.assemblyengine.studio.workspace.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.LayeredScene;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Phase;
import org.junit.jupiter.api.Test;

class SceneMarksTest {
  private static final Path SITE = Path.of("..", "demo", "sites", "neotrains-east");
  private static final String PLAN = "p-6078b9ce6df0ac89";
  private static final String OTHER = "p-b2c9f0a440a1e064";
  private static final String BUILT = "a".repeat(64);
  private static final String EARLIER = "b".repeat(64);

  private interface Use {
    void of(SceneMarks marks, LayeredScene scene);
  }

  private static void withPlanShown(Use use) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var scene = new LayeredScene(new SwitchingScene(null));
      var pane = new View3dPane(scene, ignored -> {});
      var marks = new SceneMarks(pane, scene);
      try {
        marks.showPlan(SITE, PLAN, null);
        use.of(marks, scene);
      } finally {
        marks.close();
        pane.close();
        scene.close();
      }
    });
  }

  private static OperationFollowThrough.State check(boolean apply, Phase phase) {
    return check(apply, phase, PLAN);
  }

  private static OperationFollowThrough.State check(boolean apply, Phase phase, String plan) {
    var operation =
        new OperationFollowThrough.Operation(
            apply, "test", List.of(), List.of(), Path.of("ae"), SITE, plan, null, null, List.of());
    return new OperationFollowThrough.State(
        operation, phase, "sha256:" + BUILT, List.of(), List.of(), "", Optional.empty());
  }

  @Test
  void aVerifiedBuildLeavesTheComparisonOnceItsWorldIsDrawn() throws Exception {
    withPlanShown((marks, scene) -> {
      var putAway = new ArrayList<String>();
      marks.onPutAway(putAway::add);

      marks.buildChecked(check(true, Phase.MATCH));
      assertTrue(scene.plan().isVisible(), "the checked world is not drawn yet");
      marks.worldDrawn(EARLIER);
      assertTrue(scene.plan().isVisible(), "the scene still draws the world of before");
      marks.worldDrawn(BUILT);
      assertFalse(scene.plan().isVisible());
      assertTrue(marks.planRemembered(), "the view to remember keeps the layer on");
      assertEquals(List.of(PLAN), putAway);

      marks.showPlan(SITE, PLAN, null);
      assertFalse(scene.plan().isVisible(), "the built plan read again stays put away");

      marks.togglePlan();
      assertTrue(scene.plan().isVisible());
      assertEquals(Arrays.asList(PLAN, null), putAway);
      marks.buildChecked(check(true, Phase.MATCH));
      marks.worldDrawn(BUILT);
      assertTrue(scene.plan().isVisible(), "a second check leaves a reopened comparison");
    });
  }

  @Test
  void anotherPlanHasItsComparisonAfterABuild() throws Exception {
    withPlanShown((marks, scene) -> {
      marks.buildChecked(check(true, Phase.MATCH));
      marks.worldDrawn(BUILT);
      marks.clearPlan();
      assertFalse(scene.plan().isVisible(), "leaving the built plan does not bring it back");

      marks.showPlan(SITE, OTHER, null);
      assertTrue(scene.plan().isVisible());
    });
  }

  @Test
  void aRollBackBringsBackWhatItsBuildSwitchedOff() throws Exception {
    withPlanShown((marks, scene) -> {
      var putAway = new ArrayList<String>();
      marks.onPutAway(putAway::add);
      marks.buildChecked(check(true, Phase.MATCH));
      marks.worldDrawn(BUILT);

      marks.buildChecked(check(false, Phase.ROLLED_BACK, OTHER));
      assertFalse(scene.plan().isVisible(), "another plan's roll back changes nothing here");
      marks.buildChecked(check(false, Phase.ROLLED_BACK));
      assertTrue(scene.plan().isVisible());
      assertEquals(Arrays.asList(PLAN, null), putAway);
      marks.showPlan(SITE, PLAN, null);
      assertTrue(scene.plan().isVisible(), "the rolled back plan opens with its comparison");

      marks.buildChecked(check(true, Phase.MATCH));
      marks.worldDrawn(BUILT);
      assertFalse(scene.plan().isVisible(), "the same build made again is left again");
    });
  }

  @Test
  void aRollBackLeavesALayerAPersonSwitchedOff() throws Exception {
    withPlanShown((marks, scene) -> {
      marks.buildChecked(check(true, Phase.MATCH));
      marks.worldDrawn(BUILT);
      marks.togglePlan();
      marks.togglePlan();

      marks.buildChecked(check(false, Phase.ROLLED_BACK));

      assertFalse(scene.plan().isVisible());
    });
  }

  @Test
  void switchingOnAComparisonWhosePlanWasLetGoAsksForThePlan() throws Exception {
    withPlanShown((marks, scene) -> {
      var wanted = new ArrayList<String>();
      marks.onPlanWanted(wanted::add);
      marks.togglePlan();
      marks.clearPlan();
      marks.togglePlan();
      assertEquals(List.of(), wanted, "a person's own switch only switches");

      marks.showPlan(SITE, PLAN, null);
      marks.buildChecked(check(true, Phase.MATCH));
      marks.worldDrawn(BUILT);
      marks.togglePlan();
      assertEquals(List.of(), wanted, "the layer still holds the plan");

      marks.buildChecked(check(false, Phase.ROLLED_BACK));
      marks.buildChecked(check(true, Phase.MATCH));
      marks.worldDrawn(BUILT);
      marks.clearPlan();
      marks.togglePlan();
      assertEquals(List.of(PLAN), wanted);
      assertTrue(scene.plan().isVisible());
    });
  }

  @Test
  void aBuildThatIsNotVerifiedKeepsTheComparison() throws Exception {
    withPlanShown((marks, scene) -> {
      for (var phase : Phase.values()) {
        if (phase == Phase.MATCH) continue;
        marks.buildChecked(check(true, phase));
        marks.worldDrawn(BUILT);
        assertTrue(scene.plan().isVisible(), phase.name());
      }
      marks.buildChecked(check(false, Phase.MATCH));
      marks.worldDrawn(BUILT);
      assertTrue(scene.plan().isVisible(), "a checked roll back is not a build");

      // A check run again that has yet to finish withdraws the answer of the one before it.
      marks.buildChecked(check(true, Phase.MATCH));
      marks.buildChecked(check(true, Phase.VERIFYING));
      marks.worldDrawn(BUILT);
      assertTrue(scene.plan().isVisible());
    });
  }

  @Test
  void closingTakesTheOpenComparisonAndNoOtherOffTheView() throws Exception {
    withPlanShown((marks, scene) -> {
      var putAway = new ArrayList<String>();
      marks.onPutAway(putAway::add);

      marks.closeComparison();
      assertFalse(scene.plan().isVisible());
      assertTrue(marks.planRemembered(), "the view to remember keeps the layer on");
      assertEquals(List.of(PLAN), putAway);
      marks.showPlan(SITE, OTHER, null);
      assertTrue(scene.plan().isVisible(), "the next plan opened is drawn");
      assertEquals(Arrays.asList(PLAN, null), putAway);

      marks.togglePlan();
      assertNotNull(marks.closeComparisonUnavailable());
      marks.closeComparison();
      marks.showPlan(SITE, PLAN, null);
      assertFalse(scene.plan().isVisible(), "a layer a person switched off stays off");
    });
  }

  @Test
  void aClickedMarkerSaysWhereItIsAndHowManyCellsItsFindingLeftOut() {
    assertEquals("Finding at X 1, Y 65, Z -40.", SceneMarks.describe(finding(0)));
    assertEquals(
        "Finding at X 1, Y 65, Z -40. 24 more cells are not listed.",
        SceneMarks.describe(finding(24)));
  }

  private static Findings.Finding finding(long omitted) {
    var finding =
        EngineFinding.parse(
            Map.of(
                "code",
                "AE6019",
                "cause",
                "changed",
                "message",
                "Left.",
                "cells",
                List.of(List.of(1L, 65L, -40L)),
                "cells_omitted",
                omitted));
    return Findings.fromEngine(List.of(finding)).getFirst();
  }
}
