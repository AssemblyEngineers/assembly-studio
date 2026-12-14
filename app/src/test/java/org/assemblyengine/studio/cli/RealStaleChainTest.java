package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.LinkSite;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.SolverAcceptance;
import org.assemblyengine.studio.proposal.SolverOffer;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.StaleSolveEvents;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// `ae --json solve --stale` run for real on the test extension's links, through Studio's own
/// runner, reader and acceptance: a chain is solved in the order of its digest reads and accepted
/// whole, a second run finds nothing, a loop is refused with the elements it holds, and Cancel
/// stops a run and its worker.
class RealStaleChainTest {
  @TempDir Path temporary;
  private Path ae;

  @BeforeEach
  void runtime() {
    ae = LinkSite.runtime().resolve("ae").toAbsolutePath().normalize();
    assumeTrue(Files.isExecutable(ae), "pinned runtime absent at " + ae);
  }

  private Invocation invocation(Path site) {
    return StaleSolve.invocation(
        ae, site, LinkSite.SNAPSHOT.substring(0, 8), LinkSite.REGISTRY.substring(0, 8));
  }

  private static StaleSolveEvents.Outcome offThread(StaleSolve run, Invocation invocation)
      throws Exception {
    return CompletableFuture.supplyAsync(() -> run.run(invocation)).get(180, TimeUnit.SECONDS);
  }

  // Plant: dropping --snapshot from the command compiles without the world, finds nothing out of
  // date and gives an empty set.
  @Test
  void aChainIsSolvedInOrderAcceptedWholeAndASecondRunFindsNothing() throws Exception {
    var site =
        LinkSite.create(
            temporary.resolve("chain"),
            "test_link c {\n  from = b\n}\n\ntest_link a {}\n\ntest_link b {\n  from = a\n}\n");
    var set =
        assertInstanceOf(
            StaleSolveEvents.ReviewSet.class, offThread(new StaleSolve(), invocation(site)));
    assertEquals(
        List.of("a", "b", "c"), set.jobs().stream().map(StaleSolveEvents.Job::element).toList());

    var proposal = Proposal.open(temporary.resolve("checkpoints"), site);
    var host =
        new SolverAcceptance.Host() {
          public boolean current() {
            return true;
          }

          public SolverAcceptance.Buffer buffer(Path path) {
            return null;
          }

          public String checkpoint() throws IOException {
            return proposal.checkpointBeforeSolve();
          }

          public void checkpointRolledBack(String before) throws IOException {
            proposal.checkpointRolledBack(before);
          }

          public void checkpointAccepted(List<SolverOffer> accepted) throws IOException {
            proposal.checkpointAcceptedSolve(accepted);
          }
        };
    var requests =
        set.jobs().stream()
            .map(job ->
                new SolverOffer.Request(
                    job.id(),
                    job.component(),
                    new JobClient.Binding("links.ae", job.element(), Set.of("solution")),
                    job.result().orElseThrow()))
            .toList();
    assertEquals(3, new SolverAcceptance(site).acceptSet(requests, host).size());
    for (var element : List.of("a", "b", "c"))
      assertTrue(Files.isRegularFile(site.resolve("data/solved/" + element + ".solution")));

    var again =
        assertInstanceOf(
            StaleSolveEvents.ReviewSet.class, offThread(new StaleSolve(), invocation(site)));
    assertEquals(List.of(), again.jobs(), "once the set is accepted nothing is out of date");
  }

  // Plant: a cycles() that keeps the lowering's AE3003 cycle findings names x and y twice.
  @Test
  void aLoopIsRefusedNamingItsElements() throws Exception {
    var site =
        LinkSite.create(
            temporary.resolve("loop"),
            "test_link x {\n  from = y\n}\n\ntest_link y {\n  from = x\n}\n");
    var refused =
        assertInstanceOf(
            StaleSolveEvents.Refused.class, offThread(new StaleSolve(), invocation(site)));
    assertEquals(List.of("x, y"), refused.cycles().stream().map(f -> f.name()).toList());
    assertTrue(refused.jobs().isEmpty());
    assertFalse(Files.exists(site.resolve(".ae/jobs/serve-1")), "a refused run starts no job");
  }

  // Plants: a run that reads its output only at the end shows no progress; a cancelled run read
  // as failed names no started job. The worker ends about a second after its command is killed,
  // so Studio's kill of the worker as well is not something this test can tell apart.
  @Test
  void cancelStopsTheRunAndItsWorkerAndOffersNothing() throws Exception {
    var site = LinkSite.create(temporary.resolve("hold"), "test_link a {\n  hold = 60\n}\n");
    var run = new StaleSolve();
    var seen = new CopyOnWriteArrayList<StaleSolveEvents.Progress>();
    var outcome = CompletableFuture.supplyAsync(() -> run.run(invocation(site), seen::add));
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
    while (seen.stream().noneMatch(p -> p.done() >= 1)) {
      assertTrue(System.nanoTime() < deadline, "no progress arrived: " + seen);
      Thread.sleep(20);
    }
    assertEquals(new StaleSolveEvents.Progress("a", 1, -1, -1), seen.getFirst());
    assertEquals(60, seen.getLast().total());
    var engine =
        ProcessHandle.current()
            .descendants()
            .filter(p -> p.info().commandLine().orElse("").contains("org.assemblyengine"))
            .toList();
    assertTrue(engine.size() >= 2, "the command and its worker: " + engine);
    long cancelled = System.nanoTime();
    run.cancel();
    var stopped =
        assertInstanceOf(StaleSolveEvents.Cancelled.class, outcome.get(30, TimeUnit.SECONDS));
    assertTrue(System.nanoTime() - cancelled < TimeUnit.SECONDS.toNanos(10), "cancel took long");
    assertEquals(List.of("a"), stopped.jobs().stream().map(StaleSolveEvents.Job::element).toList());
    for (var process : engine)
      assertTrue(
          process.onExit().get(10, TimeUnit.SECONDS) != null && !process.isAlive(),
          "left running: " + process.info());
    assertFalse(Files.exists(site.resolve("data/solved/a.solution")));
  }
}
