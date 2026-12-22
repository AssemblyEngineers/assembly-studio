package org.assemblyengine.studio.workspace.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.PlanDesignMatch;
import org.assemblyengine.studio.workspace.command.PlanOutOfDate;
import org.junit.jupiter.api.Test;

class PlanFreshnessTest {
  private static final Instant FIRST = Instant.parse("2026-01-10T00:00:00Z");
  private static final Instant LATER = FIRST.plusSeconds(3600);
  private static final String BEFORE = "a".repeat(64);
  private static final String AFTER = "b".repeat(64);
  private static final String MODEL = "c".repeat(64);
  private static final String NEWEST = "p-0000000000000002";
  private static final String SELECTED = "p-0000000000000001";

  private static PlanFreshness plans(CommandFlow.Inputs used) {
    var before = CommandTestHooks.stored(BEFORE, "manifest", FIRST);
    var after = CommandTestHooks.stored(AFTER, "manifest", LATER);
    var facts =
        new CommandFlow.Facts(
            List.of(before, after),
            true,
            NEWEST,
            false,
            new CommandFlow.Inputs(AFTER, null),
            Map.of(NEWEST, PlanDesignMatch.CONFIRMED, SELECTED, PlanDesignMatch.SAME_MODEL));
    var older = new SiteArtifacts.Plan(SELECTED, FIRST, false, true, BEFORE, null, null, MODEL);
    var latest = new SiteArtifacts.Plan(NEWEST, LATER, false, true, AFTER, null, null, MODEL);
    return new PlanFreshness(
        facts, new SiteArtifacts.Snapshot(List.of(latest, older), List.of()), null, used);
  }

  @Test
  void anOlderSelectionKeepsItsOwnSnapshotAndExplanation() {
    var site = plans(new CommandFlow.Inputs(AFTER, null));
    assertNull(site.compare(NEWEST, false));
    var older = site.compare(SELECTED, false);
    assertEquals("Older world snapshot", older.brief());
    assertTrue(older.inputs());
    assertFalse(older.design());
    assertTrue(older.sentence().contains("older world snapshot"));

    var edited = site.compare(SELECTED, true);
    assertTrue(edited.inputs());
    assertTrue(edited.design());
    assertEquals("Unsaved design · Older world snapshot", edited.brief());
    assertTrue(edited.sentence().contains("older world snapshot"));
    assertEquals(PlanOutOfDate.UNSAVED, site.compare(NEWEST, true));
  }

  @Test
  void unknownInputsAloneDoNotMakeEitherPlanStale() {
    var site = plans(CommandFlow.Inputs.UNKNOWN);
    assertNull(site.compare(NEWEST, false));
    assertNull(site.compare(SELECTED, false));
    assertNull(site.compare(null, true));
  }
}
