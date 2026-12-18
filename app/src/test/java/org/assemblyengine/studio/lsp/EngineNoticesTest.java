package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class EngineNoticesTest {
  private static final String FAILED_START = "The engine didn’t finish starting.";

  @Test
  void aFailedStartHidesAStoppedCheckWhichHidesAStoppedWorker() {
    var notices = new EngineNotices();
    assertTrue(notices.workerStopped(Map.of("reason", "exited")));
    var worker = notices.worker();
    assertEquals(Optional.of(worker.headline()), notices.headline());
    assertSame(worker, notices.problem());

    notices.compileStopped(CompileStop.of("exited"), "details", List::of);
    var compile = notices.compile();
    assertSame(compile, notices.current());
    assertEquals(Optional.of(compile.headline()), notices.headline());
    assertEquals(Optional.of("details"), notices.details());

    notices.startupFailed(FAILED_START);
    assertEquals(Optional.of(FAILED_START), notices.headline());
    assertNull(notices.problem(), "no problem notice while a failed start is shown");

    notices.begin();
    assertEquals(Optional.empty(), notices.headline());
    assertNull(notices.current());
    assertFalse(notices.slowStart());
  }

  @Test
  void aWorkerThatStoppedToCancelIsNoNotice() {
    var notices = new EngineNotices();
    assertFalse(notices.workerStopped(Map.of("reason", "cancel_timeout")));
    assertNull(notices.worker());
  }

  @Test
  void aWorkerNoticeClearsOnlyWhileItIsTheOneSeen() {
    var notices = new EngineNotices();
    notices.workerStopped(Map.of("reason", "exited"));
    var seen = notices.worker();
    notices.workerStopped(Map.of("reason", "exited"));
    assertFalse(notices.clearWorker(seen), "a newer stop stays");
    assertTrue(notices.clearWorker(notices.worker()));
    assertNull(notices.worker());
  }

  @Test
  void detailsReadTheOutputEachTime() {
    var lines = new ArrayList<String>();
    var notices = new EngineNotices();
    notices.compileStopped(CompileStop.of("exited"), "report", () -> List.copyOf(lines));
    assertEquals(Optional.of("report"), notices.details());
    lines.add("late line");
    assertEquals(Optional.of("report\n\nRecent engine output:\nlate line"), notices.details());
  }
}
