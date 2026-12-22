package org.assemblyengine.studio.workspace.worldchange;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.CheckEvents;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.FetchWorld;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationReview;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OperationFollowThroughTest {
  private static final String SNAPSHOT = "ab".repeat(32);
  private static final Path SITE = Path.of("/sites/rail-yard");
  private static final List<Invocation> READS =
      List.of(
          new Invocation(Path.of("/bin/ae"), SITE, List.of("--json", "fetch", "snapshot")),
          new Invocation(Path.of("/bin/ae"), SITE, List.of("--json", "fetch", "registry")));

  /// Answers each read and check from a queue at once, and keeps what it was asked to run.
  private static final class Scripted implements OperationFollowThrough.Runner {
    final Deque<String> snapshots = new java.util.LinkedList<>();
    final Deque<CheckEvents.Result> checks = new java.util.LinkedList<>();
    final List<List<Invocation>> reads = new ArrayList<>();
    final List<String> checked = new ArrayList<>();

    boolean failRegistry;

    public void read(
        List<Invocation> reads, String staged, Consumer<OperationFollowThrough.ReadResult> done) {
      this.reads.add(staged == null ? reads : List.of(reads.getLast()));
      String snapshot = staged == null ? snapshots.poll() : staged;
      done.accept(
          new OperationFollowThrough.ReadResult(snapshot, snapshot != null && !failRegistry));
    }

    public void check(Invocation check, Consumer<CheckEvents.Result> done) {
      checked.add(check.arguments().get(2) + " " + check.arguments().get(4));
      done.accept(checks.poll());
    }
  }

  private static OperationFollowThrough.Operation apply(String... receipts) {
    return new OperationFollowThrough.Operation(
        true, "sandbox", READS, List.of(receipts), Path.of("/bin/ae"), SITE);
  }

  @Test
  void retryAfterStoredSnapshotRunsJustTheMissingRegistry() {
    var runner = new Scripted();
    var follow = new OperationFollowThrough(runner, state -> {});
    runner.snapshots.add(SNAPSHOT);
    runner.failRegistry = true;
    follow.completed(apply("r-000000000001"), true);
    assertTrue(follow.state().waitingForRegistry());
    assertEquals(List.of(READS.getLast()), follow.state().outstandingReads());
    assertTrue(runner.checked.isEmpty());
    follow.resume();
    assertEquals(SNAPSHOT, follow.state().snapshot());
    runner.failRegistry = false;
    runner.checks.add(new CheckEvents.Landed("p-1", null, null));
    follow.resume();
    assertEquals(List.of(READS, List.of(READS.getLast()), List.of(READS.getLast())), runner.reads);
    assertEquals(OperationFollowThrough.Phase.MATCH, follow.state().phase());
    assertEquals(SNAPSHOT, follow.state().snapshot());
  }

  @Test
  void attachesTheReviewedTargetToBothQueuedReadsAndTheBlockListRetry(@TempDir Path temp)
      throws Exception {
    var root = temp.toRealPath();
    var site = Files.createDirectory(root.resolve("site"));
    var executable = Files.writeString(root.resolve("ae"), "#!/bin/sh\n");
    assertTrue(executable.toFile().setExecutable(true));
    var config = Files.writeString(root.resolve("servers.json"), "{}");
    var reads =
        FetchWorld.invocations(
            new Engine(executable), site, config, "sandbox", "minecraft:overworld", "0,0,1,1");
    var target = new MutationReview.ReadTarget(digest(executable), digest(config));
    var operation =
        new OperationFollowThrough.Operation(
            false, "sandbox", reads, List.of(), executable, site, null, null, target);
    var runner = new Scripted();
    runner.snapshots.add(SNAPSHOT);
    runner.failRegistry = true;
    var completed = new LinkedBlockingQueue<OperationFollowThrough.State>();
    var follow =
        new OperationFollowThrough(
            runner,
            state -> {
              if (state.phase() != OperationFollowThrough.Phase.REFRESHING) completed.add(state);
            });

    SwingUtilities.invokeAndWait(() -> follow.completed(operation, true));
    var partial = completed.poll(5, TimeUnit.SECONDS);
    assertNotNull(partial);
    assertTrue(partial.waitingForRegistry());

    SwingUtilities.invokeAndWait(() -> {
      runner.failRegistry = false;
      follow.resume();
    });
    var finished = completed.poll(5, TimeUnit.SECONDS);
    assertNotNull(finished);
    assertEquals(OperationFollowThrough.Phase.ROLLED_BACK, finished.phase());
    assertEquals(
        List.of(
            List.of(
                reads.getFirst().withReadTarget(target), reads.getLast().withReadTarget(target)),
            List.of(reads.getLast().withReadTarget(target))),
        runner.reads);
  }

  private static String digest(Path file) throws Exception {
    return HexFormat.of()
        .formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
  }

  @ParameterizedTest(name = "refresh automatically: {0}")
  @ValueSource(booleans = {true, false})
  void anApplyIsReadAgainAndEachOfItsReceiptsCheckedAgainstThatRead(boolean automatic) {
    var runner = new Scripted();
    var phases = new ArrayList<OperationFollowThrough.Phase>();
    var follow = new OperationFollowThrough(runner, state -> phases.add(state.phase()));
    runner.snapshots.add(SNAPSHOT);
    runner.checks.add(new CheckEvents.Landed("p-1", null, null));
    runner.checks.add(new CheckEvents.Landed("p-1", null, null));

    follow.completed(apply("r-000000000001", "r-000000000002"), automatic);
    if (!automatic) {
      assertEquals(List.of(OperationFollowThrough.Phase.DEFERRED), phases);
      assertEquals(List.of(READS.getFirst(), READS.getLast()), follow.state().outstandingReads());
      assertEquals(List.of("r-000000000001", "r-000000000002"), follow.state().unchecked());
      assertTrue(runner.reads.isEmpty());
      assertTrue(runner.checked.isEmpty());
      phases.clear();
      follow.resume();
    }

    assertEquals(List.of(READS), runner.reads);
    assertEquals(
        List.of("r-000000000001 " + SNAPSHOT, "r-000000000002 " + SNAPSHOT), runner.checked);
    assertEquals(OperationFollowThrough.Phase.MATCH, follow.state().phase());
    assertEquals(
        "Applied and verified on sandbox. All 2 applied changes match snapshot abababab.",
        follow.state().text());
    assertEquals(
        List.of(
            OperationFollowThrough.Phase.REFRESHING,
            OperationFollowThrough.Phase.VERIFYING,
            OperationFollowThrough.Phase.VERIFYING,
            OperationFollowThrough.Phase.MATCH),
        phases);
    assertNotNull(follow.unavailableReason(), "a checked operation has nothing left to run");
  }

  @Test
  void aFailedReadLeavesTheWriteStandingAndARetryRunsOnlyTheSameReads() {
    var runner = new Scripted();
    var follow = new OperationFollowThrough(runner, state -> {});
    runner.snapshots.add(null);

    follow.completed(apply("r-000000000001"), true);

    assertEquals(OperationFollowThrough.Phase.READ_FAILED, follow.state().phase());
    assertTrue(follow.state().text().startsWith("Applied on sandbox. Studio couldn’t refresh"));
    assertTrue(follow.state().text().contains("both the world snapshot and block list"));
    assertTrue(runner.checked.isEmpty(), "nothing is checked against an older snapshot");
    assertNull(follow.unavailableReason());

    runner.snapshots.add(SNAPSHOT);
    runner.checks.add(new CheckEvents.Differs("p-1", "cells", 3));
    follow.resume();

    assertEquals(List.of(READS, READS), runner.reads);
    assertEquals(List.of("r-000000000001 " + SNAPSHOT), runner.checked);
    assertEquals(OperationFollowThrough.Phase.DIFFERENCES, follow.state().phase());
    assertEquals(
        "Applied on sandbox. 1 of 1 applied change differs from snapshot abababab. Open the check in Run"
            + " for the cells.",
        follow.state().text());
  }

  @Test
  void aCheckThatDidNotFinishIsRetriedAloneWithoutReadingTheWorldAgain() {
    var runner = new Scripted();
    var follow = new OperationFollowThrough(runner, state -> {});
    runner.snapshots.add(SNAPSHOT);
    runner.checks.add(new CheckEvents.Landed("p-1", null, null));
    runner.checks.add(null);

    follow.completed(apply("r-000000000001", "r-000000000002"), true);

    assertEquals(OperationFollowThrough.Phase.CHECK_FAILED, follow.state().phase());
    assertEquals(List.of("r-000000000002"), follow.state().unchecked());

    runner.checks.add(new CheckEvents.Landed("p-1", null, null));
    follow.resume();

    assertEquals(1, runner.reads.size(), "the retry reached no server");
    assertEquals(
        List.of(
            "r-000000000001 " + SNAPSHOT,
            "r-000000000002 " + SNAPSHOT,
            "r-000000000002 " + SNAPSHOT),
        runner.checked);
    // The first receipt landed in the first attempt; the retry covered only what was left.
    assertEquals(OperationFollowThrough.Phase.MATCH, follow.state().phase());
  }

  @Test
  void aRetryKeepsEarlierDifferencesAndChecksOnlyTheOutstandingReceipt() {
    var runner = new Scripted();
    var follow = new OperationFollowThrough(runner, state -> {});
    runner.snapshots.add(SNAPSHOT);
    runner.checks.add(new CheckEvents.Differs("p-1", "cells_differing", 3));
    runner.checks.add(null);
    runner.checks.add(new CheckEvents.Landed("p-1", null, null));
    follow.completed(apply("r-000000000001", "r-000000000002", "r-000000000003"), true);

    assertEquals(List.of("r-000000000001"), follow.state().differences());
    assertEquals(List.of("r-000000000002"), follow.state().unchecked());
    assertTrue(follow.state().text().contains("1 of 3 applied changes differ"));
    runner.checks.add(new CheckEvents.Landed("p-1", null, null));
    follow.resume();

    assertEquals(OperationFollowThrough.Phase.DIFFERENCES, follow.state().phase());
    assertTrue(follow.state().text().contains("1 of 3 applied changes differ"));
    assertEquals("r-000000000002 " + SNAPSHOT, runner.checked.getLast());
    assertEquals(4, runner.checked.size());
    assertEquals(1, runner.reads.size());
  }

  @Test
  void aWrongPlanOrClaimedCellsCannotVerifyAnApply() {
    var runner = new Scripted();
    var follow = new OperationFollowThrough(runner, state -> {});
    var operation =
        new OperationFollowThrough.Operation(
            true,
            "sandbox",
            READS,
            List.of("r-000000000001", "r-000000000002"),
            Path.of("/bin/ae"),
            SITE,
            "p-1234567890abcdef",
            null,
            null);
    runner.snapshots.add(SNAPSHOT);
    runner.checks.add(new CheckEvents.Landed("p-0000000000000000", null, null));
    runner.checks.add(new CheckEvents.Landed(operation.plan(), 3L, 7L));

    follow.completed(operation, true);

    assertEquals(OperationFollowThrough.Phase.CHECK_FAILED, follow.state().phase());
    assertEquals(operation.receipts(), follow.state().unchecked());
    assertTrue(follow.state().differences().isEmpty());
  }

  @ParameterizedTest
  @ValueSource(longs = {0, 1})
  void claimedWritesLeaveAnApplyUncheckedEvenWhenTheEngineReportsLanded(long judged) {
    var runner = new Scripted();
    var follow = new OperationFollowThrough(runner, state -> {});
    var operation = apply("r-000000000001");
    runner.snapshots.add(SNAPSHOT);
    runner.checks.add(new CheckEvents.Landed("p-1234567890abcdef", 2L, judged));

    follow.completed(operation, true);

    assertEquals(OperationFollowThrough.Phase.INCOMPLETE, follow.state().phase());
    assertEquals(operation.receipts(), follow.state().unchecked());
    assertTrue(follow.state().differences().isEmpty());
  }

  @Test
  void aDeferredReadWaitsForTheBuilderAndARollBackIsNeverSentToCheck() {
    var runner = new Scripted();
    var follow = new OperationFollowThrough(runner, state -> {});

    follow.completed(
        new OperationFollowThrough.Operation(
            false, "sandbox", READS, List.of(), Path.of("/bin/ae"), SITE),
        false);

    assertEquals(OperationFollowThrough.Phase.DEFERRED, follow.state().phase());
    assertTrue(follow.state().text().contains("Snapshot refresh is pending"));
    assertTrue(runner.reads.isEmpty());

    runner.snapshots.add(SNAPSHOT);
    follow.resume();

    assertEquals(OperationFollowThrough.Phase.ROLLED_BACK, follow.state().phase());
    assertTrue(runner.checked.isEmpty());
    assertTrue(follow.state().text().contains("The saved rollback details are incomplete"));
  }

  @Test
  void aCheckTheEngineDeclinedIsCountedAsUncheckedNotAsAMatch() {
    var runner = new Scripted();
    var follow = new OperationFollowThrough(runner, state -> {});
    runner.snapshots.add(SNAPSHOT);
    runner.checks.add(new CheckEvents.NotChecked(List.of()));

    follow.completed(apply("r-000000000001"), true);

    assertEquals(OperationFollowThrough.Phase.INCOMPLETE, follow.state().phase());
    assertEquals(List.of("r-000000000001"), follow.state().unchecked());
    assertTrue(follow.state().text().contains("1 of 1 applied change was not checked"));
  }

  @Test
  void whatIsLeftToVerifyIsKeptForTheNextSessionAndNothingRunsWhenItComesBack() {
    var runner = new Scripted();
    var follow = new OperationFollowThrough(runner, state -> {});
    var reads =
        List.of(
            new Invocation(
                Path.of("/bin/ae"),
                SITE,
                List.of(
                    "--json",
                    "fetch",
                    "snapshot",
                    "--servers",
                    "/m/servers.json",
                    "--server",
                    "sandbox",
                    "--dimension",
                    "overworld",
                    "--region",
                    "0,0,2,2")),
            new Invocation(
                Path.of("/bin/ae"),
                SITE,
                List.of(
                    "--json",
                    "fetch",
                    "registry",
                    "--servers",
                    "/m/servers.json",
                    "--server",
                    "sandbox")));
    follow.completed(
        new OperationFollowThrough.Operation(
            true, "sandbox", reads, List.of("r-000000000001"), Path.of("/bin/ae"), SITE),
        false);
    assertTrue(OperationFollowThrough.pending(follow.state()));

    var saved = OperationFollowThrough.decode(OperationFollowThrough.encode(follow.state()), SITE);
    assertNotNull(saved);
    assertEquals(follow.state().operation(), saved.operation());
    assertNull(
        OperationFollowThrough.decode(
            OperationFollowThrough.encode(follow.state()), Path.of("/sites/other")),
        "a record is only ever another site's");

    var later = new Scripted();
    var reopened = new OperationFollowThrough(later, state -> {});
    reopened.restore(saved);
    assertTrue(later.reads.isEmpty() && later.checked.isEmpty(), "nothing runs on startup");
    assertEquals(OperationFollowThrough.Phase.INCOMPLETE, reopened.state().phase());
    assertTrue(reopened.state().text().contains("Open Fetch world"));
    assertNotNull(reopened.unavailableReason(), "legacy records have no reviewed target");

    var engine = new org.assemblyengine.studio.cli.Engine(Path.of("/bin/ae"));
    var reviewed =
        new OperationFollowThrough.Operation(
            true,
            "sandbox",
            reads.stream().map(read -> read.with(engine)).toList(),
            List.of("r-000000000001"),
            engine.executable(),
            SITE,
            "p-1234567890abcdef",
            SNAPSHOT,
            new org.assemblyengine.studio.cli.MutationReview.ReadTarget(SNAPSHOT, SNAPSHOT));
    follow.completed(reviewed, false);
    var savedReview =
        OperationFollowThrough.decode(OperationFollowThrough.encode(follow.state()), SITE);
    assertNotNull(savedReview);
    assertEquals(reviewed, savedReview.operation());
    reopened.restore(savedReview);
    assertEquals(OperationFollowThrough.Phase.DEFERRED, reopened.state().phase());
    assertNull(reopened.unavailableReason());
    assertTrue(later.reads.isEmpty() && later.checked.isEmpty());
  }
}
