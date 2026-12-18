package org.assemblyengine.studio.workspace.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/// Only a completed read that lists nothing newer than Studio has seen may say how many plans a
/// site has.
class KnownPlansTest {
  @Test
  void anUnreadListSaysItIsReadingAndRefusesNothingElse() {
    var unread = new KnownPlans(false, true, Set.of(), Set.of());
    assertEquals(KnownPlans.READING, unread.compareReason());
    assertNull(unread.noneReason("render"));
    assertEquals(
        KnownPlans.UNREAD, new KnownPlans(false, false, Set.of(), Set.of()).compareReason());
  }

  @Test
  void aCompletedEmptyReadNamesTheFirstStep() {
    var empty = new KnownPlans(true, false, Set.of(), Set.of());
    assertTrue(empty.compareReason().startsWith("No saved plans yet."));
    assertEquals("No saved plans to render yet. Create a plan first.", empty.noneReason("render"));
  }

  @Test
  void aPlanCreatedAfterTheReadCountsWhileTheListTrailsIt() {
    var trailing = new KnownPlans(true, false, Set.of(), Set.of("p-new"));
    assertNull(trailing.noneReason("render"));
    assertTrue(trailing.compareReason().startsWith("One saved plan."));
    // A comparison reads both plans from the list, so it waits for the read that lists the second.
    var second = new KnownPlans(true, true, Set.of("p-old"), Set.of("p-new"));
    assertEquals(KnownPlans.READING, second.compareReason());
    assertNull(new KnownPlans(true, true, Set.of("a", "b"), Set.of("c")).compareReason());
  }

  @Test
  void aSelectedPlanCountsBeforeAnyReadListsIt() {
    var known = KnownPlans.of(new SavedArtifactCatalog(), "p-new", false, List::of);
    assertEquals(new KnownPlans(false, false, Set.of(), Set.of("p-new")), known);
    assertEquals(
        new KnownPlans(false, false, Set.of(), Set.of()),
        KnownPlans.of(new SavedArtifactCatalog(), null, false, List::of));
  }

  @Test
  void runHistoryIsReadOnlyWhileAReadCanSettleIt() {
    KnownPlans.of(
        new SavedArtifactCatalog(),
        null,
        false,
        () -> {
          throw new AssertionError("a settled list does not consult run history");
        });
    assertTrue(KnownPlans.of(new SavedArtifactCatalog(), null, true, List::of).reading());
  }

  @Test
  void compareNeverOpensWithFewerThanTwoListedPlans() {
    var settled = new KnownPlans(true, false, Set.of("p-kept"), Set.of("p-deleted"));
    assertTrue(settled.compareReason().startsWith("One saved plan."));
  }
}
