package org.assemblyengine.studio.workspace.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// The draft compares an attached note's file with the disk while it is held. A slow folder must
/// never hold up the window, and an answer that arrives after the draft moved on is dropped.
@Timeout(60)
class AgentDraftTest {
  private static final AgentDraft.FileStamp ATTACHED = new AgentDraft.FileStamp(1_000, 10);
  private static final AgentDraft.FileStamp EDITED = new AgentDraft.FileStamp(2_000, 12);

  @TempDir Path site;

  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  /// Stands for a network folder: a read off the event thread waits until the test lets it go.
  private static final class SlowFolder implements Function<Path, AgentDraft.FileStamp> {
    final AtomicReference<AgentDraft.FileStamp> onDisk = new AtomicReference<>(ATTACHED);
    final AtomicInteger started = new AtomicInteger();
    final AtomicInteger inFlight = new AtomicInteger();
    final AtomicInteger mostAtOnce = new AtomicInteger();
    final CountDownLatch entered = new CountDownLatch(1);
    volatile CountDownLatch release = new CountDownLatch(1);
    volatile boolean slow;

    @Override
    public AgentDraft.FileStamp apply(Path file) {
      if (!slow) return onDisk.get();
      // The stamp is read on entry, as a slow stat would report what the file was then.
      var seen = onDisk.get();
      started.incrementAndGet();
      mostAtOnce.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
      entered.countDown();
      try {
        release.await(10, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      } finally {
        inFlight.decrementAndGet();
      }
      return seen;
    }
  }

  private static Annotation noteOnFile(String id) {
    return new Annotation(
        id,
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Annotation.Status.OPEN,
        Optional.empty(),
        Optional.of("site.ae"),
        Optional.of(3),
        Optional.empty(),
        "Check this line",
        false);
  }

  private AgentDraft draft(SlowFolder folder, Annotation note, AtomicInteger changes)
      throws Exception {
    var holder = new AtomicReference<AgentDraft>();
    SwingUtilities.invokeAndWait(() -> {
      var draft =
          new AgentDraft(site, () -> List.of(note), () -> "", changes::incrementAndGet, folder);
      draft.watchNotes(listener -> () -> {});
      draft.attach(note);
      holder.set(draft);
    });
    // Attaching reads the file off the event thread too, so let that first read land while the
    // folder is still fast.
    awaitSettled(holder.get());
    folder.slow = true;
    return holder.get();
  }

  private static void awaitSettled(AgentDraft draft) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    var reason = new AtomicReference<String>();
    do {
      SwingUtilities.invokeAndWait(() -> reason.set(draft.stale()));
      if (reason.get() == null) return;
      Thread.sleep(20);
    } while (System.nanoTime() < deadline);
    assertEquals(null, reason.get(), "The attachment never finished loading");
  }

  @Test
  void attachingAndRefreshingReadTheFileOffTheEventThread() throws Exception {
    var folder = new SlowFolder();
    folder.slow = true;
    var note = noteOnFile("n1");
    var changes = new AtomicInteger();
    var holder = new AtomicReference<AgentDraft>();
    var reason = new AtomicReference<String>();
    // A read on the event thread would hold invokeAndWait until the 10 second release timeout.
    long start = System.nanoTime();
    SwingUtilities.invokeAndWait(() -> {
      var draft =
          new AgentDraft(site, () -> List.of(note), () -> "", changes::incrementAndGet, folder);
      draft.attach(note);
      reason.set(draft.stale());
      holder.set(draft);
    });
    assertTrue(
        System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5), "Attach waited for the disk");
    assertEquals(AgentDraft.PENDING_REASON, reason.get());
    assertTrue(folder.entered.await(5, TimeUnit.SECONDS));
    assertEventThreadAnswers();
    folder.release.countDown();
    awaitSettled(holder.get());
    folder.release = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> holder.get().refresh("n1"));
    assertEventThreadAnswers();
    SwingUtilities.invokeAndWait(() -> reason.set(holder.get().stale()));
    assertEquals(AgentDraft.PENDING_REASON, reason.get());
    folder.release.countDown();
    awaitSettled(holder.get());
    SwingUtilities.invokeAndWait(holder.get()::close);
  }

  @Test
  void aStampThatLandsAfterCloseIsDropped() throws Exception {
    var folder = new SlowFolder();
    folder.slow = true;
    var note = noteOnFile("n1");
    var changes = new AtomicInteger();
    var holder = new AtomicReference<AgentDraft>();
    SwingUtilities.invokeAndWait(() -> {
      var draft =
          new AgentDraft(site, () -> List.of(note), () -> "", changes::incrementAndGet, folder);
      draft.attach(note);
      holder.set(draft);
    });
    assertTrue(folder.entered.await(5, TimeUnit.SECONDS));
    var before = new AtomicInteger();
    SwingUtilities.invokeAndWait(() -> {
      holder.get().close();
      before.set(changes.get());
    });
    folder.release.countDown();
    Thread.sleep(500);
    assertEventThreadAnswers();
    assertEquals(before.get(), changes.get(), "A closed draft applied a stamp");
  }

  private static void assertEventThreadAnswers() throws Exception {
    var answered = new CompletableFuture<Void>();
    SwingUtilities.invokeLater(() -> answered.complete(null));
    answered.get(2, TimeUnit.SECONDS);
  }

  private static AgentDraft.Freshness freshness(AgentDraft draft, String id) throws Exception {
    var seen = new AtomicReference<AgentDraft.Freshness>();
    SwingUtilities.invokeAndWait(() -> seen.set(draft.freshness(id)));
    return seen.get();
  }

  @Test
  void fileOnlyReviewCommentsTrackThePhysicalDesignAfterConversion() throws Exception {
    var fixture =
        EarthworksSite.copyTo(
            site.resolve("site"), EarthworksSite.Contents.SAVED_WITHOUT_STUDIO_STATE);
    var root = fixture.site();
    var legacy =
        Annotations.append(
            root,
            1,
            Optional.empty(),
            Optional.of("grade.ae"),
            Optional.of(3),
            "Check the original");
    var ambiguous =
        Annotations.append(
            root,
            1,
            Optional.empty(),
            Optional.of("bay/grade.ae"),
            Optional.of(3),
            "Check the nested design");
    WorldServeFixture.convert(fixture.engine(), root);
    // Conversion reserves the assembly directory. A nested design can appear afterward.
    var nested = Files.createDirectories(root.resolve("bay/bay")).resolve("grade.ae");
    Files.writeString(nested, "cells sample {}");
    var world = WorldServeFixture.scope(fixture.engine(), root).world();
    var notes = new Annotations(root, world);
    var current =
        notes.append(
            2,
            Optional.empty(),
            Optional.of("bay/grade.ae"),
            Optional.of(3),
            "Check the new design");
    assertTrue(notes.read().getLast().physicalFile());
    assertFalse(notes.read().get(1).physicalFile());
    assertTrue(Files.isRegularFile(root.resolve("bay/bay/grade.ae")));
    var holder = new AtomicReference<AgentDraft>();
    SwingUtilities.invokeAndWait(() -> {
      var draft =
          new AgentDraft(root, () -> List.of(legacy, ambiguous, current), () -> "", () -> {});
      draft.world(world);
      draft.attach(legacy);
      draft.attach(current);
      holder.set(draft);
    });
    var draft = holder.get();
    try {
      awaitSettled(draft);
      Files.writeString(root.resolve("bay/grade.ae"), "changed");
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (freshness(draft, current.id()) != AgentDraft.Freshness.FILE_CHANGED
          && System.nanoTime() < deadline) Thread.sleep(20);
      assertEquals(AgentDraft.Freshness.FILE_CHANGED, freshness(draft, current.id()));
      assertEquals(AgentDraft.Freshness.FILE_CHANGED, freshness(draft, legacy.id()));
      SwingUtilities.invokeAndWait(() -> draft.attach(ambiguous));
      deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (freshness(draft, ambiguous.id()) != AgentDraft.Freshness.FILE_AMBIGUOUS
          && System.nanoTime() < deadline) Thread.sleep(20);
      assertEquals(AgentDraft.Freshness.FILE_AMBIGUOUS, freshness(draft, ambiguous.id()));
    } finally {
      SwingUtilities.invokeAndWait(draft::close);
    }
  }

  @Test
  void aSlowFolderIsReadOffTheEventThreadOneReadAtATime() throws Exception {
    var folder = new SlowFolder();
    var note = noteOnFile("n1");
    var draft = draft(folder, note, new AtomicInteger());
    assertTrue(folder.entered.await(5, TimeUnit.SECONDS), "The timer never read the file");
    assertEventThreadAnswers();
    // Several ticks pass while the first read is still waiting on the folder.
    Thread.sleep(2_500);
    assertEquals(1, folder.started.get(), "A tick started a read while one was in flight");
    folder.onDisk.set(EDITED);
    folder.release.countDown();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (freshness(draft, "n1") != AgentDraft.Freshness.FILE_CHANGED
        && System.nanoTime() < deadline) Thread.sleep(20);
    assertEquals(AgentDraft.Freshness.FILE_CHANGED, freshness(draft, "n1"));
    assertEquals(1, folder.mostAtOnce.get());
    SwingUtilities.invokeAndWait(draft::close);
  }

  @Test
  void anAnswerThatArrivesAfterARefreshIsDropped() throws Exception {
    var folder = new SlowFolder();
    var note = noteOnFile("n1");
    var draft = draft(folder, note, new AtomicInteger());
    assertTrue(folder.entered.await(5, TimeUnit.SECONDS));
    // The file changes, and the builder refreshes the attachment, while the old read waits.
    folder.slow = false;
    folder.onDisk.set(EDITED);
    var first = folder.release;
    folder.release = new CountDownLatch(0);
    SwingUtilities.invokeAndWait(() -> draft.refresh("n1"));
    assertEquals(AgentDraft.Freshness.CURRENT, freshness(draft, "n1"));
    folder.slow = true;
    first.countDown();
    // The late answer still says the file is as it was before the refresh.
    for (int i = 0; i < 20; i++) {
      assertEquals(AgentDraft.Freshness.CURRENT, freshness(draft, "n1"));
      Thread.sleep(50);
    }
    SwingUtilities.invokeAndWait(draft::close);
  }

  @Test
  void anAnswerThatArrivesAfterCloseIsDropped() throws Exception {
    var folder = new SlowFolder();
    var note = noteOnFile("n1");
    var changes = new AtomicInteger();
    var draft = draft(folder, note, changes);
    assertTrue(folder.entered.await(5, TimeUnit.SECONDS));
    var before = new AtomicInteger();
    var closedFreshness = new AtomicReference<AgentDraft.Freshness>();
    SwingUtilities.invokeAndWait(() -> {
      draft.close();
      before.set(changes.get());
    });
    folder.onDisk.set(EDITED);
    folder.release.countDown();
    Thread.sleep(1_500);
    SwingUtilities.invokeAndWait(() -> closedFreshness.set(draft.freshness("n1")));
    assertEquals(before.get(), changes.get(), "A closed draft reported a change");
    assertEquals(AgentDraft.Freshness.CURRENT, closedFreshness.get());
    assertEquals(1, folder.started.get(), "A closed draft kept reading");
    assertFalse(folder.inFlight.get() > 0);
  }
}
