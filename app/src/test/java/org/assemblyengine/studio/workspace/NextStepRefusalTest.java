package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.assemblyengine.studio.workspace.command.PlanEvidence;
import org.junit.jupiter.api.Test;

class NextStepRefusalTest {
  private static final String NEWEST = "p-6078b9ce6df0ac89";

  /// Apply from the menu once said "This plan records findings that prevent Apply." with no plan
  /// open, so nothing on screen said which plan. It names the plan and where to see its findings.
  @Test
  void withNoPlanOpenTheRefusalNamesTheNewestPlan() {
    assertEquals(
        "No plan is open. Apply uses the newest saved plan, p-6078b9ce. This plan records findings"
            + " that prevent Apply. Show the current plan to see them.",
        NextStep.newestPlanRefusal(PlanEvidence.FINDINGS, null, NEWEST, false));
  }

  @Test
  void withAnotherPlanOpenItStillSaysWhichPlanApplyUses() {
    assertEquals(
        "Apply uses the newest saved plan, p-6078b9ce. The saved plan is not valid.",
        NextStep.newestPlanRefusal("The saved plan is not valid.", null, NEWEST, true));
  }

  @Test
  void aReasonForEveryPlanIsLeftAsItIs() {
    var engine = "Choose an engine first.";
    assertEquals(engine, NextStep.newestPlanRefusal(engine, engine, NEWEST, false));
    assertEquals(
        "Create a plan first.",
        NextStep.newestPlanRefusal("Create a plan first.", null, null, false));
    assertNull(NextStep.newestPlanRefusal(null, null, NEWEST, false));
  }
}
