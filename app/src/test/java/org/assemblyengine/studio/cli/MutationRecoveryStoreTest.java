package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.assemblyengine.studio.workspace.WorkspaceFrame;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MutationRecoveryStoreTest {
  @TempDir Path temporary;

  @Test
  void retainsDistinctInvocationsWithinTheLimitAndScopesReadsToTheSite() throws Exception {
    var settings = temporary.resolve("settings");
    var site = Files.createDirectories(temporary.resolve("first/site")).toRealPath();
    var otherSite = Files.createDirectories(temporary.resolve("second/site")).toRealPath();
    var store = new MutationRecoveryStore(settings);
    assertEquals(List.of(), store.readForSite(site).get(5, TimeUnit.SECONDS));
    assertFalse(Files.exists(settings), "Reading an empty journal must not create settings");

    var first = operation(site, 0);
    var other = operation(otherSite, 1);
    store.remember(first);
    store.remember(other);
    var recent = new ArrayList<MutationRecovery>();
    for (int i = 0; i < MutationRecoveryStore.MAX_RECORDS - 1; i++) {
      var command = operation(site, i + 2);
      recent.add(command);
      store.remember(command);
    }
    store.remember(recent.getFirst());

    var reopened = new MutationRecoveryStore(settings);
    assertEquals(recent, reopened.readForSite(site).get(5, TimeUnit.SECONDS));
    assertEquals(List.of(other), reopened.readForSite(otherSite).get(5, TimeUnit.SECONDS));
    assertFalse(store.saveFailed());
  }

  @Test
  void byteLimitEvictsOlderReportsAndKeepsTheLatestFromAnotherSite() throws Exception {
    var settings = temporary.resolve("settings");
    var busySite = Files.createDirectory(temporary.resolve("busy")).toRealPath();
    var quietSite = Files.createDirectory(temporary.resolve("quiet")).toRealPath();
    var stages =
        IntStream.range(0, MutationRecovery.MAX_STAGES)
            .mapToObj(i -> new MutationRecovery.Stage(i, "r-%012d".formatted(i + 1), null, 10000))
            .toList();
    var store = new MutationRecoveryStore(settings);
    var submitted = new ArrayList<MutationRecovery>();
    for (int i = 0; i < 10; i++) {
      var command = operation(busySite, i, stages);
      submitted.add(command);
      store.remember(command);
    }
    var before = store.readForSite(busySite).get(10, TimeUnit.SECONDS);
    assertTrue(before.size() >= 3, "A command of the most stages should not fill the journal");
    var latest = operation(quietSite, submitted.size(), stages);
    store.remember(latest);

    var retained = store.readForSite(busySite).get(10, TimeUnit.SECONDS);
    assertTrue(retained.size() < before.size(), "The latest report should evict older reports");
    assertEquals(submitted.subList(submitted.size() - retained.size(), submitted.size()), retained);
    assertEquals(List.of(latest), store.readForSite(quietSite).get(5, TimeUnit.SECONDS));
    assertTrue(
        Files.size(settings.resolve("mutation-recovery.json")) <= MutationRecoveryStore.MAX_BYTES);
    assertFalse(store.saveFailed());
  }

  @Test
  void malformedStageFactsAreRejectedAndLaterWritesLeaveTheJournalIntact() throws Exception {
    var settings = temporary.resolve("settings");
    var site = Files.createDirectory(temporary.resolve("site")).toRealPath();
    var store = new MutationRecoveryStore(settings);
    store.remember(operation(site, 0));
    MutationRecoveryStore.flushWrites().get(5, TimeUnit.SECONDS);
    var file = settings.resolve("mutation-recovery.json");
    var damaged = Files.readString(file).replace("r-000000000002", "r-000000000001");
    Files.writeString(file, damaged);

    assertThrows(ExecutionException.class, () -> store.readForSite(site).get(5, TimeUnit.SECONDS));
    store.remember(operation(site, 1));
    MutationRecoveryStore.flushWrites().get(5, TimeUnit.SECONDS);
    assertTrue(store.saveFailed());
    assertEquals(damaged, Files.readString(file));
  }

  @Test
  void aLockHeldByAnotherStudioCannotKeepTheQueueOrQuitWaiting() throws Exception {
    var site = Files.createDirectory(temporary.resolve("site")).toRealPath();
    var settings = temporary.resolve("settings");
    var blocked = new MutationRecoveryStore(settings);
    var independent = new MutationRecoveryStore(temporary.resolve("other-settings"));
    var previous = operation(site, 0);
    blocked.remember(previous);
    MutationRecoveryStore.flushWrites().get(5, TimeUnit.SECONDS);

    var lockHolder = holdLock(settings.resolve("mutation-recovery.lock"));
    try {
      awaitLock(lockHolder);
      blocked.remember(operation(site, 1));
      var queued = operation(site, 2);
      independent.remember(queued);
      var blockedRead = blocked.readForSite(site);
      var independentRead = independent.readForSite(site);
      var quit = new CompletableFuture<Void>();
      WorkspaceFrame.closeWrites(CompletableFuture.completedFuture(null))
          .finishQuit(() -> quit.complete(null));

      quit.get(5, TimeUnit.SECONDS);
      assertEquals(List.of(previous), blockedRead.get(5, TimeUnit.SECONDS));
      assertEquals(List.of(queued), independentRead.get(5, TimeUnit.SECONDS));
      assertTrue(blocked.saveFailed());
      assertFalse(independent.saveFailed());
      assertTrue(lockHolder.isAlive(), "The other Studio must still hold the lock");
    } finally {
      lockHolder.destroyForcibly();
      assertTrue(lockHolder.waitFor(5, TimeUnit.SECONDS), "Lock fixture did not exit");
    }
  }

  private static Process holdLock(Path lock) throws Exception {
    var classes =
        Path.of(LockHolder.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    return new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-cp",
            classes.toString(),
            LockHolder.class.getName(),
            lock.toString())
        .redirectErrorStream(true)
        .start();
  }

  private static void awaitLock(Process process) throws Exception {
    var ready =
        CompletableFuture.supplyAsync(
            () -> {
              try {
                return process.inputReader().readLine();
              } catch (IOException failure) {
                throw new UncheckedIOException(failure);
              }
            },
            Thread::startVirtualThread);
    assertEquals("locked", ready.get(5, TimeUnit.SECONDS));
  }

  public static final class LockHolder {
    public static void main(String[] args) throws IOException {
      try (var channel = FileChannel.open(Path.of(args[0]), StandardOpenOption.WRITE)) {
        if (channel.tryLock() == null)
          throw new IllegalStateException("Could not acquire fixture lock");
        System.out.println("locked");
        System.in.read();
      }
    }
  }

  private static MutationRecovery operation(Path site, int sequence) {
    return operation(
        site,
        sequence,
        List.of(
            new MutationRecovery.Stage(0, "r-000000000001", null, 10),
            new MutationRecovery.Stage(1, "r-000000000002", null, 6)));
  }

  private static MutationRecovery operation(
      Path site, int sequence, List<MutationRecovery.Stage> stages) {
    return new MutationRecovery(
        new UUID(0, sequence),
        MutationRecovery.siteKey(site),
        Instant.EPOCH.plusSeconds(sequence),
        MutationReview.Mode.APPLY,
        "sandbox",
        "p-49bcd844612d72ac",
        null,
        null,
        MutationOutcome.Status.REPORTED_FAULT,
        stages);
  }
}
