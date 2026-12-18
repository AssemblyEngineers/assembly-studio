package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

class CheckProgressTest {
  private static final Map<String, Integer> VERSIONS = Map.of("site.ae", 1);

  @Test
  void aRefusedStampIsHeldUntilTheAnnouncement() {
    var progress = new CheckProgress();
    var stamp = progress.next(1, VERSIONS);
    assertTrue(progress.hold(stamp, CompileStop.EXITED));
    assertTrue(progress.unsettled(), "a held query still counts as a running check");
    assertSame(stamp, progress.announce());
    assertNull(progress.announce(), "an announcement releases what it held once");
  }

  @Test
  void aTimeLimitIsNeverHeld() {
    var progress = new CheckProgress();
    assertFalse(progress.hold(progress.next(1, VERSIONS), CompileStop.TIME_LIMIT));
    assertNull(progress.announce());
  }

  @Test
  void aStampAtOrBelowTheLatestAnnouncementIsNotHeld() {
    var progress = new CheckProgress();
    var before = progress.next(1, VERSIONS);
    progress.announce();
    assertFalse(progress.hold(before, CompileStop.EXITED));
    var after = progress.next(1, VERSIONS);
    assertTrue(progress.hold(after, CompileStop.EXITED));
  }

  @Test
  void askAgainOncePerPublishedCompile() {
    var progress = new CheckProgress();
    assertTrue(progress.askAgain(4));
    assertFalse(progress.askAgain(4));
    assertTrue(progress.askAgain(5));
  }

  @Test
  void onlyTheLatestStampSettlesTheCheck() {
    var progress = new CheckProgress();
    var older = progress.next(1, VERSIONS);
    var latest = progress.next(1, VERSIONS);
    assertTrue(progress.unsettled());
    progress.settle(older);
    assertTrue(progress.unsettled());
    assertFalse(progress.latest(older));
    progress.settle(latest);
    assertFalse(progress.unsettled());
    progress.settle(older);
    assertFalse(progress.unsettled(), "a late answer to an older query does not reopen the check");
  }

  @Test
  void revisionsCountQueriesAndChecks() {
    var progress = new CheckProgress();
    progress.newCheck();
    progress.next(1, VERSIONS);
    progress.next(1, VERSIONS);
    assertEquals(2, progress.elementsRevision());
    assertEquals(1, progress.designCheckRevision());
  }

  @Test
  void aNewConnectionDropsTheHeldStamp() {
    var progress = new CheckProgress();
    assertTrue(progress.hold(progress.next(1, VERSIONS), CompileStop.EXITED));
    progress.reconnected();
    assertNull(progress.announce());
  }
}
