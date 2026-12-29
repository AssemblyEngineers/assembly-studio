package org.assemblyengine.studio.workspace.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.workspace.command.CommandFlow.Activity;
import org.assemblyengine.studio.workspace.command.CommandFlow.Design;
import org.junit.jupiter.api.Test;

public class CommandFlowTest {
  private static final Instant TIME = Instant.parse("2026-11-17T10:00:00Z");
  public static final StoredInputs.Stored SNAPSHOT =
      new StoredInputs.Stored("a".repeat(64), "manifest", TIME);

  private static CommandFlow.Facts saved(String plan, boolean applied, PlanDesignMatch match) {
    return new CommandFlow.Facts(
        List.of(SNAPSHOT),
        true,
        plan,
        applied,
        CommandFlow.Inputs.UNKNOWN,
        plan == null ? Map.of() : Map.of(plan, match));
  }

  private static List<String> next(CommandFlow.Facts facts, Design design) {
    return new CommandFlow(facts, CommandFlow.Inputs.UNKNOWN, Activity.READY, design).next();
  }

  @Test
  void theNewestPlanIsBuiltOnlyInTheWorldThatWasCheckedForIt() {
    var made = new CommandFlow.Inputs("before", "registry");
    var used = new CommandFlow.Inputs("after", "registry");
    var facts = built(true, PlanDesignMatch.CONFIRMED, made);

    assertTrue(facts.builtSince(used));
    assertFalse(facts.builtSince(new CommandFlow.Inputs("another", "registry")));
    assertFalse(facts.builtSince(new CommandFlow.Inputs("after", "another")));
    assertFalse(built(false, PlanDesignMatch.CONFIRMED, made).builtSince(used));
    assertFalse(built(true, PlanDesignMatch.CHANGED, made).builtSince(used));
    assertFalse(built(true, PlanDesignMatch.DATES, made).builtSince(used));
    assertFalse(built(true, PlanDesignMatch.UNCONFIRMED, made).builtSince(used));
    // Newer word of another plan leaves nothing known about this one.
    var other = new SiteArtifacts.Plan("next", TIME, false, true);
    assertFalse(facts.preferring(other, made).builtSince(used));
  }

  private static CommandFlow.Facts built(
      boolean applied, PlanDesignMatch match, CommandFlow.Inputs made) {
    return new CommandFlow.Facts(
        List.of(SNAPSHOT), true, "current", applied, made, Map.of("current", match), "after");
  }

  @Test
  void noSnapshotOffersFetch() {
    assertEquals(List.of(CommandFlow.FETCH), next(CommandFlow.Facts.EMPTY, Design.SAVED));
  }

  @Test
  void anErrorSuppressesActions() {
    var blocked =
        new CommandFlow(
            saved(null, false, PlanDesignMatch.UNKNOWN),
            CommandFlow.Inputs.UNKNOWN,
            Activity.DESIGN_ERRORS,
            Design.EDITED);
    assertTrue(blocked.next().isEmpty());
    assertTrue(blocked.planWaitsForCorrections());
    assertFalse(
        new CommandFlow(
                CommandFlow.Facts.EMPTY,
                CommandFlow.Inputs.UNKNOWN,
                Activity.DESIGN_ERRORS,
                Design.EDITED)
            .planWaitsForCorrections());
  }

  @Test
  void noPlanOrChangedDesignOffersCreate() {
    assertEquals(
        List.of(CommandFlow.PLAN), next(saved(null, false, PlanDesignMatch.UNKNOWN), Design.SAVED));
    assertEquals(
        List.of(CommandFlow.PLAN),
        next(saved("current", false, PlanDesignMatch.CONFIRMED), Design.EDITED));
    assertEquals(
        List.of(CommandFlow.PLAN),
        next(saved("older", true, PlanDesignMatch.CHANGED), Design.SAVED));
    assertEquals(
        List.of(CommandFlow.PLAN),
        next(saved("unchecked", false, PlanDesignMatch.UNCONFIRMED), Design.SAVED));
  }

  @Test
  void matchingPlanOffersRenderThenApply() {
    assertEquals(
        List.of(CommandFlow.RENDER, CommandFlow.APPLY),
        next(saved("current", false, PlanDesignMatch.CONFIRMED), Design.SAVED));
    assertEquals(
        List.of(CommandFlow.RENDER, CommandFlow.APPLY),
        next(saved("current", false, PlanDesignMatch.DATES), Design.SAVED));
  }

  @Test
  void appliedPlanOnlyOffersRender() {
    assertEquals(
        List.of(CommandFlow.RENDER),
        next(saved("current", true, PlanDesignMatch.CONFIRMED), Design.SAVED));
  }

  @Test
  void turnProposalAndOpeningEachSuppressActions() {
    var plan = saved("current", false, PlanDesignMatch.CONFIRMED);
    for (var activity :
        List.of(Activity.AGENT_TURN, Activity.REVIEW, Activity.OPENING, Activity.PENDING_SOLVE)) {
      var flow = new CommandFlow(plan, CommandFlow.Inputs.UNKNOWN, activity, Design.SAVED);
      assertTrue(flow.next().isEmpty(), activity::name);
      assertFalse(flow.planWaitsForCorrections(), activity::name);
    }
  }

  @Test
  void aSiteWithNoElementIsLedToANewDesignFile() {
    var facts = saved(null, false, PlanDesignMatch.UNKNOWN);
    var choices = List.of(CommandFlow.NEW_DESIGN, CommandFlow.EXAMPLE_DESIGN);
    assertEquals(choices, next(facts, Design.EMPTY));
    assertEquals(choices, next(CommandFlow.Facts.EMPTY, Design.EMPTY));
    assertEquals(List.of(CommandFlow.PLAN), next(facts, Design.SAVED));
  }
}
