package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class RenderBatchBudgetTest {
  @Test
  void exactlyFullCaptureStopsBeforeNextViewWithoutClaimingTruncation() {
    var report =
        new CommandReport(
            "Rendered", "x".repeat(RenderBatch.LIMIT), "", ProcessLifecycleFixtures.exited());
    var result = runBatch(report);

    assertFalse(result.evidenceTruncated());
    assertEquals(report, result.children().getFirst().report());
    assertEquals(RenderBatch.Status.NOT_STARTED, result.children().getLast().status());
    assertNull(result.children().getLast().report());
  }

  @Test
  void clipsSummaryWithoutDiscardingTheObservationFromIntactStdout() {
    var observation = new CommandReport.Render(List.of());
    var lifecycle = ProcessLifecycleFixtures.exited();
    var report =
        new CommandReport("x".repeat(RenderBatch.LIMIT + 1), "events", "", lifecycle, observation);
    var result = runBatch(report);
    var retained = result.children().getFirst().report();

    assertTrue(result.evidenceTruncated());
    assertEquals(RenderBatch.LIMIT, retained.summary().length());
    assertEquals("events", retained.stdout());
    assertEquals(observation, retained.observation());
    assertEquals(lifecycle, retained.lifecycle());
  }

  private static RenderBatch.Result runBatch(CommandReport report) {
    var runs = new AtomicInteger();
    var result =
        new RenderBatch(
                List.of(invocation("iso"), invocation("top")),
                () ->
                    new RenderBatch.Renderer() {
                      @Override
                      public RenderGeneration.Outcome run(Invocation invocation) {
                        runs.incrementAndGet();
                        return new RenderGeneration.Outcome(report, true);
                      }

                      @Override
                      public void cancel() {}
                    })
            .run();
    assertEquals(1, runs.get());
    return result;
  }

  private static Invocation invocation(String view) {
    return RenderGeneration.invocation(
        Path.of("/ae"), Path.of("/site"), "p-5160af9d302b9546", "assets.zip", view, "change");
  }
}
