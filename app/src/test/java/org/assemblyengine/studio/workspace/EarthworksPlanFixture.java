package org.assemblyengine.studio.workspace;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.PlanGeneration;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.SolverAcceptance;
import org.assemblyengine.studio.proposal.SolverOffer;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.WorkspaceEdit;

/// Produces a plan from an unsolved scratch site with the same Engine and Studio acceptance paths
/// used by the workspace. The source fixture is never changed.
record EarthworksPlanFixture(Path site, Engine engine, String planId) {
  static EarthworksPlanFixture create(Path temporary) throws Exception {
    var project = Path.of(System.getProperty("studio.root", "."));
    var runtime = TestEngine.earthworksRuntime();
    var fixture =
        Path.of(
            System.getenv()
                .getOrDefault(
                    "AE_EARTHWORKS_FIXTURE",
                    project.resolve("../assembly-earthworks/build/fixture").toString()));
    var ae = runtime.resolve("ae").toAbsolutePath().normalize();
    assumeTrue(
        Files.isExecutable(ae) && Files.isRegularFile(fixture.resolve("ae.lock")),
        "Build the Earthworks fixture using its pinned engine");

    var site = Files.createDirectory(temporary.resolve("earthworks-site")).toRealPath();
    try (var files = Files.walk(fixture)) {
      for (var source : files.toList()) {
        var relative = fixture.relativize(source);
        if (relative.startsWith(".ae/jobs")
            || relative.startsWith(".ae/plans")
            || relative.startsWith("data/solved")
            || relative.startsWith("data/stores/earthworks")) continue;
        var target = site.resolve(relative);
        if (Files.isDirectory(source)) Files.createDirectories(target);
        else Files.copy(source, target);
      }
    }
    var engine = Engine.of(ae);
    var snapshot = selector(site.resolve(".ae/snapshots"));
    var registry = selector(site.resolve(".ae/registry"));
    solveAndAccept(site, temporary.resolve("checkpoints"), engine, snapshot, registry);
    var report =
        new PlanGeneration()
            .run(
                PlanGeneration.invocation(engine.executable(), site, snapshot, registry, "")
                    .with(engine));
    var plan = assertInstanceOf(CommandReport.Plan.class, report.observation(), report::summary);
    var finished = assertInstanceOf(PlanEvents.Finished.class, plan.result(), report::summary);
    assertTrue(finished.findings().isEmpty(), report::summary);
    return new EarthworksPlanFixture(site, engine, finished.planId());
  }

  private static String selector(Path folder) throws IOException {
    try (var files = Files.list(folder)) {
      var digests =
          files
              .map(file -> file.getFileName().toString())
              .filter(name -> name.matches("[0-9a-f]{64}\\.json"))
              .toList();
      assertEquals(1, digests.size(), () -> "Expected one saved input in " + folder);
      return digests.getFirst().substring(0, 64);
    }
  }

  private static void solveAndAccept(
      Path site, Path checkpoints, Engine engine, String snapshot, String registry)
      throws Exception {
    try (var server =
        new LiveLanguageServer(
            List.of(engine.executable().toString(), "serve"), site, engine.environment(), null)) {
      await(
          server,
          () ->
              server.state() == LanguageServer.State.READY
                  || server.state() == LanguageServer.State.PAUSED);
      server
          .setContext(
              LanguageContext.Change.select(snapshot), LanguageContext.Change.select(registry))
          .get(60, SECONDS);
      await(server, () -> server.retainedTarget("grade").isPresent());
      var jobs = new JobClient(ServeChannel.over(server));
      var bound =
          jobs.startForReview(
                  "earthworks",
                  "earthwork",
                  Target.of("grade.ae", new WorkspaceEdit.Position(0, 0)))
              .get(60, SECONDS);
      var job = bound.started().job();
      var result = jobs.result(job).get(120, SECONDS);
      assertEquals(JobClient.Outcome.DONE, result.outcome(), () -> result.report().toString());
      var proposal = Proposal.open(checkpoints, site);
      proposal.setCheckpointStores(List.of("data/stores/earthworks"));
      new SolverAcceptance(site)
          .accept(
              new SolverOffer.Request(job, "earthworks", bound.binding(), result),
              new SolverAcceptance.Host() {
                // The solve reads the on-disk source, with no editor buffer.
                public SolverAcceptance.Buffer buffer(Path design) {
                  return null;
                }

                public boolean current() {
                  return true;
                }

                public String checkpoint() throws IOException {
                  return proposal.checkpointBeforeSolve();
                }

                public void checkpointRolledBack(String before) throws IOException {
                  proposal.checkpointRolledBack(before);
                }

                public void checkpointAccepted(java.util.List<SolverOffer> accepted)
                    throws IOException {
                  proposal.checkpointAcceptedSolve(accepted);
                }
              });
      assertTrue(Files.isRegularFile(site.resolve("data/solved/grade.solved")));
      jobs.discard(job).get(60, SECONDS);
    }
  }

  private static void await(LiveLanguageServer server, BooleanSupplier ready)
      throws InterruptedException {
    long deadline = System.nanoTime() + SECONDS.toNanos(60);
    while (!ready.getAsBoolean()) {
      assertTrue(
          System.nanoTime() < deadline && server.state() != LanguageServer.State.STOPPED,
          () ->
              "Engine did not settle: "
                  + server.state()
                  + " / "
                  + server.status()
                  + " / "
                  + server.diagnostics()
                  + " / "
                  + server.exit());
      Thread.sleep(25);
    }
  }
}
