package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.artifacts.PlanDesignInputs;
import org.assemblyengine.studio.artifacts.RealRenderFixture;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.PlanEvents;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandFlow.Activity;
import org.assemblyengine.studio.workspace.command.CommandFlow.Design;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.command.PlanDesignMatch;
import org.assemblyengine.studio.workspace.site.SiteDiskChange;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlanConfirmationTest {
  private static final String PLAN = "p-1ff8f4e3e445f169";
  private static final String DATA = "data/solved/grade.solved";
  private static final String SNAPSHOT = "a".repeat(64);
  private static final String REGISTRY = "b".repeat(64);
  @TempDir Path directory;

  private Path site() throws Exception {
    var site = Files.createDirectories(directory.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "site example {}\n");
    Files.createDirectories(site.resolve(".ae/manifests"));
    Files.createDirectories(site.resolve(".ae/registry"));
    Files.writeString(site.resolve(".ae/manifests/" + "a".repeat(64) + ".json"), "{}");
    Files.writeString(site.resolve(".ae/registry/" + "b".repeat(64) + ".json"), "{}");
    writeManifest(site, PLAN, SNAPSHOT, "c".repeat(64), null, Instant.EPOCH);
    return site.toRealPath();
  }

  static Path writeManifest(
      Path site, String id, String snapshot, String model, String data, Instant modified)
      throws Exception {
    var folder = Files.createDirectories(site.resolve(".ae/plans/" + id));
    var file = folder.resolve("manifest.json");
    var dependencies = data == null ? "" : "\"data_files\":[\"" + data + "\"],";
    var json =
        """
        {"blocking":false,%s"dimension":"minecraft:overworld","elements":[],"files":{"order.json":"sha256:%s","registry.json":"sha256:%s"},"info":{"engine":{"build":"sha256:%s"},"snapshot":"sha256:%s"},"model":"sha256:%s","plan_id":"%s","roles":{}}
        """;
    Files.writeString(
        file,
        json.formatted(dependencies, "d".repeat(64), REGISTRY, "e".repeat(64), snapshot, model, id)
            .stripTrailing());
    Files.setLastModifiedTime(file, FileTime.from(modified));
    return file;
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
        CommandTestHooks.recordedDates(site, null, runs, new MutationRuns(), List.of()).get(PLAN);
    assertEquals(Instant.ofEpochMilli(confirmation.createdAt()), date.time());
    assertTrue(CommandTestHooks.label(date).startsWith("Confirmed "));
    Files.setLastModifiedTime(
        site.resolve("site.ae"), FileTime.from(Instant.now().plusSeconds(30)));
    var facts =
        CommandTestHooks.readFacts(
            site, List.of(Path.of("site.ae")), SiteArtifacts.read(site), remembered);
    assertEquals(PlanDesignMatch.CONFIRMED, facts.design(PLAN));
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
        CommandTestHooks.readFacts(
            site, List.of(Path.of("site.ae")), SiteArtifacts.read(site), remembered);
    assertEquals(PlanDesignMatch.CHANGED, facts.design(PLAN));
    assertEquals(
        List.of(CommandFlow.PLAN),
        new CommandFlow(facts, CommandFlow.Inputs.UNKNOWN, Activity.READY, Design.SAVED).next());
  }

  @Test
  void sameConfirmedIdRetainsRealRendersAndReceiptEvenWhenTheyPredateTheRun() throws Exception {
    var site = site();
    RealRenderFixture.install(site);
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
        CommandTestHooks.readFacts(
            site, List.of(Path.of("site.ae")), SiteArtifacts.read(site), entry.planConfirmation());
    assertEquals(PLAN, facts.newestPlan());
    assertEquals(PlanDesignMatch.CONFIRMED, facts.design(PLAN));
    assertTrue(facts.applied());
    assertEquals(
        List.of(CommandFlow.RENDER),
        new CommandFlow(facts, CommandFlow.Inputs.UNKNOWN, Activity.READY, Design.SAVED).next());
  }

  @Test
  void successfulPlanCompletionRefreshesTheWorkspaceAndPersistsItsConfirmedDesign()
      throws Exception {
    var site = site();
    var data = data(site);
    var preferences =
        new StudioPreferences(directory.resolve("preferences/preferences.properties"));
    preferences.setSiteTrust(site, false);
    var mutations = new MutationRuns();
    var runs = new LocalCommandRuns(mutations.ownership());
    var view = openSyntheticWorkspace(site, preferences, mutations, runs);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      var advanced = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(view.primaryCommand(CommandFlow.PLAN));
        view.onStateChanged(() -> {
          if (view.primaryCommand(CommandFlow.APPLY)) advanced.countDown();
        });
      });
      done(submit(runs, site, PlanConfirmationTest::success));
      assertTrue(advanced.await(10, TimeUnit.SECONDS), "Plan completion must advance the toolbar");
      Files.writeString(data, "different data with no solver finding");
      SwingUtilities.invokeAndWait(view::refreshArtifacts);
      assertStaleWorkspace(view);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
    var remembered = SiteMemory.prepare(preferences.siteStatesDirectory(), site).saved().planned();
    assertNotNull(remembered);
    assertEquals(PLAN, remembered.planId());
    assertEquals(PlanDesignMatch.CHANGED, match(site, remembered));
    var reopened = openSyntheticWorkspace(site, preferences, mutations, runs);
    try {
      WorkspaceTestSupport.awaitLoaded(reopened);
      assertStaleWorkspace(reopened);
      Files.writeString(data, "original terrain");
      SwingUtilities.invokeAndWait(reopened::refreshArtifacts);
      SwingTestSignals.awaitState(
          () -> PLAN.equals(reopened.currentDesignPlan().id()),
          "restored design to match the plan");
    } finally {
      SwingUtilities.invokeAndWait(reopened::dispose);
    }
  }

  @Test
  void unrelatedWritesKeepTheMatchAndAFailedRereadCannotRestoreIt() throws Exception {
    var site = site();
    data(site);
    var store = Files.createDirectories(site.resolve("data/stores/terrain")).resolve("ground");
    var preferences =
        new StudioPreferences(directory.resolve("preferences/preferences.properties"));
    preferences.setSiteTrust(site, false);
    var mutations = new MutationRuns();
    var runs = new LocalCommandRuns(mutations.ownership());
    var entry = submit(runs, site, PlanConfirmationTest::success);
    done(entry);
    SiteStateStore.open(preferences.siteStatesDirectory(), site)
        .save(SiteState.empty().withPlanned(entry.planConfirmation()));
    var view = openSyntheticWorkspace(site, preferences, mutations, runs);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      SwingTestSignals.awaitState(
          () -> PLAN.equals(view.currentDesignPlan().id()), "the saved confirmation");
      SwingUtilities.invokeAndWait(view::stopWatchingSiteForTest);
      Files.writeString(store, "not referenced in the manifest");
      SwingUtilities.invokeAndWait(() -> {
        view.reviewedSiteChanged(new SiteDiskChange.Written(List.of(store)));
        assertEquals(PlanDesignMatch.CONFIRMED.note(), displayedDesignNote(view));
        assertEquals(PLAN, view.currentDesignPlan().id());
      });

      var lock = site.resolve("ae.lock");
      Files.writeString(lock, "{}");
      SwingUtilities.invokeAndWait(() -> {
        view.fileDiscoveryForTest(
            () -> {
              throw new UncheckedIOException(new IOException("Site listing unavailable"));
            },
            () -> {});
        view.reviewedSiteChanged(new SiteDiskChange.Recheck(List.of(lock)));
        assertEquals(PlanDesignMatch.CHECKING.note(), displayedDesignNote(view));
        assertEquals(PlanDesignMatch.CHECKING.note(), view.currentDesignPlan().text());
        assertNull(view.currentDesignPlan().id());
      });
      SwingTestSignals.awaitState(
          () -> PlanDesignMatch.UNKNOWN.note().equals(displayedDesignNote(view)),
          "the failed catalog to leave the plan unchecked");
      assertNull(SwingTestSignals.onEdt(() -> view.currentDesignPlan().id()));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static String displayedDesignNote(WorkspaceView view) {
    return ((JTextComponent) ExtensionUiFixture.named(view.planPane(), "selectedPlanDesign"))
        .getText();
  }

  private static WorkspaceView openSyntheticWorkspace(
      Path site, StudioPreferences preferences, MutationRuns mutations, LocalCommandRuns runs)
      throws Exception {
    return SwingTestSignals.onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      return WorkspaceView.of(DemoSite.openLocal(site))
          .changeTheme(theme -> {})
          .preferences(preferences)
          .mutationRuns(mutations)
          .commandRuns(runs)
          .engine(WorkspaceEngine.fixed(new Engine(site.resolve("ae"))))
          .build();
    });
  }

  private static void assertStaleWorkspace(WorkspaceView view) throws Exception {
    SwingTestSignals.awaitState(
        () ->
            view.primaryCommand(CommandFlow.PLAN)
                && PlanDesignMatch.CHANGED.note().equals(view.planOutOfDateSentence(PLAN)),
        "the referenced data change to make Create plan the current-design step");
    SwingTestSignals.onEdt(() -> {
      var design = view.currentDesignPlan();
      assertNull(design.id());
      assertEquals(CommandFlow.PLAN, design.nextAction());
      assertTrue(design.text().startsWith(PlanDesignMatch.CHANGED.note()), design.text());
      return null;
    });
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
    assertNotNull(changed.planConfirmation());
    assertNull(changed.planConfirmation().designFingerprint());
    assertEquals(PlanDesignMatch.UNCONFIRMED, match(site, changed.planConfirmation()));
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
    var original = CommandTestHooks.designFingerprint(site);
    Files.setLastModifiedTime(site.resolve("site.ae"), FileTime.from(Instant.EPOCH));
    assertEquals(original, CommandTestHooks.designFingerprint(site));
    Files.writeString(site.resolve("road.ae"), "road {}\n");
    assertNotEquals(original, CommandTestHooks.designFingerprint(site));
    Files.delete(site.resolve("road.ae"));
    assertEquals(original, CommandTestHooks.designFingerprint(site));
  }

  @Test
  void exactlyTheManifestDependenciesParticipateInTheSavedIdentity() throws Exception {
    var site = site();
    var data = data(site);
    var store = Files.createDirectories(site.resolve("data/stores/terrain")).resolve("ground");
    Files.writeString(store, "independent store");
    var entry = submit(new LocalCommandRuns(), site, PlanConfirmationTest::success);
    done(entry);
    var saved = entry.planConfirmation();
    assertEquals(PlanDesignMatch.CONFIRMED, match(site, saved));
    var date = Files.getLastModifiedTime(data);
    Files.writeString(store, "new store bytes");
    assertEquals(PlanDesignMatch.CONFIRMED, match(site, saved));

    Files.writeString(data, "new terrain");
    Files.setLastModifiedTime(data, date);
    assertEquals(PlanDesignMatch.CHANGED, match(site, saved));
    Files.delete(data);
    assertEquals(PlanDesignMatch.CHANGED, match(site, saved));
    Files.createDirectory(data);
    assertEquals(PlanDesignMatch.UNREADABLE, match(site, saved));
    Files.delete(data);
    Files.writeString(data, "original terrain");
    assertEquals(PlanDesignMatch.CONFIRMED, match(site, saved));

    var states = SiteStateStore.open(directory.resolve("state"), site);
    states.save(SiteState.empty().withPlanned(saved));
    assertEquals(PlanDesignMatch.CONFIRMED, match(site, states.load().planned()));
  }

  @Test
  void aDependencyFirstNamedByTheResultMustPredateLaunch() throws Exception {
    var site = site();
    var data = data(site);
    var oldDate = Files.getLastModifiedTime(data);
    var entry =
        submit(
            new LocalCommandRuns(),
            site,
            () -> {
              Files.writeString(data, "changed while planning");
              Files.setLastModifiedTime(data, oldDate);
              return success();
            });
    done(entry);
    var saved = entry.planConfirmation();
    assertNotNull(saved);
    assertNull(saved.designFingerprint());
    assertEquals(PlanDesignMatch.UNCONFIRMED, match(site, saved));
    var store = SiteStateStore.open(directory.resolve("state"), site);
    store.save(SiteState.empty().withPlanned(saved));
    assertEquals(saved, store.load().planned());
  }

  @Test
  void aPriorVerifiedManifestEnablesPreAndPostIdentityWithoutChangeTime() throws Exception {
    var site = site();
    var first = CommandTestHooks.prepareDesign(site, null);
    var data = data(site);
    var manifest = PlanDesignInputs.read(site, PLAN);
    assertNull(
        first.settle(site, manifest), "The first run only learns the dependency afterwards.");

    var previous =
        new SiteState.Planned(PLAN, null, 1L, SNAPSHOT, REGISTRY, manifest.manifestFingerprint());
    var second = CommandTestHooks.prepareDesign(site, previous);
    assertEquals(
        CommandTestHooks.designFingerprint(site, List.of(Path.of("site.ae")), manifest),
        second.settle(site, manifest));
    var reopened = CommandTestHooks.prepareDesign(site, null);
    assertNotNull(
        reopened.settle(site, manifest), "The saved manifest can supply paths after reopen.");

    var date = Files.getLastModifiedTime(data);
    Files.writeString(data, "changed terrain");
    Files.setLastModifiedTime(data, date);
    assertNull(
        second.settle(site, manifest), "Preserving the timestamp cannot hide changed bytes.");
  }

  @Test
  void aChangeTimeTickMustEndBeforeLaunch() {
    var second = Instant.parse("2026-10-01T00:00:00Z");
    var coarse = FileTime.from(second);
    assertFalse(CommandTestHooks.designPredates(coarse, second.plusMillis(999)));
    assertFalse(CommandTestHooks.designPredates(coarse, second.plusSeconds(1)));
    assertTrue(CommandTestHooks.designPredates(coarse, second.plusSeconds(1).plusNanos(1)));
    var milli = second.plusMillis(123);
    assertFalse(CommandTestHooks.designPredates(FileTime.from(milli), milli.plusNanos(500_000)));
    assertTrue(CommandTestHooks.designPredates(FileTime.from(milli), milli.plusMillis(2)));
  }

  @Test
  void aReusedIdNeedsTheSameManifestGenerationForSavedConfirmation() throws Exception {
    var site = site();
    var now = Instant.now().plusSeconds(10);
    var manifest = writeManifest(site, PLAN, SNAPSHOT, "c".repeat(64), null, now);
    var entry = submit(new LocalCommandRuns(), site, PlanConfirmationTest::success);
    done(entry);
    var saved = entry.planConfirmation();
    String otherSnapshot = "e".repeat(64);
    writeManifest(site, PLAN, otherSnapshot, "c".repeat(64), null, now);
    var facts = facts(site, saved);
    assertEquals(PlanDesignMatch.DATES, facts.design(PLAN));
    assertEquals(otherSnapshot, facts.planInputs().snapshot());

    // The time stays the same. Restoring the exact generation restores its confirmation.
    writeManifest(site, PLAN, SNAPSHOT, "c".repeat(64), null, now);
    assertEquals(FileTime.from(now), Files.getLastModifiedTime(manifest));
    assertEquals(PlanDesignMatch.CONFIRMED, match(site, saved));
  }

  @Test
  void legacySourceHashesLeaveReferencedDataToDateEvidence() throws Exception {
    var site = site();
    var data = data(site);
    var time = Instant.now().plusSeconds(10);
    var legacy =
        new SiteState.Planned(PLAN, CommandTestHooks.designFingerprint(site), time.toEpochMilli());
    assertEquals(PlanDesignMatch.DATES, match(site, legacy));
    Files.setLastModifiedTime(data, FileTime.from(time.plusSeconds(1)));
    assertEquals(PlanDesignMatch.NEWER_FILES, match(site, legacy));
  }

  @Test
  void badDependencyPathsAffectOnlyThePlanThatNamesThem() throws Exception {
    var site = site();
    var entry = submit(new LocalCommandRuns(), site, PlanConfirmationTest::success);
    done(entry);
    String bad = "p-0000000000000002";
    String unavailable = "p-0000000000000003";
    Files.createDirectories(site.resolve("data"));
    writeManifest(site, bad, SNAPSHOT, "c".repeat(64), "data/../elsewhere", Instant.EPOCH);
    writeManifest(
        site, unavailable, SNAPSHOT, "c".repeat(64), "data/" + "x".repeat(1_024), Instant.EPOCH);
    var matches = facts(site, entry.planConfirmation());
    assertEquals(PlanDesignMatch.CONFIRMED, matches.design(PLAN));
    assertEquals(PlanDesignMatch.UNKNOWN, matches.design(bad));
    // A schema-valid name can still be unusable on the host filesystem.
    assertEquals(PlanDesignMatch.UNREADABLE, matches.design(unavailable));
  }

  @Test
  void aNewManifestCanDropAFormerDependency() throws Exception {
    var site = site();
    var data = data(site);
    var original = submit(new LocalCommandRuns(), site, PlanConfirmationTest::success);
    done(original);
    assertEquals(PlanDesignMatch.CONFIRMED, match(site, original.planConfirmation()));
    var source = site.resolve("site.ae");
    Files.writeString(source, "site without_reference {}\n");
    Files.delete(data);
    var updated =
        submit(
            new LocalCommandRuns(),
            site,
            () -> {
              writeManifest(site, PLAN, SNAPSHOT, "f".repeat(64), null, Instant.EPOCH);
              return success();
            });
    done(updated);
    assertEquals(List.of(), PlanDesignInputs.read(site, PLAN).dataFiles());
    assertEquals(PlanDesignMatch.CONFIRMED, match(site, updated.planConfirmation()));
    Files.writeString(data, "rebuilt independently");
    assertEquals(PlanDesignMatch.CONFIRMED, match(site, updated.planConfirmation()));
    Files.writeString(source, "site example {}\n");
    assertEquals(PlanDesignMatch.CHANGED, match(site, updated.planConfirmation()));
  }

  private static Path data(Path site) throws Exception {
    var file = site.resolve(DATA);
    Files.createDirectories(file.getParent());
    Files.writeString(file, "original terrain");
    writeManifest(site, PLAN, SNAPSHOT, "c".repeat(64), DATA, Instant.EPOCH);
    return file;
  }

  private static PlanDesignMatch match(Path site, SiteState.Planned saved) throws Exception {
    return facts(site, saved).design(PLAN);
  }

  private static CommandFlow.Facts facts(Path site, SiteState.Planned saved) throws Exception {
    return CommandTestHooks.readFacts(
        site, List.of(Path.of("site.ae")), SiteArtifacts.read(site), saved);
  }
}
