package org.assemblyengine.studio.workspace.worldchange;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.CheckEvents;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.FetchWorld;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationReview.ReadTarget;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Phase;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.ReadResult;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SiteOperationVerificationTest {
  private static final String FIRST_PLAN = "p-1111111111111111";
  private static final String SECOND_PLAN = "p-2222222222222222";
  private static final String FIRST_RECEIPT = "r-000000000001";
  private static final String SECOND_RECEIPT = "r-000000000002";
  private static final String SNAPSHOT = "ab".repeat(32);
  private static final String REGISTRY = "cd".repeat(32);
  private static final ReadResult PAIR = new ReadResult(SNAPSHOT, true, REGISTRY);

  private Path site;
  private Path otherSite;
  private Path preferences;
  private Path configuration;
  private Engine engine;
  private ReadTarget target;

  @BeforeEach
  void prepare(@TempDir Path directory) throws Exception {
    var root = directory.toRealPath();
    site = Files.createDirectory(root.resolve("yard"));
    otherSite = Files.createDirectory(root.resolve("depot"));
    preferences = root.resolve("preferences");
    configuration = Files.writeString(root.resolve("servers.json"), "{}");
    var executable = Files.writeString(root.resolve("ae"), "#!/bin/sh\n");
    assertTrue(executable.toFile().setExecutable(true));
    engine = new Engine(executable);
    target = new ReadTarget(digest(executable), digest(configuration));
  }

  @Test
  void deferredVerificationAndItsConfirmationAreReplacedByTheLatestCompletedPlan()
      throws Exception {
    var storage = storage(site);
    var open = new OpenSite(site, storage);
    var first = operation(site, FIRST_PLAN, FIRST_RECEIPT);
    var second = operation(site, SECOND_PLAN, SECOND_RECEIPT);
    var reviewed = open.complete(first, false);
    assertSaved(storage, first, Phase.DEFERRED, null);

    var latest = open.complete(second, false);
    SwingUtilities.invokeAndWait(() -> open.verification.resume(reviewed));
    assertSame(latest, onEdt(open.verification::state));
    assertNothingRan(open);
    assertSaved(storage, second, Phase.DEFERRED, null);

    open.close();
    var reopened = new OpenSite(site, storage);
    SwingUtilities.invokeAndWait(reopened.verification::restorePending);
    var restored = take(reopened.changes);
    assertEquals(second, restored.operation());
    assertEquals(Phase.DEFERRED, restored.phase());
    assertEquals(second.reads(), restored.outstandingReads());
    assertFalse(onEdt(() -> reopened.verification.ownsSettlement(site, 2)));
    assertNothingRan(reopened);
    reopened.close();
    assertSaved(storage, second, Phase.DEFERRED, null);
  }

  @Test
  void aLateNotificationCannotReplaceAResultThatSettledAfterIt() throws Exception {
    var storage = storage(site);
    var open = new OpenSite(site, storage);
    var first = operation(site, FIRST_PLAN, FIRST_RECEIPT);
    var second = operation(site, SECOND_PLAN, SECOND_RECEIPT);

    var latest =
        onEdt(() -> {
          open.verification.completed(second, false, 2);
          return open.verification.state();
        });
    SwingUtilities.invokeAndWait(() -> {
      open.verification.completed(first, true, 1);
      open.verification.completed(operation(otherSite, FIRST_PLAN, FIRST_RECEIPT), true, 3);
      assertTrue(open.verification.ownsSettlement(site, 2));
      assertFalse(open.verification.ownsSettlement(site, 1));
      assertFalse(open.verification.ownsSettlement(otherSite, 2));
    });
    assertSame(latest, onEdt(open.verification::state));
    assertNothingRan(open);
    assertSaved(storage, second, Phase.DEFERRED, null);

    open.close();
    SwingUtilities.invokeAndWait(() -> {
      open.verification.completed(first, true, 3);
      assertFalse(open.verification.ownsSettlement(site, 2));
    });
    assertSame(latest, onEdt(open.verification::state));
    assertNothingRan(open);
    assertSaved(storage, second, Phase.DEFERRED, null);
  }

  @Test
  void failedReadKeepsItsSnapshotUntilAnotherPlanReplacesIt() throws Exception {
    var storage = storage(site);
    var open = new OpenSite(site, storage);
    var first = operation(site, FIRST_PLAN, FIRST_RECEIPT);
    var second = operation(site, SECOND_PLAN, SECOND_RECEIPT);
    open.complete(first, true);
    take(open.runner.reads).reply(new ReadResult(SNAPSHOT, false));
    var failed = onEdt(open.verification::state);
    assertEquals(Phase.READ_FAILED, failed.phase());
    assertEquals(List.of(first.reads().getLast()), failed.outstandingReads());
    assertSaved(storage, first, Phase.READ_FAILED, SNAPSHOT);

    SwingUtilities.invokeAndWait(() -> open.verification.resume(failed));
    var retiredRetry = take(open.runner.reads);
    assertEquals(SNAPSHOT, retiredRetry.staged());
    assertSaved(storage, first, Phase.REFRESHING, SNAPSHOT);

    var latest = open.complete(second, false);
    retiredRetry.reply(PAIR);
    assertSame(latest, onEdt(open.verification::state));
    assertNothingRan(open);
    assertSaved(storage, second, Phase.DEFERRED, null);
  }

  @Test
  void reopeningAnInterruptedReadKeepsTheSnapshotAndRetiresTheOldCallback() throws Exception {
    var storage = storage(site);
    var open = new OpenSite(site, storage);
    var operation = operation(site, FIRST_PLAN, FIRST_RECEIPT);
    open.complete(operation, true);
    take(open.runner.reads).reply(new ReadResult(SNAPSHOT, false));
    var failed = onEdt(open.verification::state);
    SwingUtilities.invokeAndWait(() -> open.verification.resume(failed));
    var interrupted = take(open.runner.reads);
    open.close();

    var reopened = new OpenSite(site, storage);
    SwingUtilities.invokeAndWait(reopened.verification::restorePending);
    var restored = take(reopened.changes);
    assertEquals(Phase.READ_FAILED, restored.phase());
    assertEquals(SNAPSHOT, restored.snapshot());
    assertEquals(List.of(operation.reads().getLast()), restored.outstandingReads());
    interrupted.reply(PAIR);
    assertSame(restored, onEdt(reopened.verification::state));
    assertNothingRan(open);
    assertNothingRan(reopened);
    assertSaved(storage, operation, Phase.READ_FAILED, SNAPSHOT);
  }

  @Test
  void reopeningAnInterruptedCheckKeepsDifferencesAndRetriesOnlyTheOutstandingReceipt()
      throws Exception {
    var storage = storage(site);
    var open = new OpenSite(site, storage);
    var operation = operation(site, FIRST_PLAN, FIRST_RECEIPT, SECOND_RECEIPT);
    open.complete(operation, true);
    take(open.runner.reads).reply(PAIR);
    take(open.runner.checks).reply(new CheckEvents.Differs(FIRST_PLAN, "cells", 1));
    var interrupted = take(open.runner.checks);
    assertEquals(List.of(PAIR), open.runner.published);
    open.close();

    var reopened = new OpenSite(site, storage);
    SwingUtilities.invokeAndWait(reopened.verification::restorePending);
    var restored = take(reopened.changes);
    assertEquals(Phase.CHECK_FAILED, restored.phase());
    assertEquals(SNAPSHOT, restored.snapshot());
    assertEquals(List.of(FIRST_RECEIPT), restored.differences());
    assertEquals(List.of(SECOND_RECEIPT), restored.unchecked());

    interrupted.reply(new CheckEvents.Landed(FIRST_PLAN, null, null));
    assertSame(restored, onEdt(reopened.verification::state));
    assertSaved(storage, operation, Phase.CHECK_FAILED, SNAPSHOT);
    SwingUtilities.invokeAndWait(() -> reopened.verification.resume(restored));
    var retry = take(reopened.runner.checks);
    assertEquals(interrupted.command(), retry.command());
    retry.reply(new CheckEvents.Landed(FIRST_PLAN, null, null));
    assertEquals(Phase.DIFFERENCES, onEdt(reopened.verification::state).phase());
    assertNothingRan(reopened);
    assertNull(storage.load().get(5, TimeUnit.SECONDS));
  }

  @Test
  void lateRestoresAndSaveFailuresCannotDisplaceTheCurrentSiteAndStage() throws Exception {
    var storage = new ControlledProgress();
    var open = new OpenSite(site, storage);
    var first = operation(site, FIRST_PLAN, FIRST_RECEIPT);
    var second = operation(site, SECOND_PLAN, SECOND_RECEIPT);
    var foreign = operation(otherSite, SECOND_PLAN, SECOND_RECEIPT);
    SwingUtilities.invokeAndWait(open.verification::restorePending);
    var deferred = open.complete(first, false);
    open.complete(second, true);
    take(open.runner.reads).reply(new ReadResult(SNAPSHOT, false));
    var partial = onEdt(open.verification::state);
    assertEquals(Phase.READ_FAILED, partial.phase());
    assertEquals(SNAPSHOT, partial.snapshot());

    storage.loaded.complete(deferred);
    open.complete(foreign, false);
    storage.fail(0);
    storage.fail(1);
    drainEvents();
    assertSame(partial, onEdt(open.verification::state));
    assertTrue(open.saveFailures.isEmpty());
    assertEquals(3, storage.saves.size());

    storage.fail(2);
    drainEvents();
    assertEquals(List.of(partial), open.saveFailures);
    assertSame(partial, onEdt(open.verification::state));
    SwingUtilities.invokeAndWait(() -> open.verification.resume(partial));
    assertEquals(SNAPSHOT, take(open.runner.reads).staged());
    open.close();
    storage.fail(3);
    drainEvents();
    assertEquals(List.of(partial), open.saveFailures);
  }

  @Test
  void restoreFromAnotherSiteAndCallbacksAfterCloseDoNotPublishOrSave() throws Exception {
    var first = operation(site, FIRST_PLAN, FIRST_RECEIPT);
    var saved = new OpenSite(site, null).complete(first, false);
    var otherStore = new ControlledProgress();
    var other = new OpenSite(otherSite, otherStore);
    var closedStore = new ControlledProgress();
    var closed = new OpenSite(site, closedStore);
    SwingUtilities.invokeAndWait(() -> {
      other.verification.restorePending();
      closed.verification.restorePending();
      closed.verification.close();
    });
    otherStore.loaded.complete(saved);
    closedStore.loaded.complete(saved);
    assertNull(closed.complete(first, false));
    drainEvents();
    assertNull(onEdt(other.verification::state));
    assertNull(onEdt(closed.verification::state));
    assertTrue(otherStore.saves.isEmpty());
    assertTrue(closedStore.saves.isEmpty());
  }

  @Test
  void staleSaveRetriesAndTheirCallbacksLeaveNewerProgressAlone() throws Exception {
    var storage = new ControlledProgress();
    var open = new OpenSite(site, storage);
    var started = open.complete(operation(site, FIRST_PLAN, FIRST_RECEIPT), true);
    take(open.runner.reads).reply(new ReadResult(SNAPSHOT, false));
    var failed = onEdt(open.verification::checkpoint);
    assertEquals(SNAPSHOT, failed.state().snapshot());
    assertEquals(List.of(started.operation().reads().getLast()), failed.state().outstandingReads());
    storage.fail(1);
    drainEvents();
    var retry = onEdt(() -> open.verification.retrySave(failed));
    assertNotNull(retry);
    assertSame(failed.state(), storage.savedStates.getLast());
    assertTrue(retry.pending());
    assertTrue(open.runner.reads.isEmpty());
    assertTrue(open.runner.checks.isEmpty());

    var latest = open.complete(operation(site, SECOND_PLAN, SECOND_RECEIPT), false);
    assertNull(onEdt(() -> open.verification.retrySave(failed)));
    storage.fail(2);
    storage.saves.getLast().complete(null);
    drainEvents();
    assertSame(latest, onEdt(open.verification::checkpoint).state());
    assertEquals(List.of(failed.state()), open.saveFailures);
    assertEquals(4, storage.saves.size());
  }

  @Test
  void aReadFailureIsReportedOnlyWhileThereIsNoNewerProgress() throws Exception {
    var failedStore = new ControlledProgress();
    var failed = new OpenSite(site, failedStore);
    var laterStore = new ControlledProgress();
    var later = new OpenSite(site, laterStore);
    SwingUtilities.invokeAndWait(() -> {
      failed.verification.restorePending();
      later.verification.restorePending();
    });
    later.complete(operation(site, FIRST_PLAN, FIRST_RECEIPT), false);
    failedStore.loaded.completeExceptionally(new IOException("Unreadable checkpoint"));
    laterStore.loaded.completeExceptionally(new IOException("Obsolete unreadable checkpoint"));
    drainEvents();
    assertEquals(1, failed.loadFailures.get());
    assertNull(onEdt(failed.verification::checkpoint));
    assertEquals(0, later.loadFailures.get());
  }

  private Operation operation(Path root, String plan, String... receipts) {
    return new Operation(
        true,
        "sandbox",
        FetchWorld.invocations(engine, root, configuration, "sandbox", "overworld", "0,0,1,1"),
        List.of(receipts),
        engine.executable(),
        root,
        plan,
        null,
        target);
  }

  private PendingOperationStore storage(Path root) {
    return new PendingOperationStore(PendingOperationStore.file(preferences, root, "Rail"), root);
  }

  private static void assertSaved(
      PendingOperationStore storage, Operation operation, Phase phase, String snapshot)
      throws Exception {
    var saved = storage.load().get(5, TimeUnit.SECONDS);
    assertNotNull(saved);
    assertEquals(operation, saved.operation());
    assertEquals(phase, saved.phase());
    assertEquals(snapshot, saved.snapshot());
  }

  private static void assertNothingRan(OpenSite open) {
    assertTrue(open.runner.reads.isEmpty());
    assertTrue(open.runner.published.isEmpty());
    assertTrue(open.runner.checks.isEmpty());
    assertTrue(open.saveFailures.isEmpty());
  }

  private static String digest(Path file) throws Exception {
    return HexFormat.of()
        .formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
  }

  private static <T> T take(BlockingQueue<T> events) throws InterruptedException {
    var event = events.poll(5, TimeUnit.SECONDS);
    assertNotNull(event);
    return event;
  }

  private static void drainEvents() throws Exception {
    SwingUtilities.invokeAndWait(() -> {});
  }

  private record Read(String staged, Consumer<ReadResult> done) {
    void reply(ReadResult result) throws Exception {
      SwingUtilities.invokeAndWait(() -> done.accept(result));
    }
  }

  private record Check(Invocation command, Consumer<CheckEvents.Result> done) {
    void reply(CheckEvents.Result result) throws Exception {
      SwingUtilities.invokeAndWait(() -> done.accept(result));
    }
  }

  private static final class ControlledRunner implements OperationFollowThrough.Runner {
    private final BlockingQueue<Read> reads = new LinkedBlockingQueue<>();
    private final BlockingQueue<Check> checks = new LinkedBlockingQueue<>();
    private final List<ReadResult> published = new ArrayList<>();

    @Override
    public void read(List<Invocation> reviewed, String staged, Consumer<ReadResult> done) {
      reads.add(new Read(staged, done));
    }

    @Override
    public void check(Invocation command, Consumer<CheckEvents.Result> done) {
      checks.add(new Check(command, done));
    }

    @Override
    public void publishRead(ReadResult result) {
      published.add(result);
    }
  }

  private static final class ControlledProgress implements SiteOperationVerification.Progress {
    private final CompletableFuture<State> loaded = new CompletableFuture<>();
    private final List<CompletableFuture<Void>> saves = new ArrayList<>();
    private final List<State> savedStates = new ArrayList<>();

    @Override
    public CompletableFuture<State> load() {
      return loaded;
    }

    @Override
    public CompletableFuture<Void> save(State state) {
      var completion = new CompletableFuture<Void>();
      saves.add(completion);
      savedStates.add(state);
      return completion;
    }

    void fail(int index) {
      saves.get(index).completeExceptionally(new IOException("Unable to replace the record"));
    }
  }

  private static final class OpenSite {
    private final ControlledRunner runner = new ControlledRunner();
    private final BlockingQueue<State> changes = new LinkedBlockingQueue<>();
    private final List<State> saveFailures = new ArrayList<>();
    private final AtomicInteger loadFailures = new AtomicInteger();
    private final SiteOperationVerification verification;
    private long nextSettlement;

    OpenSite(Path root, SiteOperationVerification.Progress storage) {
      verification =
          new SiteOperationVerification(
              root,
              runner,
              storage,
              changes::add,
              checkpoint -> {
                if (checkpoint.failed()) saveFailures.add(checkpoint.state());
              },
              loadFailures::incrementAndGet);
    }

    State complete(Operation operation, boolean refresh) throws Exception {
      return onEdt(() -> {
        verification.completed(operation, refresh, ++nextSettlement);
        return verification.state();
      });
    }

    void close() throws Exception {
      SwingUtilities.invokeAndWait(verification::close);
    }
  }
}
