package org.assemblyengine.studio.workspace.worldchange;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.CheckEvents;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.FetchWorld;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationReview.ReadTarget;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.RollbackComparison;
import org.assemblyengine.studio.serve.RollbackComparison.At;
import org.assemblyengine.studio.serve.RollbackComparison.Compared;
import org.assemblyengine.studio.serve.RollbackComparison.Query;
import org.assemblyengine.studio.serve.RollbackComparison.Reason;
import org.assemblyengine.studio.serve.RollbackComparison.Receipt;
import org.assemblyengine.studio.serve.RollbackComparison.Unavailable;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.ComparisonFailure;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Phase;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.ReadResult;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RollbackFollowThroughTest {
  private static final String PLAN = "p-1234567890abcdef";
  private static final String SERVER = "sandbox";
  private static final String DIMENSION = "minecraft:overworld";
  private static final String SNAPSHOT = "ab".repeat(32);
  private static final String REGISTRY = "cd".repeat(32);
  private static final List<Receipt> REVERSALS =
      List.of(
          new Receipt("r-000000000003", "r-000000000002", Optional.of("sha256:" + "ef".repeat(32))),
          new Receipt("r-000000000004", "r-000000000001", Optional.empty()));
  private static final Compared DIFFERENCES =
      new Compared(DIMENSION, 80, 24, 1, 6, List.of(new At(-4, 62, 5)));

  @TempDir Path directory;
  private Operation operation;

  @BeforeEach
  void reviewInputs() throws Exception {
    var root = directory.toRealPath();
    var site = Files.createDirectory(root.resolve("site"));
    var engine = Files.writeString(root.resolve("ae"), "#!/bin/sh\n");
    assertTrue(engine.toFile().setExecutable(true));
    var config = Files.writeString(root.resolve("servers.json"), "{}");
    var reads =
        FetchWorld.invocations(new Engine(engine), site, config, SERVER, DIMENSION, "0,0,1,1");
    operation =
        new Operation(
            false,
            SERVER,
            reads,
            REVERSALS.stream().map(Receipt::id).toList(),
            engine,
            site,
            PLAN,
            "12".repeat(32),
            new ReadTarget(digest(engine), digest(config)),
            REVERSALS);
  }

  @Test
  void comparesOnlyAfterTheReviewedPairAndKeepsDifferencesAndLeftPositionsDistinct()
      throws Exception {
    var runner = new ControlledRunner();
    var follow = new OperationFollowThrough(runner, state -> {});
    SwingUtilities.invokeAndWait(() -> follow.completed(operation, false));
    assertTrue(runner.reads.isEmpty());
    SwingUtilities.invokeAndWait(follow::resume);
    var snapshotRead = take(runner.reads);
    assertEquals(
        operation.reads().stream().map(read -> read.withReadTarget(operation.target())).toList(),
        snapshotRead.commands());
    assertNull(snapshotRead.staged());
    snapshotRead.reply(new ReadResult(SNAPSHOT, false));
    assertTrue(runner.comparisons.isEmpty());

    SwingUtilities.invokeAndWait(follow::resume);
    var registryRetry = take(runner.reads);
    assertEquals(SNAPSHOT, registryRetry.staged());
    registryRetry.reply(new ReadResult(SNAPSHOT, true, REGISTRY));
    var request = take(runner.comparisons);
    assertEquals(new Query(PLAN, SERVER, SNAPSHOT, REVERSALS), request.query());
    assertEquals(Phase.VERIFYING, onEdt(follow::state).phase());
    assertNotNull(onEdt(follow::unavailableReason));
    request.reply(DIFFERENCES);

    var result = onEdt(follow::state);
    assertEquals(Phase.ROLLED_BACK, result.phase());
    assertEquals(Optional.of(DIFFERENCES), result.restoration());
    assertTrue(result.text().contains("1 of 24 compared rollback positions differ"));
    assertTrue(result.text().contains("left 6 positions alone"));
    assertEquals(List.of(new ReadResult(SNAPSHOT, true, REGISTRY)), runner.published);
    SwingUtilities.invokeAndWait(follow::resume);
    assertTrue(runner.reads.isEmpty() && runner.comparisons.isEmpty());
  }

  @Test
  void reopeningAndRetryingAnInterruptedComparisonUsesOnlyTheFrozenQuery() throws Exception {
    var original = new ControlledRunner();
    var follow = new OperationFollowThrough(original, state -> {});
    SwingUtilities.invokeAndWait(() -> follow.completed(operation, true));
    take(original.reads).reply(new ReadResult(SNAPSHOT, true, REGISTRY));
    var sent = take(original.comparisons);

    var file = PendingOperationStore.file(directory, operation.site(), "Rail yard");
    PendingOperationStore.save(file, onEdt(follow::state)).get(5, TimeUnit.SECONDS);
    var saved = PendingOperationStore.load(file, operation.site()).get(5, TimeUnit.SECONDS);
    assertNotNull(saved);
    assertEquals(REVERSALS, saved.operation().reversals());

    var later = new ControlledRunner();
    var reopened = new OperationFollowThrough(later, state -> {});
    SwingUtilities.invokeAndWait(() -> reopened.restore(saved));
    assertComparisonRetry(onEdt(reopened::state));
    assertTrue(later.comparisons.isEmpty());

    SwingUtilities.invokeAndWait(reopened::resume);
    var retry = take(later.comparisons);
    assertEquals(sent.query(), retry.query());
    retry.fail(ComparisonFailure.TIMEOUT);
    assertComparisonRetry(onEdt(reopened::state));
    assertTrue(onEdt(reopened::state).text().contains("timed out"));
    SwingUtilities.invokeAndWait(reopened::resume);
    var again = take(later.comparisons);
    assertEquals(retry.query(), again.query());
    again.reply(new Unavailable(Reason.UNSUPPORTED));

    var result = onEdt(reopened::state);
    assertEquals(Optional.of(new Unavailable(Reason.UNSUPPORTED)), result.restoration());
    assertTrue(result.text().contains("engine version doesn’t support rollback comparison"));
    assertFalse(OperationFollowThrough.pending(result));
    assertTrue(later.reads.isEmpty() && later.published.isEmpty());
  }

  @Test
  void unreadableEvidenceSurvivesCloseAndRetryKeepsTheSnapshot() throws Exception {
    var runner = new ControlledRunner();
    var follow = new OperationFollowThrough(runner, state -> {});
    SwingUtilities.invokeAndWait(() -> follow.completed(operation, true));
    take(runner.reads).reply(new ReadResult(SNAPSHOT, true, REGISTRY));
    var compare = take(runner.comparisons);
    var unreadable = new Unavailable(Reason.UNREADABLE);
    compare.reply(unreadable);
    var failed = onEdt(follow::state);
    assertComparisonRetry(failed, Optional.of(unreadable));
    assertTrue(failed.text().contains("couldn’t read the saved comparison data"));

    var file = PendingOperationStore.file(directory, operation.site(), "Rail yard");
    PendingOperationStore.save(file, failed).get(5, TimeUnit.SECONDS);
    var pending = PendingOperationStore.load(file, operation.site()).get(5, TimeUnit.SECONDS);
    assertNotNull(pending);
    var later = new ControlledRunner();
    var reopened = new OperationFollowThrough(later, state -> {});
    SwingUtilities.invokeAndWait(() -> reopened.restore(pending));
    assertComparisonRetry(onEdt(reopened::state), Optional.of(unreadable));
    assertTrue(later.comparisons.isEmpty());
    SwingUtilities.invokeAndWait(reopened::resume);
    var retry = take(later.comparisons);
    assertEquals(compare.query(), retry.query());
    retry.reply(new Unavailable(Reason.EARLY));
    var decided = onEdt(reopened::state);
    assertTrue(
        decided.text().contains("can’t confirm that the snapshot was taken after the rollback"));
    assertFalse(OperationFollowThrough.pending(decided));
    assertTrue(later.reads.isEmpty());
  }

  @Test
  void legacyPendingComparisonAndMalformedBindingsCannotSendAPartialQuery() throws Exception {
    var encoded =
        OperationFollowThrough.encode(
            new State(operation, Phase.VERIFYING, SNAPSHOT, List.of(), ""));
    var fields = Json.object(Json.parse(encoded));
    var pairs = Json.array(fields.get("reversals"));
    fields.put("reversals", pairs.reversed());
    assertNull(OperationFollowThrough.decode(Json.encode(fields), operation.site()));
    fields.put("reversals", pairs);
    var firstPair = Json.object(Json.array(fields.get("reversals")).getFirst());
    firstPair.put("request", null);
    assertNull(OperationFollowThrough.decode(Json.encode(fields), operation.site()));

    fields.remove("reversals");
    var legacy = OperationFollowThrough.decode(Json.encode(fields), operation.site());
    assertNotNull(legacy);
    var runner = new ControlledRunner();
    var follow = new OperationFollowThrough(runner, state -> {});
    SwingUtilities.invokeAndWait(() -> follow.restore(legacy));
    SwingUtilities.invokeAndWait(follow::resume);
    var result = onEdt(follow::state);
    assertEquals(Optional.of(new Unavailable(Reason.RECEIPTS)), result.restoration());
    assertTrue(result.text().contains("saved rollback receipt details are incomplete"));
    assertTrue(runner.reads.isEmpty() && runner.comparisons.isEmpty());
  }

  @Test
  void onlyANonemptyComparisonWithoutDifferencesOrLeftPositionsGetsMatchWording() {
    var nothingCompared = new Compared(DIMENSION, 80, 0, 0, 0, List.of());
    var partial = new Compared(DIMENSION, 80, 12, 0, 3, List.of());
    var match = new Compared(DIMENSION, 80, 12, 0, 0, List.of());
    assertFalse(OperationStatusText.fullMatch(nothingCompared));
    assertFalse(OperationStatusText.fullMatch(partial));
    assertFalse(OperationStatusText.fullMatch(DIFFERENCES));
    assertTrue(OperationStatusText.fullMatch(match));
    assertTrue(
        OperationStatusText.comparison(operation, nothingCompared)
            .contains("No rollback positions were compared"));
    assertTrue(
        OperationStatusText.comparison(operation, partial).contains("left 3 positions alone"));
    assertTrue(
        OperationStatusText.comparison(operation, match).contains("12 rollback positions match"));
  }

  @Test
  void retiredReadsAndComparisonsCannotPublishIntoAnotherOperationOrClosedView() throws Exception {
    var runner = new ControlledRunner();
    var open = new AtomicBoolean(true);
    var follow = new OperationFollowThrough(runner, open::get, state -> {});
    SwingUtilities.invokeAndWait(() -> follow.completed(operation, true));
    var retiredRead = take(runner.reads);
    SwingUtilities.invokeAndWait(() -> follow.completed(operation, true));
    var currentRead = take(runner.reads);
    retiredRead.reply(new ReadResult("00".repeat(32), true, REGISTRY));
    assertTrue(runner.published.isEmpty() && runner.comparisons.isEmpty());
    currentRead.reply(new ReadResult(SNAPSHOT, true, REGISTRY));
    var retiredComparison = take(runner.comparisons);

    SwingUtilities.invokeAndWait(() -> follow.completed(operation, true));
    var current = take(runner.reads);
    current.reply(new ReadResult(SNAPSHOT, true, REGISTRY));
    var currentComparison = take(runner.comparisons);
    var visible = onEdt(follow::state);
    assertFalse(onEdt(retiredComparison.current()::getAsBoolean));
    retiredComparison.reply(DIFFERENCES);
    assertSame(visible, onEdt(follow::state));
    open.set(false);
    assertFalse(onEdt(currentComparison.current()::getAsBoolean));
    currentComparison.reply(DIFFERENCES);
    assertSame(visible, onEdt(follow::state));
  }

  private static void assertComparisonRetry(State state) {
    assertComparisonRetry(state, Optional.empty());
  }

  private static void assertComparisonRetry(State state, Optional<RollbackComparison> outcome) {
    assertEquals(Phase.COMPARISON_FAILED, state.phase());
    assertEquals("Retry rollback comparison", state.retryLabel());
    assertTrue(state.text().contains("same saved snapshot"));
    assertTrue(state.outstandingReads().isEmpty());
    assertEquals(outcome, state.restoration());
  }

  private static String digest(Path path) throws Exception {
    return HexFormat.of()
        .formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
  }

  private static <T> T take(BlockingQueue<T> queue) throws InterruptedException {
    var call = queue.poll(5, TimeUnit.SECONDS);
    assertNotNull(call);
    return call;
  }

  private record ReadCall(List<Invocation> commands, String staged, Consumer<ReadResult> done) {
    void reply(ReadResult result) throws Exception {
      SwingUtilities.invokeAndWait(() -> done.accept(result));
    }
  }

  private record ComparisonCall(
      Query query,
      BooleanSupplier current,
      BiConsumer<RollbackComparison, ComparisonFailure> done) {
    void reply(RollbackComparison result) throws Exception {
      SwingUtilities.invokeAndWait(() -> done.accept(result, null));
    }

    void fail(ComparisonFailure failure) throws Exception {
      SwingUtilities.invokeAndWait(() -> done.accept(null, failure));
    }
  }

  private static final class ControlledRunner implements OperationFollowThrough.Runner {
    private final BlockingQueue<ReadCall> reads = new LinkedBlockingQueue<>();
    private final BlockingQueue<ComparisonCall> comparisons = new LinkedBlockingQueue<>();
    private final List<ReadResult> published = new ArrayList<>();

    public void read(List<Invocation> commands, String staged, Consumer<ReadResult> done) {
      reads.add(new ReadCall(commands, staged, done));
    }

    public void publishRead(ReadResult result) {
      published.add(result);
    }

    public void check(Invocation check, Consumer<CheckEvents.Result> done) {
      throw new AssertionError("Rollback receipts cannot be checked with ae check");
    }

    public void compare(
        Operation operation,
        Query query,
        BooleanSupplier current,
        BiConsumer<RollbackComparison, ComparisonFailure> done) {
      comparisons.add(new ComparisonCall(query, current, done));
    }
  }
}
