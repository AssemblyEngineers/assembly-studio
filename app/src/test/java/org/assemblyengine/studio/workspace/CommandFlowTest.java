package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class CommandFlowTest {
  private static final Instant TIME = Instant.parse("2026-11-17T10:00:00Z");
  static final StoredInputs.Stored SNAPSHOT =
      new StoredInputs.Stored("a".repeat(64), "manifest", TIME);

  private static CommandFlow.Facts saved(String plan, boolean applied, Boolean confirmed) {
    return new CommandFlow.Facts(List.of(SNAPSHOT), true, plan, TIME, TIME, applied, confirmed);
  }

  private static List<String> next(CommandFlow.Facts facts, boolean dirty) {
    return CommandFlow.next(facts, dirty, false, false, false, false);
  }

  @Test
  void noSnapshotOffersFetch() {
    assertEquals(List.of(CommandFlow.FETCH), next(CommandFlow.Facts.EMPTY, false));
  }

  @Test
  void anErrorSuppressesActions() {
    assertTrue(
        CommandFlow.next(saved(null, false, null), false, true, false, false, false).isEmpty());
  }

  @Test
  void noPlanOrChangedDesignOffersCreate() {
    assertEquals(List.of(CommandFlow.PLAN), next(saved(null, false, null), false));
    assertEquals(List.of(CommandFlow.PLAN), next(saved("current", false, true), true));
    assertEquals(List.of(CommandFlow.PLAN), next(saved("older", true, false), false));
  }

  @Test
  void matchingPlanOffersRenderThenApply() {
    assertEquals(
        List.of(CommandFlow.RENDER, CommandFlow.APPLY), next(saved("current", false, true), false));
  }

  @Test
  void appliedPlanOnlyOffersRender() {
    assertEquals(List.of(CommandFlow.RENDER), next(saved("current", true, true), false));
  }

  @Test
  void turnProposalAndOpeningEachSuppressActions() {
    var plan = saved("current", false, true);
    assertTrue(CommandFlow.next(plan, false, false, true, false, false).isEmpty());
    assertTrue(CommandFlow.next(plan, false, false, false, true, false).isEmpty());
    assertTrue(CommandFlow.next(plan, false, false, false, false, true).isEmpty());
  }

  /// A06: a site with only its settings is led to write a design, never to an empty plan or render.
  @org.junit.jupiter.api.Test
  void aSiteWithNoElementIsLedToANewDesignFile() {
    var facts = new CommandFlow.Facts(List.of(SNAPSHOT), true, null, TIME, TIME, false, null);
    assertEquals(
        List.of(CommandFlow.NEW_DESIGN, CommandFlow.EXAMPLE_DESIGN),
        CommandFlow.next(
            facts, CommandFlow.Inputs.UNKNOWN, false, false, false, false, false, true));
    // Without a world snapshot the design still comes first.
    assertEquals(
        List.of(CommandFlow.NEW_DESIGN, CommandFlow.EXAMPLE_DESIGN),
        CommandFlow.next(
            CommandFlow.Facts.EMPTY,
            CommandFlow.Inputs.UNKNOWN,
            false,
            false,
            false,
            false,
            false,
            true));
    // Once an element exists the usual next step returns.
    assertEquals(
        List.of(CommandFlow.PLAN),
        CommandFlow.next(
            facts, CommandFlow.Inputs.UNKNOWN, false, false, false, false, false, false));
  }
}
