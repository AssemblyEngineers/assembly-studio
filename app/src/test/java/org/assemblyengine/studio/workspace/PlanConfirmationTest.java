package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.workspace.CommandFlow.Activity;
import org.assemblyengine.studio.workspace.CommandFlow.Design;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlanConfirmationTest {
  private static final String PLAN = "p-1ff8f4e3e445f169";
  @TempDir Path directory;

  private Path site() throws Exception {
    var site = Files.createDirectories(directory.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "site example {}\n");
    Files.createDirectories(site.resolve(".ae/manifests"));
    Files.createDirectories(site.resolve(".ae/registry"));
    Files.writeString(site.resolve(".ae/manifests/" + "a".repeat(64) + ".json"), "{}");
    Files.writeString(site.resolve(".ae/registry/" + "b".repeat(64) + ".json"), "{}");
    var plan = Files.createDirectories(site.resolve(".ae/plans/" + PLAN));
    Files.writeString(plan.resolve("manifest.json"), "{}");
    Files.setLastModifiedTime(plan.resolve("manifest.json"), FileTime.from(Instant.EPOCH));
    return site.toRealPath();
  }

  private static CommandReport success() {
    return new CommandReport(
        "Plan created",
        "",
        "",
        new ProcessRunner.Lifecycle(
            ProcessRunner.Launch.LAUNCHED,
            ProcessRunner.DirectTermination.EXIT_OBSERVED,
            ProcessRunner.Descendants.NONE_OBSERVED,
            true),
        new CommandReport.Plan(new PlanEvents.Finished(PLAN, ".ae/plans/" + PLAN, List.of())));
  }

  private static LocalCommandRuns.Entry submit(
      LocalCommandRuns owner, Path site, java.util.concurrent.Callable<CommandReport> result) {
    return owner.submit(
        "planGeneration",
        new Invocation(
            Path.of("/ae"),
            site,
            List.of("--json", "plan", "--snapshot", "a".repeat(64), "--registry", "b".repeat(64))),
        new LocalCommandPanel.Run() {
          public CommandReport run(Invocation invocation) {
            try {
              return result.call();
            } catch (Exception failure) {
              throw new RuntimeException(failure);
            }
          }

          public void cancel() {}
        },
        10000);
  }

  private static void done(LocalCommandRuns.Entry entry) throws Exception {
    var finished = new CountDownLatch(1);
    entry.subscribe(() -> {
      if (!entry.running()) finished.countDown();
    });
    if (!entry.running()) finished.countDown();
    assertTrue(finished.await(10, TimeUnit.SECONDS));
  }

  @Test
  void successfulUnchangedRunConfirmsTheSameIdWithoutTouchingOldPlanFilesAndSurvivesReopen()
      throws Exception {
    var site = site();
    var manifest = site.resolve(".ae/plans/" + PLAN + "/manifest.json");
    var original = Files.getLastModifiedTime(manifest);
    var runs = new LocalCommandRuns();
    var entry = submit(runs, site, PlanConfirmationTest::success);
    done(entry);
    var confirmation = entry.planConfirmation();
    assertNotNull(confirmation);
    assertEquals(PLAN, confirmation.planId());
    assertEquals(original, Files.getLastModifiedTime(manifest));
    // The engine left the plan's files alone, so only the run says what this plan was made from.
    assertEquals("a".repeat(64), confirmation.snapshot());
    assertEquals("b".repeat(64), confirmation.registry());
    var stateStore = SiteStateStore.open(directory.resolve("preferences"), site);
    stateStore.save(SiteState.empty().withPlanned(confirmation));
    var remembered = SiteStateStore.open(directory.resolve("preferences"), site).load().planned();
    assertEquals(confirmation, remembered);
    var date =
        ArtifactDate.recorded(
                site, null, runs, new org.assemblyengine.studio.cli.MutationRuns(), List.of())
            .get(PLAN);
    assertEquals(Instant.ofEpochMilli(confirmation.createdAt()), date.time());
    assertTrue(date.label().startsWith("Confirmed "));
    Files.setLastModifiedTime(
        site.resolve("site.ae"), FileTime.from(Instant.now().plusSeconds(30)));
    var facts =
        CommandFlowFacts.read(
            site, List.of(Path.of("site.ae")), SiteArtifacts.read(site), remembered);
    assertEquals(Boolean.TRUE, facts.confirmedCurrent());
    assertEquals(
        List.of(CommandFlow.RENDER, CommandFlow.APPLY),
        new CommandFlow(facts, CommandFlow.Inputs.UNKNOWN, Activity.READY, Design.SAVED).next());
    var planned = new CommandFlow.Inputs("a".repeat(64), "b".repeat(64));
    assertEquals(planned, facts.planInputs());
    assertEquals(
        List.of(CommandFlow.RENDER, CommandFlow.APPLY),
        new CommandFlow(facts, planned, Activity.READY, Design.SAVED).next());
    // After a fetch the site uses another snapshot, and the same plan is no longer its plan.
    assertEquals(
        List.of(CommandFlow.PLAN),
        new CommandFlow(
                facts,
                new CommandFlow.Inputs("c".repeat(64), "b".repeat(64)),
                Activity.READY,
                Design.SAVED)
            .next());
    Files.writeString(site.resolve("site.ae"), "site changed {}\n");
    facts =
        CommandFlowFacts.read(
            site, List.of(Path.of("site.ae")), SiteArtifacts.read(site), remembered);
    assertEquals(Boolean.FALSE, facts.confirmedCurrent());
    assertEquals(
        List.of(CommandFlow.PLAN),
        new CommandFlow(facts, CommandFlow.Inputs.UNKNOWN, Activity.READY, Design.SAVED).next());
  }

  @Test
  void sameConfirmedIdRetainsRealRendersAndReceiptEvenWhenTheyPredateTheRun() throws Exception {
    var site = site();
    org.assemblyengine.studio.artifacts.RealRenderFixture.install(site);
    var receipt = Files.createDirectories(site.resolve("receipts/r-000000000001"));
    try (var input = getClass().getResourceAsStream("/contracts/receipt/live-gate4/receipt.json")) {
      assertNotNull(input);
      Files.copy(input, receipt.resolve("receipt.json"));
    }
    var entry = submit(new LocalCommandRuns(), site, PlanConfirmationTest::success);
    done(entry);
    // A newer unrelated folder must not hide the content-addressed plan just confirmed by ae.
    var other = Files.createDirectories(site.resolve(".ae/plans/p-ffffffffffffffff"));
    Files.writeString(other.resolve("manifest.json"), "{}");
    var facts =
        CommandFlowFacts.read(
            site, List.of(Path.of("site.ae")), SiteArtifacts.read(site), entry.planConfirmation());
    assertEquals(PLAN, facts.newestPlan());
    assertEquals(Boolean.TRUE, facts.confirmedCurrent());
    assertTrue(facts.applied());
    assertEquals(
        List.of(CommandFlow.RENDER),
        new CommandFlow(facts, CommandFlow.Inputs.UNKNOWN, Activity.READY, Design.SAVED).next());
  }

  @Test
  void successfulPlanCompletionRefreshesTheWorkspaceAndPersistsItsConfirmedDesign()
      throws Exception {
    var site = site();
    var preferences =
        new org.assemblyengine.studio.settings.StudioPreferences(
            directory.resolve("preferences/preferences.properties"));
    preferences.setSiteTrust(site, false);
    var engines = WorkspaceEngine.none();
    var mutations = new org.assemblyengine.studio.cli.MutationRuns();
    var runs = new LocalCommandRuns(mutations.ownership());
    var created = new java.util.concurrent.atomic.AtomicReference<WorkspaceView>();
    javax.swing.SwingUtilities.invokeAndWait(() -> {
      org.assemblyengine.studio.theme.StudioTheme.install(
          org.assemblyengine.studio.theme.Theme.DARK);
      created.set(
          new WorkspaceView(
              org.assemblyengine.studio.demo.DemoSite.openLocal(site),
              path -> {},
              theme -> {},
              null,
              preferences,
              mutations,
              runs,
              new SessionOperations(),
              LanguageStartup::forWorkspace,
              engines));
      engines.use(new org.assemblyengine.studio.cli.Engine(site.resolve("ae")));
    });
    var view = created.get();
    try {
      org.assemblyengine.studio.WorkspaceTestSupport.awaitLoaded(view);
      var advanced = new CountDownLatch(1);
      javax.swing.SwingUtilities.invokeAndWait(() -> {
        assertTrue(view.primaryCommand(CommandFlow.PLAN));
        view.onStateChanged(() -> {
          if (view.primaryCommand(CommandFlow.APPLY)) advanced.countDown();
        });
      });
      done(submit(runs, site, PlanConfirmationTest::success));
      assertTrue(advanced.await(10, TimeUnit.SECONDS), "Plan completion must advance the toolbar");
    } finally {
      javax.swing.SwingUtilities.invokeAndWait(view::dispose);
    }
    var remembered = SiteMemory.prepare(preferences.siteStatesDirectory(), site).saved().planned();
    assertNotNull(remembered);
    assertEquals(PLAN, remembered.planId());
    assertEquals(DesignFingerprint.read(site), remembered.designFingerprint());
  }

  @Test
  void editsDuringTheCommandAndRefusalsCannotConfirmTheDesign() throws Exception {
    var site = site();
    var changed =
        submit(
            new LocalCommandRuns(),
            site,
            () -> {
              Files.writeString(site.resolve("site.ae"), "site changed {}\n");
              return success();
            });
    done(changed);
    assertNull(changed.planConfirmation());
    var refused =
        submit(
            new LocalCommandRuns(),
            site,
            () ->
                new CommandReport(
                    "Refused",
                    "",
                    "",
                    ProcessRunner.Lifecycle.notLaunched(),
                    new CommandReport.Plan(new PlanEvents.Refused(List.of(), false))));
    done(refused);
    assertNull(refused.planConfirmation());
  }

  @Test
  void newAndRemovedDesignFilesChangeTheFingerprintButDateChangesDoNot() throws Exception {
    var site = site();
    var original = DesignFingerprint.read(site);
    Files.setLastModifiedTime(site.resolve("site.ae"), FileTime.from(Instant.EPOCH));
    assertEquals(original, DesignFingerprint.read(site));
    Files.writeString(site.resolve("road.ae"), "road {}\n");
    assertNotEquals(original, DesignFingerprint.read(site));
    Files.delete(site.resolve("road.ae"));
    assertEquals(original, DesignFingerprint.read(site));
  }
}
