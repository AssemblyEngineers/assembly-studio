package org.assemblyengine.studio.extensions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(20)
class ExtensionConsentTest {
  private static final String NAME = "Footpaths";
  private static final String FINGERPRINT = "sha256:" + "a".repeat(64);
  private static final String OTHER_FINGERPRINT = "sha256:" + "b".repeat(64);

  @TempDir Path preferences;
  private final LinkedBlockingQueue<Runnable> diskTasks = new LinkedBlockingQueue<>();

  @Test
  void forgetRetiresAnAllowSharedByTwoWorkspaceOpens() throws Exception {
    var gated = new ExtensionConsent(preferences, diskTasks::add);
    var other = new ExtensionConsent(preferences.resolve("unused/.."));
    var pending = gated.request(NAME, FINGERPRINT, (name, digest) -> true);
    var shared =
        other.request(NAME, FINGERPRINT, (name, digest) -> fail("The same bytes already asked"));
    assertSame(pending, shared);
    nextDiskTask().run();
    Runnable delayedSave = nextDiskTask();

    other.forget(FINGERPRINT).get(5, TimeUnit.SECONDS);
    assertFalse(shared.current());
    assertFalse(shared.answer().get(5, TimeUnit.SECONDS));
    delayedSave.run();
    assertTrue(other.remembered().isEmpty());

    var fresh = other.request(NAME, FINGERPRINT, (name, digest) -> false);
    assertTrue(fresh.current());
    assertFalse(fresh.answer().get(5, TimeUnit.SECONDS));
    assertEquals(
        List.of(new ExtensionConsent.Remembered(NAME, FINGERPRINT, false)), other.remembered());
  }

  @Test
  void confirmedChangesRunInOrderEvenWhenTheFirstWriteFails() throws Exception {
    Files.writeString(decisionFile(), "{}");
    var gated = new ExtensionConsent(preferences, diskTasks::add);
    var other = new ExtensionConsent(preferences);
    var disable = gated.disable(FINGERPRINT);
    var forget = other.forget(FINGERPRINT);
    var reopened = other.request(NAME, FINGERPRINT, (name, digest) -> true);

    assertFalse(forget.isDone());
    assertFalse(reopened.answer().isDone());
    assertTrue(
        other
            .request(NAME, OTHER_FINGERPRINT, (name, digest) -> true)
            .answer()
            .get(5, TimeUnit.SECONDS),
        "A different fingerprint must not wait for this write");
    nextDiskTask().run();

    var failure = assertThrows(ExecutionException.class, () -> disable.get(5, TimeUnit.SECONDS));
    assertInstanceOf(UncheckedIOException.class, failure.getCause());
    forget.get(5, TimeUnit.SECONDS);
    assertTrue(reopened.answer().get(5, TimeUnit.SECONDS));
    assertTrue(other.remembered().stream().allMatch(ExtensionConsent.Remembered::allowed));
    assertEquals(2, other.remembered().size());
  }

  @Test
  void aFailedWriteStillRetiresAllLoadDecisionsForTheOldRevision() throws Exception {
    var store = new ExtensionConsent(preferences);
    var first = store.request(NAME, FINGERPRINT, (name, digest) -> false);
    assertFalse(first.answer().get(5, TimeUnit.SECONDS));
    var repeated = store.request(NAME, FINGERPRINT, (name, digest) -> fail("A refusal is saved"));
    assertNotSame(first, repeated);
    assertFalse(repeated.answer().get(5, TimeUnit.SECONDS));
    var unrelated = store.request(NAME, OTHER_FINGERPRINT, (name, digest) -> false);
    assertFalse(unrelated.answer().get(5, TimeUnit.SECONDS));

    var notifications = new ArrayList<String>();
    SwingUtilities.invokeAndWait(() -> {
      first.onRetired(() -> {
        assertTrue(SwingUtilities.isEventDispatchThread());
        notifications.add("first");
      });
      repeated.onRetired(() -> notifications.add("repeated"));
      unrelated.onRetired(() -> notifications.add("unrelated"));
    });
    Files.writeString(decisionFile(), "{}");
    var gated = new ExtensionConsent(preferences, diskTasks::add);
    var disable = gated.disable(FINGERPRINT);
    SwingUtilities.invokeAndWait(() -> assertEquals(List.of("first", "repeated"), notifications));
    assertFalse(disable.isDone());
    assertTrue(unrelated.current());

    nextDiskTask().run();
    var failure = assertThrows(ExecutionException.class, () -> disable.get(5, TimeUnit.SECONDS));
    assertInstanceOf(UncheckedIOException.class, failure.getCause());
    store.forget(FINGERPRINT).get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> assertEquals(List.of("first", "repeated"), notifications));
    store.forget(OTHER_FINGERPRINT).get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(
        () -> assertEquals(List.of("first", "repeated", "unrelated"), notifications));
  }

  @Test
  void retirementCanBeUnsubscribedBeforeOrAfterDeliveryIsQueued() throws Exception {
    var store = new ExtensionConsent(preferences);
    var decision = store.request(NAME, FINGERPRINT, (name, digest) -> true);
    assertTrue(decision.answer().get(5, TimeUnit.SECONDS));
    var gated = new ExtensionConsent(preferences, diskTasks::add);
    var written = new AtomicReference<CompletableFuture<Void>>();
    var early = new AtomicInteger();
    var late = new AtomicInteger();
    SwingUtilities.invokeAndWait(() -> {
      decision.onRetired(early::incrementAndGet).close();
      var queued = decision.onRetired(early::incrementAndGet);
      written.set(gated.forget(FINGERPRINT));
      queued.close();
      decision.onRetired(early::incrementAndGet).close();
      decision.onRetired(late::incrementAndGet);
      assertEquals(0, late.get(), "Registration must never call the listener inline");
    });
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(0, early.get());
      assertEquals(1, late.get(), "A registration racing retirement still refreshes");
    });
    nextDiskTask().run();
    written.get().get(5, TimeUnit.SECONDS);
  }

  @Test
  void aFailedPromptReleasesTheFingerprintForTheNextOpen() throws Exception {
    var store = new ExtensionConsent(preferences);
    var problem = new IllegalStateException("Could not show the question");
    var failed =
        store.request(
            NAME,
            FINGERPRINT,
            (name, digest) -> {
              throw problem;
            });
    var failure =
        assertThrows(ExecutionException.class, () -> failed.answer().get(5, TimeUnit.SECONDS));
    assertSame(problem, failure.getCause());
    assertTrue(store.remembered().isEmpty());
    assertTrue(
        store.request(NAME, FINGERPRINT, (name, digest) -> true).answer().get(5, TimeUnit.SECONDS));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void refusalPrevailsWhenAnotherProcessSavesDuringThePrompt(boolean allowed) throws Exception {
    var gated = new ExtensionConsent(preferences, diskTasks::add);
    var pending = gated.request(NAME, FINGERPRINT, (name, digest) -> allowed);
    nextDiskTask().run();
    Runnable delayedSave = nextDiskTask();
    // Change the saved decision without sharing this JVM's pending decision.
    Files.writeString(decisionFile(), "{\"name\":\"Footpaths\",\"allowed\":" + !allowed + "}\n");
    delayedSave.run();

    assertFalse(pending.answer().get(5, TimeUnit.SECONDS));
    assertEquals(
        List.of(new ExtensionConsent.Remembered(NAME, FINGERPRINT, false)), gated.remembered());
  }

  @Test
  void onlyTheOffersThatAreLeftReachTheirAskersAndTheLastOneToGoCancelsTheRequest()
      throws Exception {
    var gated = new ExtensionConsent(preferences, diskTasks::add);
    var firstOffers = new LinkedBlockingQueue<Runnable>();
    var secondOffers = new LinkedBlockingQueue<Runnable>();
    Executor first = firstOffers::add;
    Executor second = secondOffers::add;
    var abandoned = gated.request(NAME, FINGERPRINT, (name, digest) -> fail("Gone"), first);
    assertSame(abandoned, gated.request(NAME, FINGERPRINT, (name, digest) -> fail("Gone"), second));

    abandoned.withdraw(first);
    assertFalse(abandoned.answer().isDone());
    abandoned.withdraw(second);
    var failure =
        assertThrows(ExecutionException.class, () -> abandoned.answer().get(5, TimeUnit.SECONDS));
    assertInstanceOf(CancellationException.class, failure.getCause());

    var fresh = gated.request(NAME, FINGERPRINT, (name, digest) -> true, second);
    assertNotSame(abandoned, fresh);
    var other = gated.request(NAME, FINGERPRINT, (name, digest) -> fail("Gone"), first);
    other.withdraw(first);
    nextDiskTask().run();
    nextDiskTask().run();
    assertTrue(firstOffers.isEmpty(), "A withdrawn offer must not reach its asker");
    assertEquals(1, secondOffers.size(), "The abandoned request must not ask either");
  }

  @Test
  void everyOfferIsWithItsAskerOnceTheSavedAnswerIsLookedUp() throws Exception {
    var gated = new ExtensionConsent(preferences, diskTasks::add);
    var firstOffers = new LinkedBlockingQueue<Runnable>();
    var secondOffers = new LinkedBlockingQueue<Runnable>();
    var lateOffers = new LinkedBlockingQueue<Runnable>();
    var pending = gated.request(NAME, FINGERPRINT, (name, digest) -> true, firstOffers::add);
    gated.request(NAME, FINGERPRINT, (name, digest) -> true, secondOffers::add);
    assertFalse(pending.lookedUp().isDone());
    assertTrue(firstOffers.isEmpty() && secondOffers.isEmpty());

    nextDiskTask().run();
    assertTrue(pending.lookedUp().isDone());
    assertEquals(1, firstOffers.size());
    assertEquals(1, secondOffers.size());
    gated.request(NAME, FINGERPRINT, (name, digest) -> true, lateOffers::add);
    assertEquals(1, lateOffers.size(), "A later request hands its offer over before it returns");
  }

  private Path decisionFile() {
    return preferences.resolve(FINGERPRINT.substring(7) + ".decision");
  }

  private Runnable nextDiskTask() throws InterruptedException {
    Runnable task = diskTasks.poll(5, TimeUnit.SECONDS);
    assertNotNull(task, "Expected background consent work");
    return task;
  }
}
