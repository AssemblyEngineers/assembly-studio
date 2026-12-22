package org.assemblyengine.studio.workspace.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.PlanDesignMatch;
import org.assemblyengine.studio.workspace.command.PlanOutOfDate;
import org.junit.jupiter.api.Test;

/// The render and summary share one explanation when both inputs and design changed.
class PlanOutOfDateTest {
  private static final String PLAN = "p-2946c3aafc6437e4";
  private static final String OLDER =
      "This plan was made from an older world snapshot than the site uses now.";

  @Test
  void aPlanOfAnotherDesignAndAnOlderSnapshotSaysBothTheDesignFirst() {
    var both = CommandTestHooks.outOfDate(true, "Older world snapshot", OLDER);
    assertEquals(PlanDesignMatch.CHANGED.note() + " " + OLDER, both.sentence());
    assertEquals("Design differs · Older world snapshot", both.brief());

    // One reason alone is said alone.
    var snapshot = CommandTestHooks.outOfDate(false, "Older world snapshot", OLDER);
    assertEquals(OLDER, snapshot.sentence());
    assertEquals(PlanDesignMatch.CHANGED.note(), PlanOutOfDate.DESIGN.sentence());
  }

  @Test
  void newerFilesAndUncertainDesignMatchesKeepTheirOwnLabelsAndReasons() {
    for (var match :
        List.of(PlanDesignMatch.NEWER_FILES, PlanDesignMatch.CHECKING, PlanDesignMatch.UNKNOWN)) {
      var issue = match.issue();
      var combined = PlanOutOfDate.of(issue, "Older world snapshot", OLDER);
      assertEquals(issue.brief() + " · Older world snapshot", combined.brief());
      assertEquals(match.note() + " " + OLDER, combined.sentence());
    }
    assertEquals(PlanOutOfDate.DESIGN_MAY_DIFFER, PlanDesignMatch.NEWER_FILES.issue().brief());
    assertFalse(PlanDesignMatch.NEWER_FILES.issue().brief().contains("Newer"));
    assertEquals("Checking design", PlanDesignMatch.CHECKING.issue().brief());
    assertEquals("Design match not checked", PlanDesignMatch.UNKNOWN.issue().brief());
  }

  /// A saved plan compared with what the site uses now gives the same sentence as the render, the
  /// design first.
  @Test
  void aSavedPlanIsComparedOnBothTheDesignAndTheSnapshot() {
    var catalog =
        new SiteArtifacts.Snapshot(
            List.of(
                new SiteArtifacts.Plan(PLAN, Instant.parse("2026-12-10T20:36:00Z"), false, true)),
            List.of());
    var issue = withOlderSnapshot(catalog, PLAN, PlanDesignMatch.CHANGED).compare(PLAN, false);
    assertEquals(PlanDesignMatch.CHANGED.note() + " " + OLDER, issue.sentence());
  }

  static PlanFreshness withOlderSnapshot(
      SiteArtifacts.Snapshot catalog, String plan, PlanDesignMatch design) {
    var before = CommandTestHooks.stored("a".repeat(64), "manifest", Instant.EPOCH.plusSeconds(60));
    var after = CommandTestHooks.stored("b".repeat(64), "manifest", Instant.EPOCH.plusSeconds(120));
    var facts =
        new CommandFlow.Facts(
            List.of(before, after),
            false,
            plan,
            false,
            new CommandFlow.Inputs(before.digest(), null),
            Map.of(plan, design));
    return new PlanFreshness(facts, catalog, null, new CommandFlow.Inputs(after.digest(), null));
  }
}
