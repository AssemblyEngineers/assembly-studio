package org.assemblyengine.studio.workspace.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.assemblyengine.studio.artifacts.PlanCells;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.settings.SiteState;
import org.junit.jupiter.api.Test;

class PlanConfirmationsTest {
  private static final String FIRST = "p-0000000000000001";
  private static final String SECOND = "p-0000000000000002";
  private static final String VERSION = "sha256:" + "a".repeat(64);

  @Test
  void legacyStageLearningNeedsTheExactGenerationAndPreservesTheTime() {
    var old = confirmation(FIRST, 1);
    var plans = new PlanConfirmations(old);
    plans.learnOrigin(old, inspected(SECOND, VERSION));
    plans.learnOrigin(old, inspected(FIRST, "sha256:" + "e".repeat(64)));
    assertNull(plans.active().stageChoice());
    plans.learnOrigin(old, inspected(FIRST, VERSION));
    assertEquals(old.withStage(new SiteState.StageChoice(0), List.of()), plans.active());
  }

  @Test
  void aModernRunWithoutVerifiedStagingCannotLearnItLater() {
    var observed = confirmation(FIRST, 1).withStage(SiteState.StageChoice.UNKNOWN, List.of());
    var plans = new PlanConfirmations(observed);
    plans.learnOrigin(observed, inspected(FIRST, VERSION));
    assertEquals(observed, plans.active());
  }

  @Test
  void replayingAlreadyObservedRunsKeepsTheChosenStage() {
    var first = confirmation(FIRST, 10).withStage(new SiteState.StageChoice(5), List.of());
    var second = confirmation(SECOND, 20).withStage(new SiteState.StageChoice(8), List.of());
    var plans = new PlanConfirmations(null);
    plans.finished(1, first);
    plans.finished(2, second);
    assertFalse(plans.choose(confirmation(FIRST, 15)));
    assertTrue(plans.choose(first));
    var reopened = new PlanConfirmations(plans.active());
    reopened.finished(1, first);
    reopened.finished(2, second);
    assertEquals(plans.active(), reopened.active());
    var again = confirmation(SECOND, 30).withStage(new SiteState.StageChoice(8), List.of());
    reopened.finished(3, again);
    assertEquals(again.retaining(first), reopened.active());
  }

  private static SiteState.Planned confirmation(String id, long at) {
    return new SiteState.Planned(id, "b".repeat(64), at, "c".repeat(64), "d".repeat(64), VERSION);
  }

  private static PlanInspection.Result inspected(String id, String version) {
    return new PlanInspection.Result(
        PlanInspection.Status.UNVERIFIED,
        "",
        new PlanInspection.Manifest(
            id, false, 0, new PlanInspection.Provenance(null, null, null), List.of()),
        new PlanCells.Result(PlanCells.Status.AVAILABLE, "", List.of()),
        version);
  }
}
