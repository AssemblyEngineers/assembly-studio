package org.assemblyengine.studio.diagnostics;

import static org.assemblyengine.studio.diagnostics.StudioDiagnostics.Interaction.DESIGN_TYPING;
import static org.assemblyengine.studio.diagnostics.StudioDiagnostics.Interaction.SOLVE_REVIEW;
import static org.assemblyengine.studio.diagnostics.StudioDiagnostics.Interaction.VIEW_SWITCH;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.awt.event.InvocationEvent;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class EdtLatencyTest {
  private final List<String> log = new ArrayList<>();
  private long nanos;
  private final EdtLatency queue = new EdtLatency(log::add, () -> nanos);

  @Test
  void logsOneBurstWithTheWorstDispatchIncludingFollowingPaint() {
    dispatch(12, () -> queue.mark(DESIGN_TYPING));
    dispatch(16, () -> {});
    tick(20);
    dispatch(19, () -> queue.mark(DESIGN_TYPING));
    dispatch(23, () -> {});
    tick(500);
    dispatch(1, () -> {});
    assertEquals(List.of("EDT interaction=DESIGN_TYPING blocksOver16ms=2 worstUs=23000"), log);
  }

  @Test
  void logsFastInteractionsAndUnattributedSlowDispatchesSeparately() {
    dispatch(2, () -> queue.mark(VIEW_SWITCH));
    dispatch(
        3,
        () -> {
          queue.mark(SOLVE_REVIEW);
          queue.mark(VIEW_SWITCH);
        });
    tick(500);
    dispatch(101, () -> {});
    assertEquals(
        List.of(
            "EDT interaction=VIEW_SWITCH blocksOver16ms=0 worstUs=2000",
            "EDT interaction=SOLVE_REVIEW blocksOver16ms=0 worstUs=3000",
            "EDT interaction=background blocksOver16ms=1 worstUs=101000"),
        log);
  }

  @Test
  void measuresThePreludeButNotTimeWaitingForAModalDialog() {
    dispatch(
        0,
        () -> {
          queue.mark(VIEW_SWITCH);
          tick(25);
          dispatch(1, () -> {});
          tick(4000);
          dispatch(2, () -> {});
          tick(4000);
        });
    assertEquals(List.of("EDT interaction=VIEW_SWITCH blocksOver16ms=1 worstUs=25000"), log);
  }

  @Test
  void keepsTheExtensionFailureBoundary() {
    var failure = new IllegalStateException("extension failed");
    queue.handleFailures(cause -> cause == failure);
    dispatch(
        1,
        () -> {
          throw failure;
        });
    var hostFailure = new IllegalStateException("host failed");
    assertSame(
        hostFailure,
        assertThrows(
            IllegalStateException.class,
            () ->
                dispatch(
                    1,
                    () -> {
                      throw hostFailure;
                    })));
  }

  private void dispatch(long millis, Runnable task) {
    queue.dispatchEvent(
        new InvocationEvent(
            this,
            () -> {
              tick(millis);
              task.run();
            }));
  }

  private void tick(long millis) {
    nanos += millis * 1_000_000;
  }
}
