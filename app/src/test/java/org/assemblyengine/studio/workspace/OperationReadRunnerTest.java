package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.WorkspaceTestSupport.awaitLoaded;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.worldchange.StagedReviewControls.button;
import static org.assemblyengine.studio.workspace.worldchange.StagedReviewControls.text;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.ManualEngineTimer;
import org.assemblyengine.studio.cli.CheckEvents;
import org.assemblyengine.studio.cli.CheckEvidence;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.FetchWorld;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationReview.ReadTarget;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.cli.SiteCommandOwnership;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.assemblyengine.studio.lifecycle.QuitCoordinator;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.serve.RollbackComparison.Receipt;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.DocumentDialogs.VerificationClose;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.command.StoredInputs;
import org.assemblyengine.studio.workspace.plan.PlanTestHooks;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Phase;
import org.assemblyengine.studio.workspace.worldchange.OperationReadRunner;
import org.assemblyengine.studio.workspace.worldchange.OperationVerificationCommand;
import org.assemblyengine.studio.workspace.worldchange.PendingOperationStore;
import org.assemblyengine.studio.workspace.worldchange.SiteOperationVerification;
import org.assemblyengine.studio.workspace.worldchange.StagedOperationFixture;
import org.assemblyengine.studio.workspace.worldchange.WorldChangeTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

final class OperationReadRunnerTest {
  private static final String SNAPSHOT = "a".repeat(64);
  private static final String REGISTRY = "b".repeat(64);
  private static final String STAGED_TILE = "c".repeat(64);
  private static final String PRIOR_SNAPSHOT = "1".repeat(64);
  private static final String PRIOR_REGISTRY = "2".repeat(64);
  private static final String REQUEST = "sha256:" + "d".repeat(64);
  private static final String PLAN = "p-1122334455667788";
  private static final String DIMENSION = "minecraft:overworld";
  private static final String VERIFY = "operation.verify";
  private static final String SAVE_FAILURE = "couldn’t save verification progress";
  private static final String LOCAL_RETRY = "status.retry";
  private static final String ORIGINAL = "r-000000000001", REVERSAL = "r-000000000002";

  @Test
  void publishesThePairOnlyOnceAfterRetryingJustTheMissingRegistry(@TempDir Path folder)
      throws Exception {
    var fixture = install(folder);
    var site = fixture.site();
    var reads = fixture.reads();
    var commands = new LocalCommandRuns();
    var published = new ArrayList<List<String>>();
    var runner =
        new OperationReadRunner(
            commands,
            (snapshot, registry) -> published.add(List.of(snapshot, registry)),
            new UnavailableLanguageServer());

    var partial = read(runner, reads, null);
    assertEquals(new WorldChangeTestHooks.Read(SNAPSHOT, false, null), partial);
    assertEquals(1, commands.history(site, "fetchWorld").size());
    assertTrue(commands.manualFetchesForCanonical(site).isEmpty());
    assertTrue(published.isEmpty());

    Files.createFile(site.resolve("ready"));
    var complete = read(runner, reads, partial.snapshot());
    assertEquals(new WorldChangeTestHooks.Read(SNAPSHOT, true, REGISTRY), complete);
    SwingUtilities.invokeAndWait(() -> WorldChangeTestHooks.publishRead(runner, complete));
    assertEquals(List.of(List.of(SNAPSHOT, REGISTRY)), published);
    assertEquals(
        List.of("snapshot", "registry", "registry"), Files.readAllLines(site.resolve("calls")));
  }

  @ParameterizedTest
  @CsvSource({
    "CHECK_FAILED, true",
    "VERIFYING, true",
    "INCOMPLETE, true",
    "READ_FAILED, false",
    "REFRESHING, false"
  })
  void aLegacyApplyKeepsSavedEvidenceWithoutRetryingTheOldExecutable(
      Phase phase, boolean comparedReceipt, @TempDir Path folder) throws Exception {
    var site = Files.createDirectory(folder.toRealPath().resolve("site"));
    var fixture =
        new Fixture(new Engine(folder.resolve("old-ae")), site, folder.resolve("servers.json"));
    var unchecked = List.of("r-000000000003", "r-000000000004");
    var differences = comparedReceipt ? List.of(ORIGINAL) : List.<String>of();
    var operation =
        WorldChangeTestHooks.operation(
            true,
            "main",
            fixture.reads(),
            List.of(ORIGINAL, unchecked.getFirst(), unchecked.getLast()),
            fixture.engine().executable(),
            site,
            PLAN,
            REGISTRY,
            null);
    var file = PendingOperationStore.file(folder.resolve("prefs"), site, "site");
    var storage = new PendingOperationStore(file, site);
    storage
        .save(WorldChangeTestHooks.state(operation, phase, SNAPSHOT, unchecked, differences, ""))
        .get(5, TimeUnit.SECONDS);
    var legacy = readCheckpoint(file, site);
    assertNotNull(legacy);
    assertNull(legacy.operation().target());
    var launches = new AtomicInteger();
    var commands = new LocalCommandRuns();
    var reopened = applyVerification(site, storage, applyRunner(commands, operation, launches));

    SwingUtilities.invokeAndWait(reopened::restorePending);
    awaitState(() -> WorldChangeTestHooks.state(reopened) != null, "legacy Apply checkpoint");
    var restored = onEdt(() -> WorldChangeTestHooks.state(reopened));
    var command =
        new OperationVerificationCommand(
            reopened, true, text -> fail("The saved check must not ask to read the world"));
    SwingUtilities.invokeAndWait(() -> {
      WorldChangeTestHooks.run(command, null);
      WorldChangeTestHooks.resume(reopened, restored);
    });

    assertEquals(0, launches.get(), "The saved path alone cannot authorize a receipt check");
    assertTrue(commands.history(site, "checkEvidence").isEmpty());
    assertTrue(commands.history(site, "fetchWorld").isEmpty());
    assertTrue(commands.history(site, "fetchRegistry").isEmpty());
    assertEquals(restored, onEdt(() -> WorldChangeTestHooks.state(reopened)));
    var guidance = onEdt(() -> WorldChangeTestHooks.unavailableReason(command));
    assertEquals(restored.text(), guidance);
    assertTrue(guidance.startsWith("Open Check applied change against world."));
    assertTrue(guidance.contains(SNAPSHOT));
    for (var receipt : unchecked) assertTrue(guidance.contains(receipt));
    var saved = readCheckpoint(file, site);
    assertNotNull(saved);
    assertEquals(Phase.INCOMPLETE, saved.phase());
    assertEquals(legacy.operation(), saved.operation());
    assertEquals(SNAPSHOT, saved.snapshot());
    assertEquals(unchecked, saved.unchecked());
    assertEquals(differences, saved.differences());
    SwingUtilities.invokeAndWait(reopened::close);
  }

  @Test
  void theQueueRefusesAnUnreviewedFollowThroughCheck(@TempDir Path site) throws Exception {
    var commands = new LocalCommandRuns();
    var adapters = new AtomicInteger();
    var runner =
        WorldChangeTestHooks.readRunner(
            commands,
            (snapshot, registry) -> {},
            new UnavailableLanguageServer(),
            () -> {
              adapters.incrementAndGet();
              throw new IllegalStateException("A refused check has no process adapter");
            });
    var check = CheckEvidence.invocation(site.resolve("old-ae"), site, ORIGINAL, SNAPSHOT);
    var result = new CompletableFuture<CheckEvents.Result>();
    SwingUtilities.invokeAndWait(() -> runner.check(check, result::complete));

    assertNull(result.get(5, TimeUnit.SECONDS));
    assertEquals(0, adapters.get());
    assertCheckRefused(commands, site, "no reviewed engine");
  }

  @Test
  void reopenedApplyChecksSavedEvidenceOnlyWithTheReviewedEngine(@TempDir Path folder)
      throws Exception {
    var fixture = install(folder);
    var site = fixture.site();
    Files.createFile(site.resolve("ready"));
    var operation = fixture.apply();
    var executable = operation.executable();
    String reviewedEngine = Files.readString(executable);
    var file = PendingOperationStore.file(folder.resolve("prefs"), site, "site");
    var storage = new PendingOperationStore(file, site);
    var launches = new AtomicInteger();
    var ownership = new SiteCommandOwnership();
    var commands = new LocalCommandRuns(ownership);
    var runner = applyRunner(commands, operation, launches);

    var first = applyVerification(site, storage, runner);
    SwingUtilities.invokeAndWait(() -> first.completed(operation, true, 1));
    awaitState(
        () -> WorldChangeTestHooks.state(first).phase() == Phase.CHECK_FAILED,
        "initial check failure");
    assertPendingApply(file, operation);
    assertEquals(1, launches.get());
    assertEquals(
        operation.target(),
        commands.history(site, "checkEvidence").getFirst().invocation.readTarget());
    SwingUtilities.invokeAndWait(first::close);

    Files.writeString(executable, "#!/bin/sh\n# Replacement engine\n");
    Files.delete(fixture.config());
    var reopened = applyVerification(site, storage, runner);
    SwingUtilities.invokeAndWait(reopened::restorePending);
    awaitState(() -> WorldChangeTestHooks.state(reopened) != null, "restored Apply checkpoint");
    assertEquals(1, launches.get(), "Opening a site must not retry a check");
    retryApplyCheck(reopened);
    assertEquals(Phase.CHECK_FAILED, onEdt(() -> WorldChangeTestHooks.state(reopened)).phase());
    assertEquals(1, launches.get(), "The replacement engine must not be launched");
    assertPendingApply(file, operation);
    assertCheckRefused(commands, site, "reviewed engine has changed");

    Files.writeString(executable, reviewedEngine);
    assertEquals(1, launches.get(), "Restoring the engine must not retry a check");
    var unavailable = executable.resolveSibling("ae-unavailable");
    var stopHidingEngine =
        ownership.onChange(
            site,
            () -> {
              if (ownership.blocked(site))
                assertDoesNotThrow(() -> Files.move(executable, unavailable));
            });
    try {
      retryApplyCheck(reopened);
      assertEquals(1, launches.get(), "Engine access must be verified under the site lease");
      assertPendingApply(file, operation);
      assertCheckRefused(commands, site, "couldn’t access the reviewed engine");
    } finally {
      stopHidingEngine.run();
    }

    Files.move(unavailable, executable);
    retryApplyCheck(reopened);
    assertEquals(Phase.MATCH, onEdt(() -> WorldChangeTestHooks.state(reopened)).phase());
    assertEquals(2, launches.get());
    assertEquals(List.of("snapshot", "registry"), Files.readAllLines(site.resolve("calls")));
    assertNull(readCheckpoint(file, site));
    SwingUtilities.invokeAndWait(reopened::close);
  }

  private static void assertCheckRefused(LocalCommandRuns commands, Path site, String reason) {
    var report = commands.history(site, "checkEvidence").getLast().report();
    assertEquals(ProcessRunner.Launch.NOT_LAUNCHED, report.lifecycle().launch());
    assertTrue(report.summary().contains(reason), report.summary());
  }

  private static OperationReadRunner applyRunner(
      LocalCommandRuns commands, Operation operation, AtomicInteger launches) {
    return WorldChangeTestHooks.readRunner(
        commands,
        (snapshot, registry) -> {},
        new UnavailableLanguageServer(),
        () ->
            new LocalCommandPanel.Run() {
              @Override
              public CommandReport run(Invocation invocation) {
                if (launches.incrementAndGet() == 1)
                  return new CommandReport("Check did not finish.", "", "");
                return new CommandReport(
                    "Receipt matches snapshot.",
                    "",
                    "",
                    ProcessRunner.Lifecycle.notLaunched(),
                    new CommandReport.Check(new CheckEvents.Landed(operation.plan(), null, null)));
              }

              @Override
              public void cancel() {}
            });
  }

  private static SiteOperationVerification applyVerification(
      Path site, PendingOperationStore storage, OperationReadRunner runner) {
    return new SiteOperationVerification(
        site, runner, storage, state -> {}, ignored -> {}, () -> {});
  }

  private static void retryApplyCheck(SiteOperationVerification verification) throws Exception {
    SwingUtilities.invokeAndWait(
        () -> WorldChangeTestHooks.resume(verification, WorldChangeTestHooks.state(verification)));
    awaitState(
        () -> WorldChangeTestHooks.state(verification).phase() != Phase.VERIFYING,
        "receipt check settled");
  }

  private static void assertPendingApply(Path file, Operation operation) throws Exception {
    var saved = readCheckpoint(file, operation.site());
    assertNotNull(saved);
    assertEquals(operation, saved.operation());
    assertEquals(Phase.CHECK_FAILED, saved.phase());
    assertEquals(SNAPSHOT, saved.snapshot());
    assertEquals(operation.receipts(), saved.unchecked());
  }

  @ParameterizedTest
  @CsvSource({"true, false", "false, false", "true, true"})
  void reopenedWorkspacePublishesOnlyAfterTheBlockListRetry(
      boolean priorSnapshot, boolean pinnedWhilePending, @TempDir Path folder) throws Exception {
    var fixture = installWorkspaceFixture(folder);
    var site = fixture.site();
    Files.writeString(site.resolve("comparison-mode"), "compared");
    var clock = new ManualEngineTimer();
    var preferences = trustedPreferences(folder, site);
    var originalSnapshot = priorSnapshot ? PRIOR_SNAPSHOT : null;
    if (priorSnapshot) storePriorInput(site, "snapshots", PRIOR_SNAPSHOT);
    storePriorInput(site, "registry", PRIOR_REGISTRY);
    var original = DemoSite.openLocal(site, clock.timers());
    var first = openWorkspace(original, fixture.engine(), preferences);
    try {
      assertContext(original.lsp(), originalSnapshot, PRIOR_REGISTRY);
      leaveBlockListPending(fixture, preferences, first);
      assertContext(original.lsp(), originalSnapshot, PRIOR_REGISTRY);
      assertTrue(
          preferences.siteContext(site).isEmpty(), "Startup must choose inputs without a pin");
      var staged = CommandTestHooks.newestSnapshot(StoredInputs.list(site)).orElseThrow();
      assertEquals(SNAPSHOT, staged.digest());
      assertTrue(Files.isRegularFile(site.resolve(".ae/snapshots/" + STAGED_TILE + ".json")));
      if (pinnedWhilePending) {
        SwingUtilities.invokeAndWait(() -> first.chooseSnapshot(staged));
        awaitState(
            () ->
                preferences
                    .siteContext(site)
                    .filter(choice -> SNAPSHOT.equals(choice.snapshot()))
                    .isPresent(),
            "remembered explicit choice of the staged snapshot");
      }
    } finally {
      closeWorkspace(first);
    }

    Files.delete(site.resolve("context-calls"));
    var local = DemoSite.openLocal(site, clock.timers());
    var reopened =
        openWorkspace(
            local,
            fixture.engine(),
            new StudioPreferences(folder.resolve("prefs/preferences.properties")));
    try {
      assertReopenedBlockListRetry(
          fixture, reopened, local.lsp(), pinnedWhilePending ? SNAPSHOT : originalSnapshot);
    } finally {
      closeWorkspace(reopened);
    }
  }

  private static void leaveBlockListPending(
      Fixture fixture, StudioPreferences preferences, WorkspaceView first) throws Exception {
    var site = fixture.site();
    var operation = fixture.operation();
    var pending = checkpointFile(preferences, site);
    var config = fixture.config();
    var offline = config.resolveSibling("servers-offline.json");
    SwingUtilities.invokeAndWait(() -> first.operationCompleted(operation, true, 1));
    awaitState(
        () -> first.statusBar().message().contains("Retry the block list read."), "saved snapshot");
    var partial = readCheckpoint(pending, site);
    assertNotNull(partial);
    assertEquals(SNAPSHOT, partial.snapshot());
    Files.move(config, offline);
    try {
      Files.createFile(site.resolve("ready"));
      confirmBlockList(first, operation);
      awaitState(
          () -> first.statusBar().message().startsWith("Rolled back on main."),
          "refusal while the reviewed file is unavailable");
      assertEquals(List.of("snapshot", "registry"), Files.readAllLines(site.resolve("calls")));
      assertFalse(Files.exists(site.resolve("comparison-calls")));
      var saved = readCheckpoint(pending, site);
      assertNotNull(saved, "The refusal must leave the saved retry on disk");
      assertEquals(Phase.READ_FAILED, saved.phase());
      assertEquals(SNAPSHOT, saved.snapshot());
      assertEquals(operation, saved.operation());
      assertTrue(
          onEdt(() -> first.statusBar().message())
              .contains("couldn’t access the reviewed engine, site folder or servers file"));
    } finally {
      Files.move(offline, config);
    }
  }

  private static void assertReopenedBlockListRetry(
      Fixture fixture, WorkspaceView reopened, LanguageServer server, String snapshotBeforeRetry)
      throws Exception {
    var site = fixture.site();
    var operation = fixture.operation();
    var calls = site.resolve("calls");
    var contextLog = site.resolve("context-calls");
    var original =
        snapshotBeforeRetry == null
            ? Map.of("registry", PRIOR_REGISTRY)
            : Map.of("snapshot", snapshotBeforeRetry, "registry", PRIOR_REGISTRY);
    awaitState(
        () -> reopened.statusBar().message().contains("Snapshot refresh is pending."),
        "restored retry");
    assertContext(server, snapshotBeforeRetry, PRIOR_REGISTRY);
    assertSnapshotShown(reopened, snapshotBeforeRetry);
    assertEquals(List.of(original), readCalls(contextLog));
    assertEquals(List.of("snapshot", "registry"), Files.readAllLines(calls));
    assertFalse(Files.exists(site.resolve("comparison-calls")));

    confirmBlockList(reopened, operation);
    awaitState(
        () -> reopened.statusBar().message().contains("1 of 2 compared rollback positions differ"),
        "completed comparison");
    assertContext(server, SNAPSHOT, REGISTRY);
    var replacement =
        SNAPSHOT.equals(snapshotBeforeRetry)
            ? Map.of("registry", REGISTRY)
            : Map.of("snapshot", SNAPSHOT, "registry", REGISTRY);
    assertEquals(List.of(original, replacement), readCalls(contextLog));
    assertEquals(List.of("snapshot", "registry", "registry"), Files.readAllLines(calls));
    assertEquals(
        List.of(operation.reads().getLast().withReadTarget(operation.target())),
        reopened.commandRuns().history(site, "fetchRegistry").getFirst().invocations);
    assertEquals(List.of(expectedQuery()), comparisonCalls(site));
  }

  @Test
  void aReopenedApplyShowsTheRefreshAndRetriesOnlyTheMissingCheckAfterAFetch(@TempDir Path folder)
      throws Exception {
    var fixture = new StagedOperationFixture(folder);
    fixture.comparisonReply(Map.of());
    var baseline = fixture.saveOriginalSnapshot().digest();
    var refresh = fixture.allowRefreshAfterApply().manifestDigest();
    var preferences = trustedPreferences(folder, fixture.site);
    preferences.setServerSelection(fixture.config, StagedOperationFixture.SERVER);
    var engine = fixture.engines.current().orElseThrow();
    var clock = new ManualEngineTimer();
    var operation = completedStagedApply(fixture, engine, baseline);
    var checkpoint = checkpointFile(preferences, fixture.site);
    var first =
        openWorkspace(DemoSite.openLocal(fixture.site, clock.timers()), engine, preferences);
    try {
      assertSnapshotShown(first, baseline);
      finishCheck(fixture, StagedOperationFixture.FIRST, refresh);
      var receipt = StagedOperationFixture.SECOND;
      // A Check can start and still leave no verdict before the site closes.
      Files.writeString(fixture.root.resolve(receipt + ".check"), checkStarted(receipt, refresh));
      SwingUtilities.invokeAndWait(() -> first.operationCompleted(operation, true, 1));
      awaitState(
          () -> first.statusBar().message().contains("1 of 2 applied changes were not checked"),
          "one missing Check result");
      assertSnapshotShown(first, refresh);
      assertMissingReceipt(checkpoint, operation, refresh);
      var report = first.commandRuns().history(fixture.site, "checkEvidence").getLast().report();
      var observation = assertInstanceOf(CommandReport.Check.class, report.observation());
      assertEquals(
          new CheckEvents.Invalid("expected start and terminal event"), observation.result());
      assertTrue(
          attemptClose(first, ClosePath.SITE_REPLACEMENT, state -> fail("Verification was saved."))
              .get(5, TimeUnit.SECONDS),
          "The site should close with the Check pending");
    } finally {
      closeWorkspace(first);
    }

    var calls = fixture.arguments();
    var restoredPreferences = new StudioPreferences(folder.resolve("prefs/preferences.properties"));
    var reopened =
        openWorkspace(
            DemoSite.openLocal(fixture.site, clock.timers()), engine, restoredPreferences);
    try {
      awaitState(
          () -> reopened.statusBar().message().contains("Verification is pending."),
          "restored Apply verification");
      assertSnapshotShown(reopened, refresh);
      assertEquals(calls, fixture.arguments(), "Reopening should leave the Check pending");

      var later = fixture.allowRefresh().manifestDigest();
      fetchFromWorkspace(reopened, fixture, restoredPreferences);
      assertSnapshotShown(reopened, later);
      // A manual fetch changes the displayed world while the checkpoint keeps the reviewed
      // evidence.
      assertMissingReceipt(checkpoint, operation, refresh);
      retryMissingReceipt(reopened, fixture, refresh, calls);
      assertSnapshotShown(reopened, later);
      assertNull(readCheckpoint(checkpoint, fixture.site));
    } finally {
      closeWorkspace(reopened);
    }
  }

  private static Operation completedStagedApply(
      StagedOperationFixture fixture, Engine engine, String baseline) throws Exception {
    return WorldChangeTestHooks.operation(
        true,
        StagedOperationFixture.SERVER,
        FetchWorld.invocations(
            engine,
            fixture.site,
            fixture.config,
            StagedOperationFixture.SERVER,
            DIMENSION,
            "0,0,1,1"),
        List.of(StagedOperationFixture.FIRST, StagedOperationFixture.SECOND),
        engine.executable(),
        fixture.site,
        PLAN,
        baseline,
        new ReadTarget(digest(engine.executable()), digest(fixture.config)));
  }

  private static String checkStarted(String receipt, String snapshot) {
    return """
    {"event":"started","command":"check","receipt_id":"%s","snapshot":"%s"}
    """
        .formatted(receipt, snapshot);
  }

  private static void finishCheck(StagedOperationFixture fixture, String receipt, String snapshot)
      throws IOException {
    Files.writeString(
        fixture.root.resolve(receipt + ".check"),
        checkStarted(receipt, snapshot)
            + """
            {"event":"finished","receipt_id":"%s","plan_id":"%s","verdict":"landed","not_checked":[]}
            """
                .formatted(receipt, PLAN));
  }

  private static void assertMissingReceipt(Path file, Operation operation, String refresh)
      throws Exception {
    var saved = readCheckpoint(file, operation.site());
    assertNotNull(saved);
    assertEquals(Phase.CHECK_FAILED, saved.phase());
    assertEquals(operation, saved.operation(), "The original review and baseline must survive");
    assertEquals(refresh, saved.snapshot(), "The Check uses the operation's own refresh");
    assertEquals(List.of(StagedOperationFixture.SECOND), saved.unchecked());
  }

  private static void fetchFromWorkspace(
      WorkspaceView view, StagedOperationFixture fixture, StudioPreferences preferences)
      throws Exception {
    var defaults = new CompletableFuture<CommandDefaults>();
    SwingUtilities.invokeAndWait(() -> {
      view.siteMemory()
          .update(state -> state.withRegion(new SiteState.Region(DIMENSION, 0, 0, 1, 1)));
      view.configureLocalCommand((form, choices) -> {
        assertEquals(CommandForm.FETCH, form);
        defaults.complete(choices);
      });
      view.run("server.fetch-world");
    });
    var choices = defaults.get(5, TimeUnit.SECONDS);
    var panel =
        onEdt(() -> {
          var fetch =
              PlanTestHooks.fetchWorldPanel(
                  fixture.site, preferences, () -> {}, OperationReadRunnerTest::batch);
          CommandTestHooks.remember(fetch, view.siteMemory());
          LocalCommandPanel.withOwner(fetch, view.commandRuns());
          LocalCommandPanel.withEngine(fetch, view.engines());
          return LocalCommandPanel.withDefaults(fetch, choices);
        });
    try {
      SwingUtilities.invokeAndWait(() -> {
        assertFetchPreview(fixture, panel, "snapshot", "fetchWorldPreview");
        assertFetchPreview(fixture, panel, "registry", "fetchWorldCommand2Preview");
        var fetch = button(panel, "fetchWorldRun");
        assertTrue(Buttons.acts(fetch), fetch.getToolTipText());
        fetch.doClick(0);
      });
      awaitState(
          () ->
              view.commandRuns().manualFetchesForCanonical(fixture.site).stream()
                  .anyMatch(LocalCommandRuns.Entry::succeeded),
          "the confirmed Fetch world command");
    } finally {
      SwingUtilities.invokeAndWait(panel::close);
    }
  }

  private static LocalCommandRuns.BatchRun batch(List<Invocation> commands) {
    var fetch = new FetchWorld(commands);
    return new LocalCommandRuns.BatchRun() {
      @Override
      public List<Invocation> invocations() {
        return commands;
      }

      @Override
      public RenderBatch.Result run(LocalCommandRuns.Entry progress) {
        return fetch.run(progress::fetchProgress);
      }

      @Override
      public void cancel() {
        fetch.cancel();
      }
    };
  }

  private static void assertFetchPreview(
      StagedOperationFixture fixture, LocalCommandPanel panel, String kind, String name) {
    assertEquals(
        CommandConfirmation.commands(List.of(fixture.invocation(fixture.fetchArguments(kind)))),
        text(panel, name).getText());
  }

  private static void retryMissingReceipt(
      WorkspaceView view, StagedOperationFixture fixture, String refresh, List<String> calls)
      throws Exception {
    var receipt = StagedOperationFixture.SECOND;
    finishCheck(fixture, receipt, refresh);
    SwingUtilities.invokeAndWait(() -> {
      standIns(view).followUpRead.set(prompt -> fail("A local Check should need no server read."));
      assertEquals("Verify last operation", view.statusBar().actionLabel(VERIFY));
      view.statusBar().runAction(VERIFY);
    });
    awaitState(
        () -> view.statusBar().message().contains("All 2 applied changes match"),
        "the outstanding receipt checked");
    var expected = new ArrayList<>(calls);
    expected.addAll(fixture.fetchArguments("snapshot"));
    expected.addAll(fixture.fetchArguments("registry"));
    expected.addAll(List.of("--json", "check", receipt, "--snapshot", refresh));
    assertEquals(expected, fixture.arguments());
  }

  private static void assertSnapshotShown(WorkspaceView view, String snapshot) throws Exception {
    var chip = onEdt(() -> button(view.workspaceToolbar(), "workspaceSnapshot"));
    awaitState(
        () ->
            chip.isVisible()
                && (snapshot == null
                    ? "No world snapshot selected ▾".equals(chip.getText())
                    : chip.getText().startsWith("World snapshot · file modified ")
                        && chip.getToolTipText().endsWith(" · " + snapshot)),
        snapshot == null
            ? "the toolbar to show no selected world snapshot"
            : "toolbar snapshot " + snapshot);
  }

  private static void assertContext(LanguageServer server, String snapshot, String registry)
      throws Exception {
    awaitState(
        () ->
            server
                .context()
                .map(LanguageContext::registry)
                .map(LanguageContext.Input::selector)
                .filter(registry::equals)
                .isPresent(),
        "accepted block list " + registry);
    var context = server.context().orElseThrow();
    assertEquals(
        snapshot,
        Optional.ofNullable(context.snapshot()).map(LanguageContext.Input::selector).orElse(null));
    assertEquals(registry, context.registry().selector());
  }

  private static void storePriorInput(Path site, String directory, String digest)
      throws IOException {
    var store = Files.createDirectories(site.resolve(".ae").resolve(directory));
    var file = Files.writeString(store.resolve(digest + ".json"), "{}");
    Files.setLastModifiedTime(file, FileTime.fromMillis(1_000));
  }

  private static void confirmBlockList(WorkspaceView workspace, Operation operation)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      standIns(workspace)
          .followUpRead
          .set(text -> {
            assertTrue(text.startsWith("Read only the missing block list on main again?"));
            assertTrue(
                text.endsWith(CommandConfirmation.commands(List.of(operation.reads().getLast()))));
            assertFalse(text.contains("fetch snapshot"));
            return true;
          });
      workspace.run(VERIFY);
    });
  }

  @ParameterizedTest
  @ValueSource(strings = {"malformed", "wrong-dimension"})
  void reopenedWorkspaceRetriesTheSavedComparisonThroughItsRegisteredAction(
      String invalidReply, @TempDir Path folder) throws Exception {
    var fixture = install(folder);
    installComparisonServer(folder.toRealPath());
    var site = fixture.site();
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    Files.createFile(site.resolve("ready"));
    var mode = Files.writeString(site.resolve("comparison-mode"), invalidReply);
    var clock = new ManualEngineTimer();
    var preferences = new StudioPreferences(folder.resolve("prefs/preferences.properties"));
    preferences.setSiteTrust(site, true);
    var operation = fixture.operation();
    var first = openWorkspace(fixture, preferences, clock);
    try {
      SwingUtilities.invokeAndWait(() -> first.operationCompleted(operation, true, 1));
      expectRetry(first, "comparison Studio couldn’t validate");
    } finally {
      closeWorkspace(first);
    }

    Files.writeString(mode, "timeout");
    var later = openWorkspace(fixture, preferences, clock);
    try {
      expectRetry(later, "Rollback comparison is pending");
      assertEquals(List.of(expectedQuery()), comparisonCalls(site));
      SwingUtilities.invokeAndWait(() -> {
        standIns(later)
            .followUpRead
            .set(text -> {
              throw new AssertionError("Comparison retry asked to confirm a server read");
            });
        later.run(VERIFY);
      });
      awaitComparisonCalls(site, 2);
      assertNull(onEdt(() -> later.statusBar().actionLabel(VERIFY)));
      clock.advance(Duration.ofMinutes(3));
      expectRetry(later, "comparison timed out");

      Files.writeString(fixture.config(), "{ }");
      SwingUtilities.invokeAndWait(() -> later.run(VERIFY));
      expectRetry(later, "engine or servers file changed");
      assertEquals(2, comparisonCalls(site).size());

      Files.writeString(fixture.config(), "{}");
      Files.writeString(mode, "compared");
      SwingUtilities.invokeAndWait(() -> later.run(VERIFY));
      awaitState(
          () -> later.statusBar().message().contains("1 of 2 compared rollback positions differ"),
          "completed comparison");
      assertTrue(onEdt(() -> later.statusBar().message()).contains("left 3 positions alone"));
      assertEquals(List.of("snapshot", "registry"), Files.readAllLines(site.resolve("calls")));
      assertEquals(
          List.of(expectedQuery(), expectedQuery(), expectedQuery()), comparisonCalls(site));
    } finally {
      closeWorkspace(later);
    }
  }

  @Test
  void failedSaveKeepsTheActionAndItsConfirmationCannotAuthorizeAnotherPlan(@TempDir Path folder)
      throws Exception {
    var fixture = install(folder);
    installComparisonServer(folder.toRealPath());
    var site = fixture.site();
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    var preferences = new StudioPreferences(folder.resolve("prefs/preferences.properties"));
    preferences.setSiteTrust(site, true);
    var siteName = site.getFileName().toString();
    var file = PendingOperationStore.file(preferences.directory(), site, siteName);
    var obstruction = Files.writeString(Files.createDirectories(file).resolve("occupied"), "");
    var earlier = fixture.operation();
    var latest = fixture.apply();
    var view = openWorkspace(fixture, preferences, new ManualEngineTimer());
    try {
      SwingUtilities.invokeAndWait(() -> view.operationCompleted(earlier, false, 1));
      awaitState(
          () -> view.statusBar().message().contains(SAVE_FAILURE), "the pending save failure");
      assertEquals("Retry saving progress", onEdt(() -> view.statusBar().actionLabel(LOCAL_RETRY)));
      assertNull(onEdt(() -> view.unavailableReason(VERIFY)));

      Files.delete(obstruction);
      Files.delete(file);
      SwingUtilities.invokeAndWait(() -> {
        standIns(view)
            .followUpRead
            .set(text -> {
              assertTrue(text.contains("Roll back"));
              assertTrue(text.contains("fetch snapshot"));
              assertTrue(text.contains("fetch registry"));
              view.operationCompleted(latest, false, 2);
              return true;
            });
        view.run(VERIFY);
      });

      var saved = WorldChangeTestHooks.load(file, site).get(5, TimeUnit.SECONDS);
      assertNotNull(saved);
      assertEquals(latest, saved.operation());
      assertEquals(Phase.DEFERRED, saved.phase());
      assertFalse(Files.exists(site.resolve("calls")));
    } finally {
      closeWorkspace(view);
    }
  }

  @ParameterizedTest
  @CsvSource({"QUIT, false", "QUIT, true", "SITE_REPLACEMENT, false", "SITE_REPLACEMENT, true"})
  void closeWaitsForReplacementOrDeletionAndCanRetryOnlyTheSave(
      ClosePath closePath, boolean terminal, @TempDir Path folder) throws Exception {
    var fixture = installWorkspaceFixture(folder);
    var site = fixture.site();
    var preferences = trustedPreferences(folder, site);
    var file = checkpointFile(preferences, site);
    var earlier = fixture.apply();
    var latest = fixture.operation();
    Files.createFile(site.resolve("ready"));
    Files.writeString(site.resolve("comparison-mode"), "compared");
    var view = openWorkspace(fixture, preferences, new ManualEngineTimer());
    try {
      SwingUtilities.invokeAndWait(() -> view.operationCompleted(earlier, false, 1));
      assertEquals(earlier, readCheckpoint(file, site).operation());
      denyCloseWhileSavingAndAfterFailure(view, closePath, file, latest, terminal);
      assertEquals(earlier, readCheckpoint(file, site).operation());
      assertEquals("Retry saving progress", onEdt(() -> view.statusBar().actionLabel(LOCAL_RETRY)));
      if (!terminal) assertReviewedRollbackRemainsAvailable(view);

      retrySaveAndClose(view, closePath, file, latest, terminal);
      assertLatestOnDisk(file, site, latest, terminal);
      assertEquals(terminal, Files.exists(site.resolve("calls")));
      if (terminal) {
        assertEquals(List.of("snapshot", "registry"), Files.readAllLines(site.resolve("calls")));
        assertEquals(List.of(expectedQuery()), comparisonCalls(site));
      }
    } finally {
      closeWorkspace(view);
    }
    assertReopenedVerification(fixture, preferences, terminal);
  }

  private static void assertReopenedVerification(
      Fixture fixture, StudioPreferences preferences, boolean terminal) throws Exception {
    var reopened = openWorkspace(fixture, preferences, new ManualEngineTimer());
    try {
      if (terminal) {
        assertEquals(
            "No completed operation is waiting to be checked.",
            onEdt(() -> reopened.unavailableReason(VERIFY)));
      } else {
        awaitState(() -> reopened.unavailableReason(VERIFY) == null, "restored rollback");
        assertReviewedRollbackRemainsAvailable(reopened);
      }
    } finally {
      closeWorkspace(reopened);
    }
  }

  @Test
  void persistentSaveFailureRequiresAnExplicitDecisionForTheCurrentRevision(@TempDir Path folder)
      throws Exception {
    var fixture = installWorkspaceFixture(folder);
    var site = fixture.site();
    var preferences = trustedPreferences(folder, site);
    var file = checkpointFile(preferences, site);
    var earlier = fixture.apply();
    var later = fixture.operation();
    var view = openWorkspace(fixture, preferences, new ManualEngineTimer());
    try {
      SwingUtilities.invokeAndWait(() -> view.operationCompleted(earlier, false, 1));
      assertEquals(earlier, readCheckpoint(file, site).operation());
      var parent = file.getParent();
      var permissions = Files.getPosixFilePermissions(parent);
      try {
        Files.setPosixFilePermissions(parent, PosixFilePermissions.fromString("r-x------"));
        SwingUtilities.invokeAndWait(() -> view.operationCompleted(later, false, 2));
        awaitState(() -> view.statusBar().message().contains(SAVE_FAILURE), "checkpoint failure");
        var prompts = new AtomicInteger();
        assertFalse(
            attemptClose(
                    view,
                    ClosePath.SITE_REPLACEMENT,
                    message -> {
                      assertEquals(1, prompts.incrementAndGet(), "Retry must not prompt again");
                      return VerificationClose.RETRY;
                    })
                .get(5, TimeUnit.SECONDS));
        assertEquals(1, prompts.get());
        assertRetryCannotCloseLaterRevision(view, file, fixture.apply("p-3333333333333333"));

        assertFalse(
            attemptClose(
                    view,
                    ClosePath.SITE_REPLACEMENT,
                    message -> {
                      view.operationCompleted(earlier, false, 4);
                      return VerificationClose.CLOSE_WITHOUT_PROGRESS;
                    })
                .get(5, TimeUnit.SECONDS),
            "A nested dialog cannot approve losing a later revision");
        assertQuitApprovalExpiresWhenAnotherWindowAdvancesProgress(view, later);

        assertTrue(
            attemptClose(
                    view,
                    ClosePath.SITE_REPLACEMENT,
                    message -> {
                      assertTrue(message.contains(site.toString()));
                      assertTrue(message.contains("An earlier operation"));
                      return VerificationClose.CLOSE_WITHOUT_PROGRESS;
                    })
                .get(5, TimeUnit.SECONDS),
            "The site can still close after an informed decision");
        assertEquals(earlier, readCheckpoint(file, site).operation());
      } finally {
        Files.setPosixFilePermissions(parent, permissions);
      }
    } finally {
      closeWorkspace(view);
    }
  }

  private static void assertRetryCannotCloseLaterRevision(
      WorkspaceView view, Path file, Operation later) throws Exception {
    var releaseRetry = new CompletableFuture<Void>();
    try {
      WorldChangeTestHooks.writes().enqueue(file, releaseRetry::join);
      var closed =
          attemptClose(view, ClosePath.SITE_REPLACEMENT, message -> VerificationClose.RETRY);
      assertFalse(closed.isDone());
      SwingUtilities.invokeAndWait(() -> view.operationCompleted(later, false, 3));
      releaseRetry.complete(null);
      assertFalse(closed.get(5, TimeUnit.SECONDS), "The retry cannot admit a different revision");
      awaitState(
          () -> "Retry saving progress".equals(view.statusBar().actionLabel(LOCAL_RETRY)),
          "local retry for the later failed checkpoint");
    } finally {
      releaseRetry.complete(null);
    }
  }

  private static void assertQuitApprovalExpiresWhenAnotherWindowAdvancesProgress(
      WorkspaceView view, Operation latest) throws Exception {
    var answer = new CompletableFuture<Boolean>();
    SwingUtilities.invokeAndWait(() -> {
      standIns(view).verificationClose.set(message -> VerificationClose.CLOSE_WITHOUT_PROGRESS);
      var quit = testQuitCoordinator();
      quit.register(done -> view.prepareQuit(done, () -> fail("Quit committed stale approval")));
      quit.register(done -> {
        view.operationCompleted(latest, false, 5);
        done.accept(new QuitCoordinator.PreparedClose(() -> true, () -> fail("Quit committed")));
      });
      quit.requestQuit(() -> answer.complete(true), () -> answer.complete(false));
    });
    assertFalse(answer.get(5, TimeUnit.SECONDS));
  }

  @Test
  void reopeningReportsAnUnreadableCheckpointAndKeepsItForRecovery(@TempDir Path folder)
      throws Exception {
    var fixture = installWorkspaceFixture(folder);
    var preferences = trustedPreferences(folder, fixture.site());
    var file = checkpointFile(preferences, fixture.site());
    Files.createDirectories(file.getParent());
    Files.writeString(file, "{invalid");
    var view = openWorkspace(fixture, preferences, new ManualEngineTimer());
    try {
      awaitState(
          () -> view.statusBar().message().contains("couldn’t read saved verification progress"),
          "unreadable checkpoint");
      assertEquals("Open Plan", onEdt(() -> view.statusBar().actionLabel("view.plan")));
      assertEquals(
          "Studio couldn’t read saved verification progress.",
          onEdt(() -> view.unavailableReason(VERIFY)));
      assertTrue(
          attemptClose(view, ClosePath.SITE_REPLACEMENT, message -> fail("Unexpected save prompt"))
              .get(5, TimeUnit.SECONDS));
      assertEquals("{invalid", Files.readString(file));
    } finally {
      closeWorkspace(view);
    }
  }

  @Test
  void verificationCloseOffersAnExplicitChoiceAndDefaultsToLocalRetry() throws Exception {
    var choice = new AtomicReference<>(VerificationClose.CANCEL);
    var panel =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return DocumentDialogs.verificationCloseChoice(
              DocumentDialogs.verificationCloseQuestion(Path.of("/Sites/Rail yard"), true),
              "Quit without saving progress",
              choice::set);
        });
    ReviewScreenshotTest.shootEveryTheme(
        "verification-close", panel, onEdt(panel::getPreferredSize));
    SwingUtilities.invokeAndWait(() -> {
      var withoutSaving = (JButton) ExtensionUiFixture.named(panel, "messageOption0");
      assertEquals("Cancel", panel.closeButton().getText());
      assertFalse(withoutSaving.isDefaultCapable());
      assertTrue(withoutSaving.getWidth() >= withoutSaving.getPreferredSize().width);
      assertEquals("Retry saving progress", panel.defaultButton().getText());
      withoutSaving.doClick(0);
      assertEquals(VerificationClose.CLOSE_WITHOUT_PROGRESS, choice.get());
    });
  }

  private static void denyCloseWhileSavingAndAfterFailure(
      WorkspaceView view, ClosePath closePath, Path file, Operation latest, boolean terminal)
      throws Exception {
    var parent = file.getParent();
    var permissions = Files.getPosixFilePermissions(parent);
    var releaseWrite = new CompletableFuture<Void>();
    try {
      WorldChangeTestHooks.writes().enqueue(file, releaseWrite::join);
      Files.setPosixFilePermissions(parent, PosixFilePermissions.fromString("r-x------"));
      // operationCompleted is where the settled world command hands ownership to the workspace.
      SwingUtilities.invokeAndWait(() -> view.operationCompleted(latest, terminal, 2));
      if (terminal)
        awaitState(
            () -> view.statusBar().message().contains("1 of 2 compared rollback positions differ"),
            "finished rollback check");
      var answer =
          attemptClose(
              view,
              closePath,
              message -> {
                assertTrue(message.contains(latest.site().toString()));
                assertTrue(
                    message.contains(
                        terminal
                            ? "a check that already finished"
                            : "the inputs needed to retry it"));
                return VerificationClose.CANCEL;
              });
      assertFalse(answer.isDone(), "Disposal must wait for the accepted write");
      releaseWrite.complete(null);
      assertFalse(answer.get(5, TimeUnit.SECONDS), "Failure must keep the site open");
      awaitState(() -> view.statusBar().message().contains(SAVE_FAILURE), "checkpoint failure");
    } finally {
      Files.setPosixFilePermissions(parent, permissions);
      releaseWrite.complete(null);
    }
  }

  private static void assertReviewedRollbackRemainsAvailable(WorkspaceView view) throws Exception {
    var reviewed = new CompletableFuture<String>();
    SwingUtilities.invokeAndWait(() -> {
      standIns(view)
          .followUpRead
          .set(text -> {
            reviewed.complete(text);
            return false;
          });
      view.run(VERIFY);
    });
    var text = reviewed.get(5, TimeUnit.SECONDS);
    assertTrue(text.contains("Roll back"));
    assertTrue(text.contains("fetch snapshot"));
    assertTrue(text.contains("fetch registry"));
  }

  private static void retrySaveAndClose(
      WorkspaceView view, ClosePath path, Path file, Operation latest, boolean terminal)
      throws Exception {
    var prompts = new AtomicInteger();
    var closed =
        attemptClose(
            view,
            path,
            message -> {
              prompts.incrementAndGet();
              if (path == ClosePath.SITE_REPLACEMENT)
                saveBeforeTheStatusCallback(view, file, latest, terminal);
              return VerificationClose.RETRY;
            });
    assertTrue(closed.get(5, TimeUnit.SECONDS));
    assertEquals(1, prompts.get());
  }

  private static void saveBeforeTheStatusCallback(
      WorkspaceView view, Path file, Operation latest, boolean terminal) {
    view.run(LOCAL_RETRY);
    // Hold this synthetic dialog turn so the worker can finish before Swing publishes success.
    try {
      assertLatestOnDisk(file, latest.site(), latest, terminal);
    } catch (Exception failure) {
      throw new AssertionError("Local retry did not settle", failure);
    }
    assertTrue(view.statusBar().message().contains(SAVE_FAILURE));
  }

  private static void assertLatestOnDisk(Path file, Path site, Operation latest, boolean terminal)
      throws Exception {
    var saved = readCheckpoint(file, site);
    if (terminal) {
      assertNull(saved);
      assertFalse(Files.exists(file));
    } else {
      assertNotNull(saved);
      assertEquals(latest, saved.operation());
      assertEquals(Phase.DEFERRED, saved.phase());
      assertEquals(latest.reads(), WorldChangeTestHooks.outstandingReads(saved));
      assertEquals(latest.reversals(), saved.operation().reversals());
    }
  }

  private enum ClosePath {
    QUIT,
    SITE_REPLACEMENT
  }

  private static CompletableFuture<Boolean> attemptClose(
      WorkspaceView view, ClosePath path, Function<String, VerificationClose> decide)
      throws Exception {
    var answer = new CompletableFuture<Boolean>();
    SwingUtilities.invokeAndWait(() -> {
      standIns(view).verificationClose.set(decide);
      if (path == ClosePath.QUIT) {
        var quit = testQuitCoordinator();
        quit.register(done -> view.prepareQuit(done, view::dispose));
        quit.requestQuit(() -> answer.complete(true), () -> answer.complete(false));
      } else {
        view.requestClose(
            () -> {
              view.dispose();
              answer.complete(true);
            },
            () -> answer.complete(false));
      }
    });
    return answer;
  }

  private static QuitCoordinator testQuitCoordinator() {
    return new QuitCoordinator(
        new ChildProcesses(ChildProcesses.Waits.DEFAULT),
        Runnable::run,
        Runnable::run,
        expired -> () -> {});
  }

  private static Fixture installWorkspaceFixture(Path folder) throws Exception {
    var fixture = install(folder);
    installComparisonServer(folder.toRealPath());
    Files.writeString(fixture.site().resolve("site.ae"), "site = {}\n");
    return fixture;
  }

  private static StudioPreferences trustedPreferences(Path folder, Path site) throws IOException {
    var preferences = new StudioPreferences(folder.resolve("prefs/preferences.properties"));
    preferences.setSiteTrust(site, true);
    return preferences;
  }

  private static Path checkpointFile(StudioPreferences preferences, Path site) {
    return PendingOperationStore.file(preferences.directory(), site, site.getFileName().toString());
  }

  private static OperationFollowThrough.State readCheckpoint(Path file, Path site)
      throws Exception {
    return WorldChangeTestHooks.load(file, site).get(5, TimeUnit.SECONDS);
  }

  private static WorkspaceView openWorkspace(
      Fixture fixture, StudioPreferences preferences, ManualEngineTimer clock) throws Exception {
    return openWorkspace(
        DemoSite.openLocal(fixture.site(), clock.timers()), fixture.engine(), preferences);
  }

  /// Each window's answers to what it asks, kept until the window is gone.
  private static final Map<WorkspaceView, StandIns> STAND_INS =
      Collections.synchronizedMap(new WeakHashMap<>());

  private static StandIns standIns(WorkspaceView view) {
    return STAND_INS.get(view);
  }

  private static WorkspaceView openWorkspace(
      DemoSite site, Engine engine, StudioPreferences preferences) throws Exception {
    var mutations = new MutationRuns();
    var standIns = new StandIns();
    var workspace =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(site)
              .changeTheme(ignored -> {})
              .preferences(preferences)
              .mutationRuns(mutations)
              .engine(WorkspaceEngine.fixed(engine))
              .prompts(standIns.prompts())
              .deliveries(standIns.deliveries())
              .build();
        });
    STAND_INS.put(workspace, standIns);
    try {
      awaitLoaded(workspace);
      awaitState(() -> EngineReadiness.accepts(site.lsp().state()), "engine initialization");
      return workspace;
    } catch (Exception | AssertionError failure) {
      try {
        closeWorkspace(workspace);
      } catch (Exception closeFailure) {
        failure.addSuppressed(closeFailure);
      }
      throw failure;
    }
  }

  private static void closeWorkspace(WorkspaceView workspace) throws Exception {
    SwingUtilities.invokeAndWait(workspace::dispose);
    WorkspaceFrame.closeWrites(StudioPreferences.flushPendingWrites())
        .completion()
        .get(5, TimeUnit.SECONDS);
  }

  private static void expectRetry(WorkspaceView workspace, String text) throws Exception {
    awaitState(
        () ->
            workspace.statusBar().message().contains(text)
                && "Retry rollback comparison".equals(workspace.statusBar().actionLabel(VERIFY)),
        text);
    assertNull(onEdt(() -> workspace.unavailableReason(VERIFY)));
  }

  private static Map<String, Object> expectedQuery() {
    return Map.of(
        "plan_id",
        PLAN,
        "server",
        "main",
        "snapshot",
        SNAPSHOT,
        "receipts",
        List.of(Map.of("receipt_id", REVERSAL, "rolls_back", ORIGINAL, "request", REQUEST)));
  }

  private static void awaitComparisonCalls(Path site, int expected) throws Exception {
    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (comparisonCalls(site).size() < expected && System.nanoTime() < until) {
      Thread.sleep(10);
    }
    assertEquals(expected, comparisonCalls(site).size());
  }

  private static List<Map<String, Object>> comparisonCalls(Path site) throws Exception {
    return readCalls(site.resolve("comparison-calls"));
  }

  private static List<Map<String, Object>> readCalls(Path file) throws IOException {
    return Files.readAllLines(file).stream()
        .filter(line -> line.endsWith("}"))
        .map(Json::parse)
        .map(Json::object)
        .toList();
  }

  private static Fixture install(Path folder) throws Exception {
    var root = folder.toRealPath();
    var site = Files.createDirectory(root.resolve("site"));
    var executable = root.resolve("ae");
    Files.writeString(
        executable,
        """
        #!/bin/sh
        if [ "$1" = serve ]; then
          exec python3 ../compare.py
        fi
        echo "$3" >> calls
        case "$3" in
          snapshot)
            path=.ae/manifests/%s.json
            mkdir -p .ae/manifests .ae/snapshots
            echo '{"dimension":"minecraft:overworld","height":384,"min_y":-64,"tick":88,"tiles":[{"box":{"count_x":10,"count_z":10,"cx":0,"cz":0},"digest":"%s"}]}' > "$path"
            echo '{}' > .ae/snapshots/%s.json ;;
          registry)
            test -f ready || exit 1
            path=.ae/registry/%s.json
            mkdir -p .ae/registry
            echo '{}' > "$path" ;;
          *) exit 2 ;;
        esac
        echo "{\\"event\\":\\"started\\",\\"command\\":\\"fetch $3\\",\\"server\\":\\"main\\"}"
        echo "{\\"event\\":\\"finished\\",\\"path\\":\\"$path\\"}"
        """
            .formatted(SNAPSHOT, STAGED_TILE, STAGED_TILE, REGISTRY));
    assertTrue(executable.toFile().setExecutable(true));
    return new Fixture(
        new Engine(executable), site, Files.writeString(root.resolve("servers.json"), "{}"));
  }

  private static void installComparisonServer(Path folder) throws Exception {
    Files.writeString(
        folder.resolve("compare.py"),
        """
        import json, sys

        def receive():
          headers = {}
          while True:
            line = sys.stdin.buffer.readline()
            if not line: sys.exit(0)
            if line == b'\\r\\n': break
            name, value = line.decode().split(':', 1)
            headers[name.lower()] = value.strip()
          return json.loads(sys.stdin.buffer.read(int(headers['content-length'])))

        def reply(request, result):
          body = json.dumps({'jsonrpc': '2.0', 'id': request['id'], 'result': result}).encode()
          sys.stdout.buffer.write(f'Content-Length: {len(body)}\\r\\n\\r\\n'.encode() + body)
          sys.stdout.buffer.flush()

        context = {'generation': 0, 'snapshot': None, 'registry': None}
        while True:
          request = receive()
          method = request['method']
          if method == 'initialize':
            reply(request, {'capabilities': {'positionEncoding': 'utf-16'}})
          elif method == 'ae/elements':
            reply(request, {'elements': [], 'versions': {}, 'stale': True, 'snapshot': None})
          elif method == 'ae/setContext':
            with open('context-calls', 'a') as calls:
              calls.write(json.dumps(request['params']) + '\\n')
            for key, value in request['params'].items():
              context[key] = {'selector': value, 'origin': 'stored'} if value else None
            context['generation'] += 1
            reply(request, context)
          elif method == 'ae/receipts/compareRollback':
            params = request['params']
            with open('comparison-calls', 'a') as calls:
              calls.write(json.dumps(params) + '\\n')
            with open('comparison-mode') as mode:
              behavior = mode.read()
            if behavior == 'timeout':
              continue
            result = dict(params, outcome='compared', dimension='minecraft:overworld',
                          tick=88, compared=2, different=1, left=3, examples=[[-1, 63, 8]])
            if behavior == 'malformed':
              result['snapshot'] = '0' * 64
            elif behavior == 'wrong-dimension':
              result['dimension'] = 'custom:overworld'
            reply(request, result)
          elif method == 'shutdown':
            reply(request, None)
          elif method == 'exit':
            sys.exit(0)
        """);
  }

  private record Fixture(Engine engine, Path site, Path config) {
    List<Invocation> reads() {
      return FetchWorld.invocations(engine, site, config, "main", DIMENSION, "0,0,10,10");
    }

    Operation operation() throws Exception {
      return new Operation(
          false,
          "main",
          reads(),
          List.of(REVERSAL),
          engine.executable(),
          site,
          PLAN,
          null,
          new ReadTarget(digest(engine.executable()), digest(config)),
          List.of(new Receipt(REVERSAL, ORIGINAL, Optional.of(REQUEST))));
    }

    Operation apply() throws Exception {
      return apply("p-2222222222222222");
    }

    Operation apply(String plan) throws Exception {
      return WorldChangeTestHooks.operation(
          true,
          "main",
          reads(),
          List.of(ORIGINAL),
          engine.executable(),
          site,
          plan,
          null,
          new ReadTarget(digest(engine.executable()), digest(config)));
    }
  }

  private static String digest(Path path) throws Exception {
    return HexFormat.of()
        .formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
  }

  private static WorldChangeTestHooks.Read read(
      OperationReadRunner runner, List<Invocation> reads, String staged) throws Exception {
    var result = new CompletableFuture<WorldChangeTestHooks.Read>();
    SwingUtilities.invokeAndWait(
        () -> WorldChangeTestHooks.read(runner, reads, staged, result::complete));
    return result.get(10, TimeUnit.SECONDS);
  }
}
