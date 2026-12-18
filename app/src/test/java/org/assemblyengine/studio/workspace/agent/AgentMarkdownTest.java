package org.assemblyengine.studio.workspace.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.agent.AgentLimits;
import org.assemblyengine.studio.agent.AgentSaid;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Markdown;
import org.assemblyengine.studio.ui.MarkdownPane;
import org.junit.jupiter.api.Test;

// A test here that waits on the event thread or on a latch fails after this bound. It never hangs.
@org.junit.jupiter.api.Timeout(600)
class AgentMarkdownTest {
  private static MarkdownPane pane() throws Exception {
    var out = new MarkdownPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      out[0] = new MarkdownPane();
      out[0].setSize(320, 10);
    });
    return out[0];
  }

  private static String text(MarkdownPane pane) {
    return pane.getText().replace("\r", "");
  }

  /// The reader fails in the worst way it can, by overflowing the stack, and the reply is shown
  /// anyway, as its plain text, with what arrives after it.
  @Test
  void aReplyTheReaderFailsOnIsShownAsPlainTextAndNotLost() throws Exception {
    var pane = pane();
    var failures = new ArrayList<RuntimeException>();
    var tries = new AtomicInteger();
    Consumer<String> overflowing =
        said -> {
          tries.incrementAndGet();
          throw new StackOverflowError("read too deep");
        };
    SwingUtilities.invokeAndWait(() -> {
      var reply = new AgentMarkdown(pane, overflowing, failures::add, () -> {});
      reply.append(AgentSaid.of("**Done.** The platform "));
      reply.flush();
      assertEquals("**Done.** The platform ", text(pane), "the reply is there as written");
      assertTrue(pane.plain());
      reply.append(AgentSaid.of("is in."));
      reply.flush();
      assertEquals("**Done.** The platform is in.", text(pane));
      assertEquals(1, tries.get(), "the reader is not tried on the same reply again");
      assertEquals(List.of(), failures, "nothing is wrong with the session");
    });
    for (RuntimeException kind :
        List.of(new IllegalStateException("bad"), new IndexOutOfBoundsException("worse"))) {
      var other = pane();
      SwingUtilities.invokeAndWait(() -> {
        var reply =
            new AgentMarkdown(
                other,
                said -> {
                  throw kind;
                },
                failures::add,
                () -> {});
        reply.append(AgentSaid.of("# Still here"));
        reply.flush();
        assertEquals("# Still here", text(other));
      });
    }
  }

  /// Each hostile reply arrives a kilobyte at a time, each part in an event of its own with the
  /// builder's events between them. Laying out is spaced, so it happens far fewer times than there
  /// are parts, the whole reply is done in bounded time, and an event of the builder's, such as the
  /// click on a permission button, never waits long behind it.
  @Test
  void hostileRepliesArrivingInPartsLeaveTheEventThreadToTheBuilder() throws Exception {
    for (var hostile : org.assemblyengine.studio.ui.MarkdownHostile.replies()) {
      var pane = pane();
      var layouts = new AtomicInteger();
      var reply = new AgentMarkdown[1];
      var laidOutAt = java.util.Collections.synchronizedList(new ArrayList<Long>());
      SwingUtilities.invokeAndWait(() ->
          reply[0] =
              new AgentMarkdown(
                  pane,
                  failure -> {},
                  () -> {
                    layouts.incrementAndGet();
                    laidOutAt.add(System.nanoTime());
                  }));
      int parts = (hostile.length() + 999) / 1000;
      var worstWait = new long[1];
      long began = System.nanoTime();
      assertTimeoutPreemptively(
          Duration.ofSeconds(60),
          () -> {
            for (int part = 0; part < parts; part++) {
              var chunk =
                  hostile.substring(part * 1000, Math.min(hostile.length(), part * 1000 + 1000));
              SwingUtilities.invokeLater(() -> reply[0].append(AgentSaid.of(chunk)));
              // The builder's own event, queued behind the part: how long until it runs.
              long asked = System.nanoTime();
              var ran = new CountDownLatch(1);
              SwingUtilities.invokeLater(ran::countDown);
              ran.await();
              worstWait[0] = Math.max(worstWait[0], System.nanoTime() - asked);
            }
            SwingUtilities.invokeAndWait(() -> reply[0].flush());
          },
          () -> hostile.length() + " characters starting " + hostile.substring(0, 12));
      long elapsedMs = (System.nanoTime() - began) / 1_000_000;
      var what = hostile.length() + " characters starting " + hostile.substring(0, 12);
      // Each layout but the last, which the end of the reply asks for, comes no sooner after the
      // one before than the least wait. This holds however slow the machine is and however the
      // elapsed time rounds, which a count of layouts against the time taken did not.
      for (int at = 1; at < laidOutAt.size() - 1; at++) {
        long gapMs = (laidOutAt.get(at) - laidOutAt.get(at - 1)) / 1_000_000;
        assertTrue(
            gapMs >= AgentMarkdown.LEAST_WAIT_MS,
            "layout "
                + at
                + " of "
                + layouts.get()
                + " came "
                + gapMs
                + " ms after the one before, in "
                + elapsedMs
                + " ms for "
                + what);
      }
      assertTrue(
          worstWait[0] < Duration.ofSeconds(5).toNanos(),
          "an event waited " + worstWait[0] / 1_000_000 + " ms behind " + what);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(hostile.length() > Markdown.LIMIT, pane.plain(), what);
        if (pane.plain()) assertEquals(hostile, text(pane), "all of " + what + " is shown");
      });
    }
  }

  @Test
  void aReplyLongerThanIsShownIsCutWithALineSayingWhereTheRestIs() throws Exception {
    var pane = pane();
    SwingUtilities.invokeAndWait(() -> {
      var reply = new AgentMarkdown(pane, failure -> {}, () -> {});
      var part = "0123456789".repeat(1_600);
      for (int sent = 0; sent < 19; sent++) {
        reply.append(AgentSaid.of(part));
        reply.flush();
      }
      var shown = text(pane);
      var cut = AgentMarkdown.CUT + " 104,000 more characters were sent and are not shown.";
      assertEquals(AgentLimits.REPLY + cut.length(), shown.length());
      assertTrue(shown.endsWith(cut));
      assertFalse(shown.substring(0, AgentLimits.REPLY).contains("This reply"));
    });
  }

  @Test
  void aHiddenCharacterInAReplyIsShownAsItsCode() throws Exception {
    var pane = pane();
    SwingUtilities.invokeAndWait(() -> {
      var reply = new AgentMarkdown(pane, failure -> {}, () -> {});
      reply.append(AgentSaid.of("Run `ls \u202Ecod.exe` then **stop\u200B**"));
      reply.flush();
      assertEquals("Run ls \\u202Ecod.exe then stop\\u200B", text(pane));
    });
  }

  @Test
  void aWaitIsNeverShorterThanTheTimeLeft() {
    assertEquals(0, AgentMarkdown.wholeMillis(0));
    assertEquals(0, AgentMarkdown.wholeMillis(-5_000_000));
    assertEquals(1, AgentMarkdown.wholeMillis(1), "a part of a millisecond is waited out");
    assertEquals(1, AgentMarkdown.wholeMillis(1_000_000));
    assertEquals(2, AgentMarkdown.wholeMillis(1_000_001));
    assertEquals(50, AgentMarkdown.wholeMillis(49_400_000));
  }
}
