package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.WorkspaceTestSupport.awaitLoaded;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.worldchange.StagedOperationFixture.DIMENSION;
import static org.assemblyengine.studio.workspace.worldchange.StagedOperationFixture.FIRST;
import static org.assemblyengine.studio.workspace.worldchange.StagedOperationFixture.REVERSAL;
import static org.assemblyengine.studio.workspace.worldchange.StagedOperationFixture.SERVER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.ManualEngineTimer;
import org.assemblyengine.studio.cli.CheckEvidence;
import org.assemblyengine.studio.cli.FetchWorld;
import org.assemblyengine.studio.cli.MutationReview.ReadTarget;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.serve.RollbackComparison.Receipt;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Phase;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;
import org.assemblyengine.studio.workspace.worldchange.PendingOperationStore;
import org.assemblyengine.studio.workspace.worldchange.StagedOperationFixture;
import org.assemblyengine.studio.workspace.worldchange.WorldChangeTestHooks;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

final class InitialReadRetryTest {
  private static final String VERIFY = "operation.verify";
  private static final String PLAN = "p-1234567890abcdef";
  private static final String BASELINE = "b".repeat(64);
  private static final String REQUEST = "sha256:" + "c".repeat(64);

  private StagedOperationFixture fixture;
  private StudioPreferences preferences;
  private Path checkpoint;

  @BeforeEach
  void install(@TempDir Path folder) throws Exception {
    fixture = new StagedOperationFixture(folder);
    fixture.comparisonReply(
        Map.of(
            "outcome",
            "compared",
            "dimension",
            DIMENSION,
            "tick",
            40,
            "compared",
            1,
            "different",
            0,
            "left",
            0,
            "examples",
            List.of()));
    preferences = new StudioPreferences(fixture.root.resolve("prefs/preferences.properties"));
    preferences.setSiteTrust(fixture.site, true);
    checkpoint = PendingOperationStore.file(preferences.directory(), fixture.site, "site");
  }

  @ParameterizedTest(name = "apply={0}, deferred={1}")
  @CsvSource({"true, false", "true, true", "false, false", "false, true"})
  void firstReadWaitsForTheOriginalTargetAndRenewedConfirmation(boolean apply, boolean deferred)
      throws Exception {
    var operation = operation(apply);
    var snapshot = fixture.allowRefresh().manifestDigest();
    fixture.reply(
        """
        {"event":"started","command":"check","receipt_id":"%s","snapshot":"%s"}
        {"event":"finished","receipt_id":"%s","plan_id":"%s","verdict":"landed","not_checked":[]}
        """
            .formatted(FIRST, snapshot, FIRST, PLAN));
    var offline = fixture.root.resolve("servers-offline.json");
    var firstStandIns = new StandIns();
    var first = open(firstStandIns);
    try {
      Files.move(fixture.config, offline);
      // Start where the verified mutation hands off to the workspace.
      SwingUtilities.invokeAndWait(() -> first.operationCompleted(operation, !deferred, 1));
      if (deferred) confirm(first, firstStandIns, operation, true);
      assertOutage(first, operation);
    } finally {
      close(first);
    }

    var reopenedStandIns = new StandIns();
    var reopened = open(reopenedStandIns);
    try {
      awaitState(() -> reopened.unavailableReason(VERIFY) == null, "restored read retry");
      assertRetry(reopened, operation);
      confirm(reopened, reopenedStandIns, operation, true);
      assertOutage(reopened, operation);

      Files.move(offline, fixture.config);
      confirm(reopened, reopenedStandIns, operation, false);
      assertRetry(reopened, operation);
      confirm(reopened, reopenedStandIns, operation, true);
      assertFinished(reopened, operation, snapshot);
    } finally {
      close(reopened);
    }
  }

  @ParameterizedTest
  @CsvSource({
    "false, The engine or servers file has changed.",
    "true, Studio couldn’t use the reviewed target."
  })
  void aChangedOrInvalidTargetStillRetiresTheRead(boolean symbolicLink, String reason)
      throws Exception {
    var operation = operation(false);
    var original = Files.move(fixture.config, fixture.root.resolve("original.json"));
    if (symbolicLink) Files.createSymbolicLink(fixture.config, original);
    else Files.writeString(fixture.config, Files.readString(original) + "\n");
    var standIns = new StandIns();
    var view = open(standIns);
    try {
      SwingUtilities.invokeAndWait(() -> view.operationCompleted(operation, true, 1));
      awaitState(() -> view.statusBar().message().contains(reason), reason);
      Files.delete(fixture.config);
      Files.move(original, fixture.config);
      SwingUtilities.invokeAndWait(() -> {
        standIns.followUpRead.set(text -> fail("The retired read must stay unavailable"));
        view.run(VERIFY);
      });
      assertNotNull(onEdt(() -> view.unavailableReason(VERIFY)));
      assertNull(onEdt(() -> view.statusBar().actionLabel(VERIFY)));
      assertNull(saved());
      assertNoCalls();
    } finally {
      close(view);
    }
  }

  private Operation operation(boolean apply) throws Exception {
    var engine = fixture.engines.current().orElseThrow();
    var target = new ReadTarget(digest(engine.executable()), digest(fixture.config));
    return new Operation(
        apply,
        SERVER,
        FetchWorld.invocations(engine, fixture.site, fixture.config, SERVER, DIMENSION, "0,0,1,1"),
        List.of(apply ? FIRST : REVERSAL),
        engine.executable(),
        fixture.site,
        PLAN,
        apply ? BASELINE : null,
        target,
        apply ? List.of() : List.of(new Receipt(REVERSAL, FIRST, Optional.of(REQUEST))));
  }

  private static String digest(Path file) throws Exception {
    return HexFormat.of()
        .formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
  }

  private static void confirm(
      WorkspaceView view, StandIns standIns, Operation operation, boolean answer) throws Exception {
    var prompt = new CompletableFuture<String>();
    SwingUtilities.invokeAndWait(() -> {
      standIns.followUpRead.set(text -> {
        prompt.complete(text);
        return answer;
      });
      view.run(VERIFY);
    });
    assertTrue(prompt.isDone(), "The retry must ask for confirmation");
    var text = prompt.join();
    assertTrue(text.startsWith("Read the world on " + SERVER + " again?"));
    assertTrue(
        text.contains(operation.apply() ? "shown with the Apply." : "shown with the Roll back."));
    assertTrue(text.endsWith(CommandConfirmation.commands(operation.reads())));
  }

  private void assertOutage(WorkspaceView view, Operation operation) throws Exception {
    awaitState(
        () -> view.statusBar().message().contains("couldn’t access the reviewed engine"),
        "reviewed target outage");
    assertRetry(view, operation);
  }

  private void assertRetry(WorkspaceView view, Operation operation) throws Exception {
    assertNull(onEdt(() -> view.unavailableReason(VERIFY)));
    assertEquals("Check completed operation", onEdt(() -> view.statusBar().actionLabel(VERIFY)));
    var state = saved();
    assertNotNull(state, "The reviewed read must remain on disk");
    assertEquals(Phase.READ_FAILED, state.phase());
    assertEquals(operation, state.operation());
    assertNull(state.snapshot());
    assertEquals(operation.reads(), WorldChangeTestHooks.outstandingReads(state));
    assertEquals(operation.apply() ? operation.receipts() : List.of(), state.unchecked());
    assertNoCalls();
  }

  private void assertNoCalls() throws Exception {
    assertEquals(List.of(), fixture.arguments());
    assertEquals(List.of(), fixture.comparisons());
  }

  private void assertFinished(WorkspaceView view, Operation operation, String snapshot)
      throws Exception {
    var result = operation.apply() ? "Applied and verified" : "1 rollback position matches";
    awaitState(() -> view.statusBar().message().contains(result), result);
    var fetches = view.commandRuns().history(fixture.site, "fetchWorld");
    var boundReads =
        operation.reads().stream().map(read -> read.withReadTarget(operation.target())).toList();
    assertEquals(List.of(boundReads), fetches.stream().map(fetch -> fetch.invocations).toList());
    var arguments = new ArrayList<String>();
    operation.reads().forEach(read -> arguments.addAll(read.arguments()));
    if (operation.apply()) {
      arguments.addAll(
          CheckEvidence.invocation(operation.executable(), fixture.site, FIRST, snapshot)
              .arguments());
      assertEquals(List.of(), fixture.comparisons());
    } else {
      var receipt = Map.of("receipt_id", REVERSAL, "rolls_back", FIRST, "request", REQUEST);
      var query =
          Map.of(
              "plan_id",
              PLAN,
              "server",
              SERVER,
              "snapshot",
              snapshot,
              "receipts",
              List.of(receipt));
      assertEquals(List.of(query), fixture.comparisons());
    }
    assertEquals(arguments, fixture.arguments());
    assertNull(saved());
    assertNotNull(onEdt(() -> view.unavailableReason(VERIFY)));
  }

  private State saved() throws Exception {
    return WorldChangeTestHooks.load(checkpoint, fixture.site).get(5, TimeUnit.SECONDS);
  }

  private WorkspaceView open(StandIns standIns) throws Exception {
    var site = DemoSite.openLocal(fixture.site, new ManualEngineTimer().timers());
    var mutations = new MutationRuns();
    var view =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(site)
              .changeTheme(ignored -> {})
              .preferences(preferences)
              .mutationRuns(mutations)
              .engine(fixture.engines)
              .prompts(standIns.prompts())
              .deliveries(standIns.deliveries())
              .build();
        });
    try {
      awaitLoaded(view);
      awaitState(() -> EngineReadiness.accepts(site.lsp().state()), "fixture engine readiness");
      return view;
    } catch (Exception | AssertionError failure) {
      SwingUtilities.invokeAndWait(view::dispose);
      throw failure;
    }
  }

  private static void close(WorkspaceView view) throws Exception {
    var closed = new CompletableFuture<Boolean>();
    SwingUtilities.invokeAndWait(() ->
        view.requestClose(
            () -> {
              view.dispose();
              closed.complete(true);
            },
            () -> closed.complete(false)));
    assertTrue(closed.get(5, TimeUnit.SECONDS));
  }
}
