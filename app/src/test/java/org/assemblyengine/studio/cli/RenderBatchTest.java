package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.studio.artifacts.RenderInspection;
import org.junit.jupiter.api.Test;

class RenderBatchTest {
  private static final String PLAN = "p-5160af9d302b9546";

  private static Invocation invocation(String view) {
    return RenderGeneration.invocation(
        Path.of("/ae"), Path.of("/site"), PLAN, "assets.zip", view, "change");
  }

  private static CommandReport report(String stdout, ProcessRunner.Lifecycle lifecycle) {
    return new CommandReport("summary", stdout, "", lifecycle);
  }

  private static RenderBatch.Renderer renderer(
      java.util.function.Function<Invocation, RenderGeneration.Outcome> f) {
    return new RenderBatch.Renderer() {
      public RenderGeneration.Outcome run(Invocation invocation) {
        return f.apply(invocation);
      }

      public void cancel() {}
    };
  }

  private static RenderGeneration.Outcome success(String output) {
    return new RenderGeneration.Outcome(report(output, ProcessLifecycleFixtures.exited()), true);
  }

  @Test
  void productionAdapterRunsSeparateProcessesAndStopsOnUnavailableImage(
      @org.junit.jupiter.api.io.TempDir Path temporary) throws Exception {
    Path site = java.nio.file.Files.createDirectory(temporary.resolve("site with spaces"));
    Path executable = temporary.resolve("recorded renderer");
    java.nio.file.Files.writeString(
        executable,
        """
        #!/bin/sh
        printf '%s\\n' "$7" >> invocations
        printf '{"event":"started","command":"render","plan_id":"%s","view":"%s","image":"%s"}\\n' "$3" "$7" "$9"
        printf '%s\\n' "diagnostic for $7" >&2
        if [ "$7" = top ]; then
          printf '%s\\n' '{"event":"finished","findings":[{"code":"AE7001","cause":"no_cells","message":"No cells"}]}'
        else
          printf '{"event":"finished","findings":[],"path":".ae/plans/%s/renders/%s.%s.png"}\\n' "$3" "$7" "$9"
        fi
        """);
    assertTrue(executable.toFile().setExecutable(true));
    var commands =
        List.of("iso", "hall", "top", "unstarted").stream()
            .map(view ->
                RenderGeneration.invocation(
                    executable, site, PLAN, "assets with spaces.zip", view, "change"))
            .toList();
    var progress = new java.util.ArrayList<String>();
    var result =
        new RenderBatch(commands)
            .run((completed, current) ->
                progress.add(
                    completed + (current == null ? "" : " " + current.arguments().get(6))));
    assertEquals(List.of("0 iso", "1", "1 hall", "2", "2 top"), progress);
    assertEquals(
        List.of("iso", "hall", "top"),
        java.nio.file.Files.readAllLines(site.resolve("invocations")));
    assertEquals(
        List.of(
            RenderBatch.Status.RENDERED,
            RenderBatch.Status.RENDERED,
            RenderBatch.Status.STOPPED,
            RenderBatch.Status.NOT_STARTED),
        result.children().stream().map(RenderBatch.Child::status).toList());
    assertTrue(result.children().get(2).report().summary().contains("Render unavailable"));
    var observation =
        assertInstanceOf(
            CommandReport.Render.class, result.children().get(2).report().observation());
    assertEquals("no_cells", observation.findings().getFirst().cause());
    assertEquals("No cells", observation.findings().getFirst().message());
    assertEquals("diagnostic for hall\n", result.children().get(1).report().stderr());
    assertFalse(result.releaseBlocked());
  }

  @Test
  void typedOutcomeRequiresRenderedCompletedAndConfirmedTermination() {
    String start =
        "{\"event\":\"started\",\"command\":\"render\",\"plan_id\":\""
            + PLAN
            + "\",\"view\":\"iso\",\"image\":\"change\"}\n";
    String rendered =
        start
            + "{\"event\":\"finished\",\"findings\":[],\"path\":\".ae/plans/"
            + PLAN
            + "/renders/iso.change.png\"}\n";
    String finding = "{\"code\":\"AE7001\",\"cause\":\"no_cells\",\"message\":\"No cells\"}";
    assertTrue(
        RenderGeneration.outcome(
                new ProcessRunner.Completed(rendered, "", ProcessLifecycleFixtures.exited()),
                PLAN,
                "iso",
                "change")
            .rendered());
    for (String output :
        List.of(start + "{\"event\":\"finished\",\"findings\":[" + finding + "]}\n", "bad"))
      assertFalse(
          RenderGeneration.outcome(
                  new ProcessRunner.Completed(output, "", ProcessLifecycleFixtures.exited()),
                  PLAN,
                  "iso",
                  "change")
              .rendered());
    assertFalse(
        RenderGeneration.outcome(
                new ProcessRunner.Nonzero(
                    1,
                    start + "{\"event\":\"refused\",\"findings\":[" + finding + "]}\n",
                    "",
                    ProcessLifecycleFixtures.exited()),
                PLAN,
                "iso",
                "change")
            .rendered());
    assertFalse(
        RenderGeneration.outcome(
                new ProcessRunner.Completed(rendered, "", ProcessRunner.Lifecycle.unknown()),
                PLAN,
                "iso",
                "change")
            .rendered());
  }

  @Test
  void refusesAMovedCameraInvocation() {
    var moved =
        RenderGeneration.invocation(
            Path.of("/ae"),
            Path.of("/site"),
            PLAN,
            "assets.zip",
            "iso",
            "change",
            new RenderInspection.Camera(90, 0, 100, new RenderInspection.Position(0, 0, 0)));
    assertEquals(17, moved.arguments().size());
    assertThrows(
        IllegalArgumentException.class,
        () -> new RenderBatch(List.of(moved), () -> renderer(i -> success("ok"))));
  }

  @Test
  void validatesFrozenInputsAndRunsInOrder() {
    var list = new java.util.ArrayList<>(List.of(invocation("iso"), invocation("top")));
    var calls = new java.util.ArrayList<Invocation>();
    var batch =
        new RenderBatch(
            list,
            () ->
                renderer(i -> {
                  calls.add(i);
                  return success("ok");
                }));
    list.clear();
    var result = batch.run();
    assertEquals(List.of(invocation("iso"), invocation("top")), calls);
    assertEquals(
        List.of(RenderBatch.Status.RENDERED, RenderBatch.Status.RENDERED),
        result.children().stream().map(RenderBatch.Child::status).toList());
    assertEquals(invocation("iso").preview(), result.children().get(0).invocation().preview());
    assertThrows(IllegalStateException.class, batch::run);
    assertThrows(
        IllegalArgumentException.class,
        () -> new RenderBatch(List.of(invocation("iso"), invocation("iso"))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new RenderBatch(
                java.util.stream.IntStream.range(0, 65)
                    .mapToObj(i -> invocation("v" + i))
                    .toList()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new RenderBatch(
                List.of(
                    invocation("iso"),
                    RenderGeneration.invocation(
                        Path.of("/other"),
                        Path.of("/site"),
                        PLAN,
                        "assets.zip",
                        "top",
                        "change"))));
    assertThrows(IllegalArgumentException.class, () -> new RenderBatch(List.of()));
    for (Invocation mismatch :
        List.of(
            RenderGeneration.invocation(
                Path.of("/ae"), Path.of("/other"), PLAN, "assets.zip", "top", "change"),
            RenderGeneration.invocation(
                Path.of("/ae"),
                Path.of("/site"),
                "p-0000000000000000",
                "assets.zip",
                "top",
                "change"),
            RenderGeneration.invocation(
                Path.of("/ae"), Path.of("/site"), PLAN, "other.zip", "top", "change"),
            RenderGeneration.invocation(
                Path.of("/ae"), Path.of("/site"), PLAN, "assets.zip", "top", "before")))
      assertThrows(
          IllegalArgumentException.class,
          () -> new RenderBatch(List.of(invocation("iso"), mismatch)));
  }

  @Test
  void stopsAndPreservesUnconfirmedTermination() {
    var batch =
        new RenderBatch(
            List.of(invocation("iso"), invocation("top")),
            () ->
                renderer(i ->
                    new RenderGeneration.Outcome(
                        report("evidence", ProcessRunner.Lifecycle.unknown()), false)));
    var result = batch.run();
    assertTrue(result.releaseBlocked());
    assertEquals(RenderBatch.Status.STOPPED, result.children().get(0).status());
    assertEquals(RenderBatch.Status.NOT_STARTED, result.children().get(1).status());
    assertEquals("evidence", result.children().get(0).report().stdout());
    var failed =
        new RenderBatch(
                List.of(invocation("iso"), invocation("top")),
                () ->
                    renderer(i -> {
                      throw new IllegalStateException();
                    }))
            .run();
    assertTrue(failed.releaseBlocked());
    assertEquals(RenderBatch.Status.NOT_STARTED, failed.children().get(1).status());
  }

  @Test
  void cancellationBeforeAndDuringExecutionIsSticky() throws Exception {
    var before = new RenderBatch(List.of(invocation("iso")), () -> renderer(i -> fail("started")));
    before.cancel();
    assertEquals(RenderBatch.Status.NOT_STARTED, before.run().children().get(0).status());
    var entered = new CountDownLatch(1);
    var released = new CountDownLatch(1);
    var batch =
        new RenderBatch(
            List.of(invocation("iso"), invocation("top")),
            () ->
                new RenderBatch.Renderer() {
                  public RenderGeneration.Outcome run(Invocation i) {
                    entered.countDown();
                    try {
                      released.await();
                    } catch (InterruptedException e) {
                      throw new RuntimeException(e);
                    }
                    return success("ok");
                  }

                  public void cancel() {
                    released.countDown();
                  }
                });
    var result = new AtomicReference<RenderBatch.Result>();
    var worker = Thread.ofVirtual().start(() -> result.set(batch.run()));
    try {
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      batch.cancel();
      worker.join(5000);
      assertFalse(worker.isAlive());
    } finally {
      released.countDown();
      worker.interrupt();
    }
    assertTrue(result.get().cancelled());
    assertEquals(RenderBatch.Status.NOT_STARTED, result.get().children().get(1).status());
  }

  @Test
  void creationAndObservationFailuresRemainVisible() {
    for (java.util.function.Supplier<RenderBatch.Renderer> factory :
        List.<java.util.function.Supplier<RenderBatch.Renderer>>of(
            () -> {
              throw new IllegalStateException();
            },
            () -> null)) {
      var result = new RenderBatch(List.of(invocation("iso"), invocation("top")), factory).run();
      assertEquals(RenderBatch.Status.NOT_STARTED, result.children().get(0).status());
      assertTrue(result.children().get(0).report().summary().contains("could not be created"));
      assertEquals(
          ProcessRunner.Launch.NOT_LAUNCHED,
          result.children().get(0).report().lifecycle().launch());
      assertNull(result.children().get(1).report());
    }
    var count = new AtomicInteger();
    var result =
        new RenderBatch(
                List.of(invocation("iso"), invocation("top"), invocation("third")),
                () ->
                    renderer(i -> {
                      if (count.getAndIncrement() == 0) return success("prior");
                      return null;
                    }))
            .run();
    assertEquals("prior", result.children().get(0).report().stdout());
    assertTrue(result.releaseBlocked());
    assertEquals(RenderBatch.Status.NOT_STARTED, result.children().get(2).status());
    assertThrows(NullPointerException.class, () -> new RenderGeneration.Outcome(null, false));
    assertThrows(
        IllegalArgumentException.class,
        () -> new RenderGeneration.Outcome(new CommandReport("", "", ""), true));
  }

  @Test
  void unavailableStopsEvenWithExitZeroAndCancellationStopsBeforeNextChild() {
    String start =
        "{\"event\":\"started\",\"command\":\"render\",\"plan_id\":\""
            + PLAN
            + "\",\"view\":\"iso\",\"image\":\"change\"}\n";
    String terminal =
        "{\"event\":\"finished\",\"findings\":[{\"code\":\"AE7001\",\"cause\":\"no_cells\",\"message\":\"No cells\"}]}\n";
    var unavailable =
        RenderGeneration.outcome(
            new ProcessRunner.Completed(start + terminal, "", ProcessLifecycleFixtures.exited()),
            PLAN,
            "iso",
            "change");
    var result =
        new RenderBatch(
                List.of(invocation("iso"), invocation("top")), () -> renderer(i -> unavailable))
            .run();
    assertEquals(RenderBatch.Status.STOPPED, result.children().get(0).status());
    assertEquals(RenderBatch.Status.NOT_STARTED, result.children().get(1).status());
    var ref = new AtomicReference<RenderBatch>();
    var batch =
        new RenderBatch(
            List.of(invocation("iso"), invocation("top")),
            () ->
                renderer(i -> {
                  ref.get().cancel();
                  return success("done");
                }));
    ref.set(batch);
    assertEquals(RenderBatch.Status.NOT_STARTED, batch.run().children().get(1).status());
  }

  @Test
  void creationFailureSharesTheAggregateSummaryBudget() {
    var created = new AtomicInteger();
    var result =
        new RenderBatch(
                List.of(invocation("iso"), invocation("top")),
                () -> {
                  if (created.getAndIncrement() > 0) throw new IllegalStateException();
                  return renderer(i ->
                      new RenderGeneration.Outcome(
                          new CommandReport(
                              "x".repeat(RenderBatch.LIMIT - 1),
                              "",
                              "",
                              ProcessLifecycleFixtures.exited()),
                          true));
                })
            .run();
    assertTrue(result.evidenceTruncated());
    assertEquals(
        RenderBatch.LIMIT,
        result.children().stream()
            .filter(child -> child.report() != null)
            .mapToInt(child ->
                child.report().summary().getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
            .sum());
    assertEquals(
        ProcessRunner.Launch.NOT_LAUNCHED, result.children().get(1).report().lifecycle().launch());
  }

  @Test
  void multibyteEvidenceAndSummariesRespectByteBudgets() {
    String big = "😀é\ud800".repeat(RenderBatch.LIMIT / 4);
    var result =
        new RenderBatch(
                List.of(invocation("iso"), invocation("top")),
                () ->
                    renderer(i ->
                        new RenderGeneration.Outcome(
                            new CommandReport(big, big, big, ProcessLifecycleFixtures.exited()),
                            true)))
            .run();
    var report = result.children().get(0).report();
    assertTrue(result.evidenceTruncated());
    for (String text : List.of(report.summary(), report.stdout(), report.stderr()))
      assertTrue(
          text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= RenderBatch.LIMIT);
    assertEquals(RenderBatch.Status.NOT_STARTED, result.children().get(1).status());
  }

  @Test
  void boundedEvidenceStopsWithoutLosingPreviousEvidence() {
    var count = new AtomicInteger();
    var result =
        new RenderBatch(
                List.of(invocation("iso"), invocation("top"), invocation("third")),
                () ->
                    renderer(i ->
                        success(
                            count.getAndIncrement() == 0
                                ? "first"
                                : "x".repeat(RenderBatch.LIMIT))))
            .run();
    assertTrue(result.evidenceTruncated());
    assertEquals("first", result.children().get(0).report().stdout());
    assertEquals(
        RenderBatch.LIMIT,
        result.children().stream()
            .filter(c -> c.report() != null)
            .mapToInt(c -> c.report().stdout().length())
            .sum());
    assertEquals(RenderBatch.Status.NOT_STARTED, result.children().get(2).status());
  }
}
