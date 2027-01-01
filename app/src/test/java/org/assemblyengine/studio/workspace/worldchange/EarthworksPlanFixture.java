package org.assemblyengine.studio.workspace.worldchange;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.cli.CheckSolve;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.PlanGeneration;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.SolverAcceptance;
import org.assemblyengine.studio.proposal.SolverOffer;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.workspace.site.SiteScope;

/// Produces a plan from an unsolved scratch site with the same Engine and Studio acceptance paths
/// used by the workspace. The source fixture is never changed.
public record EarthworksPlanFixture(SiteScope scope, Engine engine, String planId) {
  public static EarthworksPlanFixture create(Path temporary) throws Exception {
    return create(temporary, "");
  }

  public static EarthworksPlanFixture create(Path temporary, String stage) throws Exception {
    var fixture =
        EarthworksSite.copyTo(
            temporary.resolve("earthworks-site"), EarthworksSite.Contents.UNSOLVED);
    var site = WorldServeFixture.convert(fixture.engine(), fixture.site());
    var scope = WorldServeFixture.scope(fixture.engine(), site);
    var engine = Engine.of(fixture.engine());
    var snapshot = EarthworksSite.digest(site.resolve(".ae-world/snapshots"));
    var registry = EarthworksSite.digest(site.resolve(".ae-world/registry"));
    solveAndAccept(scope, temporary.resolve("checkpoints"), engine, snapshot, registry);
    var report =
        new PlanGeneration(scope.inspection())
            .run(
                PlanGeneration.invocation(
                        engine.executable(), site, snapshot, registry, stage, scope.world())
                    .with(engine));
    var plan = assertInstanceOf(CommandReport.Plan.class, report.observation(), report::summary);
    var finished = assertInstanceOf(PlanEvents.Finished.class, plan.result(), report::summary);
    assertTrue(finished.findings().isEmpty(), report::summary);
    return new EarthworksPlanFixture(scope, engine, finished.planId());
  }

  private static void solveAndAccept(
      SiteScope scope, Path checkpoints, Engine engine, String snapshot, String registry)
      throws Exception {
    var site = scope.root();
    var server = new LanguageServerSession();
    scope.connect(server, engine);
    try {
      await(
          server,
          () ->
              server.state() == LanguageServer.State.READY
                  || server.state() == LanguageServer.State.PAUSED);
      server
          .setContext(
              LanguageContext.Change.select(snapshot), LanguageContext.Change.select(registry))
          .get(60, SECONDS);
      await(server, () -> server.retainedTarget("bay.grade").isPresent());
      var jobs = new JobClient(ServeChannel.over(server));
      var bound =
          jobs.startForReview(
                  "earthworks",
                  "earthwork",
                  Target.of("bay/grade.ae", new WorkspaceEdit.Position(0, 0)))
              .get(60, SECONDS);
      var job = bound.started().job();
      var result = jobs.result(job).get(120, SECONDS);
      assertEquals(JobClient.Outcome.DONE, result.outcome(), () -> result.report().toString());
      var proposal = Proposal.open(checkpoints, scope.world());
      var check = CheckSolve.invocation(engine, site, snapshot, registry);
      new SolverAcceptance(scope.world())
          .accept(
              new SolverOffer.Request(job, "earthworks", bound.binding(), result, null, check),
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
      assertTrue(Files.isRegularFile(site.resolve("bay/data/solved/grade.solved")));
      jobs.discard(job).get(60, SECONDS);
    } finally {
      server.disconnect();
    }
  }

  private static void await(LanguageServerSession server, BooleanSupplier ready)
      throws InterruptedException {
    long deadline = System.nanoTime() + SECONDS.toNanos(60);
    while (!ready.getAsBoolean()) {
      assertTrue(
          System.nanoTime() < deadline && server.state() != LanguageServer.State.STOPPED,
          () ->
              "Engine did not settle: "
                  + server.state()
                  + " / "
                  + server.diagnostics()
                  + " / "
                  + server.exit());
      Thread.sleep(25);
    }
  }
}
