package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.LinkSite;
import org.assemblyengine.studio.lsp.WorldServeFixture;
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
    assertTrue(Files.isExecutable(ae), "pinned runtime absent at " + ae);
  }

  private Invocation invocation(Path site) throws IOException {
    WorldServeFixture.convert(ae, site, "pier");
    var world = WorldServeFixture.scope(ae, site.resolve("pier")).inspection();
    return StaleSolve.invocation(
            ae, site, LinkSite.SNAPSHOT.substring(0, 8), LinkSite.REGISTRY.substring(0, 8), world)
        .with(Engine.of(ae));
  }

  private static StaleSolveEvents.Outcome offThread(StaleSolve run, Invocation invocation)
      throws Exception {
    return CompletableFuture.supplyAsync(() -> run.run(invocation)).get(180, TimeUnit.SECONDS);
  }

  @Test
  void onlyTheInspectedAssemblyCanRunEvenIfTheLayoutChangesAfterPreview() throws Exception {
    var site = LinkSite.create(temporary.resolve("scope"), "test_link a {}\n");
    var solve = invocation(site);
    assertEquals(
        "ae --json solve --stale --assembly pier --snapshot 6eb8a0c9 --registry 20ced67f",
        StaleSolve.shown(solve));
    var args = solve.arguments();
    for (var words :
        List.of(
            args.subList(0, 3),
            List.of("--json", "solve", "--stale", "--assembly", "bay"),
            List.of("--json", "solve", "--stale", "--assembly", "pier", "--assembly", "bay"))) {
      var forged = new Invocation(ae, site, words, solve.engine()).inWorld(solve.world());
      assertInstanceOf(StaleSolveEvents.Failed.class, offThread(new StaleSolve(), forged));
    }
    var other = Files.createDirectory(site.resolve("bay"));
    Files.copy(site.resolve("pier/assembly.ae"), other.resolve("assembly.ae"));
    var refused =
        assertInstanceOf(StaleSolveEvents.Failed.class, offThread(new StaleSolve(), solve));
    assertTrue(refused.message().contains("assembly"), refused.message());
    assertFalse(Files.exists(site.resolve(".ae-world/jobs")));
  }

  // Plant: dropping --snapshot from the command compiles without the world, finds nothing out of
  // date and gives an empty set.
  @Test
  void aChainIsSolvedInOrderAcceptedWholeAndASecondRunFindsNothing() throws Exception {
    var site =
        LinkSite.create(
            temporary.resolve("chain"),
            "test_link c {\n  from = b\n}\n\ntest_link a {}\n\ntest_link b {\n  from = a\n}\n");
    var solve = invocation(site);
    var set =
        assertInstanceOf(StaleSolveEvents.ReviewSet.class, offThread(new StaleSolve(), solve));
    assertEquals(
        List.of("pier.a", "pier.b", "pier.c"),
        set.jobs().stream().map(StaleSolveEvents.Job::element).toList());

    var world = solve.world().format();
    var proposal = Proposal.open(temporary.resolve("checkpoints"), world);
    var check = CheckSolve.forBatch(solve);
    var host =
        new SolverAcceptance.Host() {
          public Proposal worldProposal() {
            return proposal;
          }

          public Invocation checkInvocation() {
            return check;
          }

          public Map<String, SolverAcceptance.Buffer> openBuffers() {
            return Map.of();
          }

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
                    new JobClient.Binding("pier/links.ae", job.element(), Set.of("solution")),
                    job.result().orElseThrow(),
                    null,
                    check))
            .toList();
    assertEquals(3, new SolverAcceptance(world).acceptSet(requests, host).size());
    for (var element : List.of("a", "b", "c"))
      assertTrue(Files.isRegularFile(site.resolve("pier/data/solved/" + element + ".solution")));

    var again =
        assertInstanceOf(StaleSolveEvents.ReviewSet.class, offThread(new StaleSolve(), solve));
    assertEquals(List.of(), again.jobs(), "once the set is accepted nothing is out of date");
  }

  // Plant: a cycles() that keeps the lowering's AE3003 cycle findings names x and y twice.
  @Test
  void aLoopIsRefusedNamingItsElements() throws Exception {
    var site =
        LinkSite.create(
            temporary.resolve("loop"),
            "test_link x {\n  from = y\n}\n\ntest_link y {\n  from = x\n}\n");
    var outcome = offThread(new StaleSolve(), invocation(site));
    var refused = assertInstanceOf(StaleSolveEvents.Refused.class, outcome, outcome.toString());
    assertEquals(List.of("pier.x, pier.y"), refused.cycles().stream().map(f -> f.name()).toList());
    assertTrue(refused.jobs().isEmpty());
    assertFalse(
        Files.exists(site.resolve(".ae-world/jobs/serve-1")), "a refused run starts no job");
  }

  // Plants: a run that reads its output only at the end shows no progress; a cancelled run read
  // as failed names no started job. The worker ends about a second after its command is killed,
  // so Studio's kill of the worker as well is not something this test can tell apart.
  @Test
  void cancelStopsTheRunAndItsWorkerAndOffersNothing() throws Exception {
    var site = LinkSite.create(temporary.resolve("hold"), "test_link a {\n  hold = 60\n}\n");
    var run = new StaleSolve();
    var seen = new CopyOnWriteArrayList<StaleSolveEvents.Progress>();
    var solve = invocation(site);
    var outcome = CompletableFuture.supplyAsync(() -> run.run(solve, seen::add));
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
    while (seen.stream().noneMatch(p -> p.done() >= 1)) {
      assertTrue(System.nanoTime() < deadline, "no progress arrived: " + seen);
      Thread.sleep(20);
    }
    assertEquals(new StaleSolveEvents.Progress("pier.a", 1, -1, -1), seen.getFirst());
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
    assertEquals(
        List.of("pier.a"), stopped.jobs().stream().map(StaleSolveEvents.Job::element).toList());
    for (var process : engine)
      assertTrue(
          process.onExit().get(10, TimeUnit.SECONDS) != null && !process.isAlive(),
          "left running: " + process.info());
    assertFalse(Files.exists(site.resolve("pier/data/solved/a.solution")));
  }
}
