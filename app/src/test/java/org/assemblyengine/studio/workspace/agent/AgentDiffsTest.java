package org.assemblyengine.studio.workspace.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.agent.AgentFields;
import org.assemblyengine.studio.agent.AgentToolText;
import org.assemblyengine.studio.agent.AgentToolText.Change;
import org.junit.jupiter.api.Test;

/// Comparing two texts is never done on the event thread, is done once for a write, and is given up
/// when it is too long or takes too long.
// A test here that waits on the event thread or on a latch fails after this bound. It never hangs.
@org.junit.jupiter.api.Timeout(60)
class AgentDiffsTest {
  private static Change change(String before, String after) {
    return AgentToolText.changes(
            AgentFields.of(
                Map.of(
                    "content",
                    List.of(
                        Map.of(
                            "type", "diff", "path", "a.ae", "oldText", before, "newText", after)))))
        .getFirst();
  }

  private static String lines(String word, int count) {
    var text = new StringBuilder();
    for (int at = 1; at <= count; at++) text.append(word).append(' ').append(at).append('\n');
    return text.toString();
  }

  /// The reviewer's case: a hundred thousand lines on each side, every one different.
  @Test
  void aHundredThousandDifferentLinesEachSideAreNotComparedAtAll() throws Exception {
    var compared = new AtomicInteger();
    var diffs =
        new AgentDiffs(
            change -> {
              compared.incrementAndGet();
              return "";
            },
            2_000);
    var huge = change(lines("old", 100_000), lines("new", 100_000));
    var shown = new String[1];
    long began = System.nanoTime();
    SwingUtilities.invokeAndWait(
        () -> shown[0] = diffs.lines(huge, () -> fail("nothing is still to come")));
    long took = (System.nanoTime() - began) / 1_000_000;
    assertTrue(took < 1_000, "the event thread was held " + took + " ms");
    assertTrue(
        shown[0].startsWith("Too long to compare. The new text starts:\n+ new 1\n"), shown[0]);
    assertTrue(shown[0].contains("\n+ new 2000\n… 98,000 more lines not shown"), shown[0]);
    assertEquals(0, compared.get());
    diffs.close();
  }

  @Test
  void aWriteIsComparedOnceOffTheEventThreadAndTheBlockIsAskedAgainWhenItIsDone() throws Exception {
    var compared = new AtomicInteger();
    var onEventThread = new AtomicInteger();
    var diffs =
        new AgentDiffs(
            change -> {
              compared.incrementAndGet();
              if (SwingUtilities.isEventDispatchThread()) onEventThread.incrementAndGet();
              return AgentToolText.diff(change);
            },
            5_000);
    var write = change("a\nb\n", "a\nB\n");
    var again = new CountDownLatch(2);
    var first = new String[2];
    SwingUtilities.invokeAndWait(() -> {
      first[0] = diffs.lines(write, again::countDown);
      // The row and the request for it both show the write, and it is compared once.
      first[1] = diffs.lines(write, again::countDown);
    });
    assertTrue(first[0].startsWith("Comparing… The new text starts:\n+ a\n+ B"));
    assertEquals(first[0], first[1]);
    assertTrue(again.await(10, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      for (int ask = 0; ask < 3; ask++)
        assertEquals("  a\n- b\n+ B", diffs.lines(write, () -> fail("it is known")));
      // The same texts again, from another message, are the same write.
      assertEquals(
          "  a\n- b\n+ B", diffs.lines(change("a\nb\n", "a\nB\n"), () -> fail("it is known")));
    });
    assertEquals(1, compared.get());
    assertEquals(0, onEventThread.get());
    diffs.close();
  }

  @Test
  void aComparisonThatTakesTooLongIsGivenUpAndSaysSo() throws Exception {
    var never = new CountDownLatch(1);
    var diffs =
        new AgentDiffs(
            change -> {
              try {
                // Bounded: were this ever run on the event thread, it must give the thread back.
                never.await(20, TimeUnit.SECONDS);
              } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
              }
              return "late";
            },
            100);
    var write = change("a\n", "b\n");
    var again = new CountDownLatch(1);
    try {
      long began = System.nanoTime();
      SwingUtilities.invokeAndWait(() -> diffs.lines(write, again::countDown));
      assertTrue((System.nanoTime() - began) / 1_000_000 < 1_000);
      assertTrue(again.await(10, TimeUnit.SECONDS), "the block is asked again when time is up");
      SwingUtilities.invokeAndWait(() ->
          assertEquals(
              "Took too long to compare. The new text starts:\n+ b",
              diffs.lines(write, () -> fail("the answer stands"))));
      never.countDown();
      SwingUtilities.invokeAndWait(() -> {});
      SwingUtilities.invokeAndWait(() ->
          assertTrue(
              diffs.lines(write, () -> {}).contains("Took too long"),
              "a late comparison does not replace what was said"));
    } finally {
      // Whatever failed, the comparison is let go, so no thread is left held for the next test.
      never.countDown();
      diffs.close();
    }
  }

  /// More writes than the comparisons that are kept, under one call: each is compared once and its
  /// lines stay. A block that has its lines does not ask again, or the answers kept would move on
  /// to other writes and every one would be compared over and over.
  @Test
  void manyWritesOfOneCallAreEachComparedOnceAndThenLeftAlone() throws Exception {
    var compared = new AtomicInteger();
    var diffs =
        new AgentDiffs(
            change -> {
              compared.incrementAndGet();
              return AgentToolText.diff(change);
            },
            5_000);
    var written = new java.util.ArrayList<Change>();
    for (int at = 0; at < 40; at++) written.add(change("a" + at + "\n", "b" + at + "\n"));
    var writes = new AgentWrites[1];
    var filled = new Runnable[1];
    SwingUtilities.invokeAndWait(() -> {
      org.assemblyengine.studio.theme.StudioTheme.install(
          org.assemblyengine.studio.theme.Theme.DARK);
      writes[0] = new AgentWrites("w", "Lines", diffs, () -> null, 8, 5);
      filled[0] = () -> writes[0].set(written, filled[0]);
      filled[0].run();
    });
    long until = System.nanoTime() + java.time.Duration.ofSeconds(30).toNanos();
    var done = new boolean[1];
    while (!done[0] && System.nanoTime() < until) {
      Thread.sleep(20);
      SwingUtilities.invokeAndWait(() -> done[0] = !writes[0].text().contains("Comparing"));
    }
    assertTrue(done[0], "every write got its lines");
    int once = compared.get();
    assertTrue(once <= 80, "40 writes were compared " + once + " times");
    Thread.sleep(300);
    SwingUtilities.invokeAndWait(() -> {
      filled[0].run();
      assertTrue(writes[0].text().contains("File: a.ae\n- a39\n+ b39"), writes[0].text());
    });
    Thread.sleep(300);
    assertEquals(once, compared.get(), "and nothing is compared again once it is shown");
    diffs.close();
  }
}
