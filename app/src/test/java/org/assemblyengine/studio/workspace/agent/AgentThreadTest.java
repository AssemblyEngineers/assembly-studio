package org.assemblyengine.studio.workspace.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.MouseEvent;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;
import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.agent.AgentLimits;
import org.assemblyengine.studio.agent.AgentProtocol.ToolCall;
import org.assemblyengine.studio.agent.AgentSaid;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// The agent decides how many rows a conversation gets. These are the floods a hostile one can
/// send, and each leaves a bounded number of rows after a bounded time on the event thread.
// A test here that waits on the event thread or on a latch fails after this bound. It never hangs.
@Timeout(240)
class AgentThreadTest {
  private static final int FLOOD = 100_000;

  private static AgentThread thread() throws Exception {
    var made = new AgentThread[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      made[0] = new AgentThread(failure -> {}, () -> null, () -> {});
      made[0].setSize(360, 600);
      made[0].nextTurn();
      made[0].said("You", "Go");
    });
    return made[0];
  }

  /// Sends `count` events to the event thread in batches, with the builder's own event between
  /// them, and answers the longest that event waited, in milliseconds.
  private static long flood(int count, IntConsumer event) throws Exception {
    long worst = 0;
    for (int from = 0; from < count; from += 500) {
      int start = from;
      int end = Math.min(count, from + 500);
      SwingUtilities.invokeLater(() -> {
        for (int at = start; at < end; at++) event.accept(at);
      });
      long asked = System.nanoTime();
      SwingUtilities.invokeAndWait(() -> {});
      worst = Math.max(worst, (System.nanoTime() - asked) / 1_000_000);
    }
    return worst;
  }

  private static List<Component> named(Container root, String name) {
    var found = new ArrayList<Component>();
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) found.add(child);
      if (child instanceof Container inner) found.addAll(named(inner, name));
    }
    return found;
  }

  @Test
  void aHundredThousandPartsThatChangeSpeakerEveryCharacterAddFewRows() throws Exception {
    var thread = thread();
    long[] worst = new long[1];
    assertTimeoutPreemptively(
        Duration.ofSeconds(60),
        () ->
            worst[0] =
                flood(
                    FLOOD,
                    at ->
                        thread.text(at % 2 == 0 ? "Agent" : "Agent thinking", AgentSaid.of("x"))));
    assertTrue(worst[0] < 5_000, "an event of the builder's waited " + worst[0] + " ms");
    SwingUtilities.invokeAndWait(() -> {
      thread.settle();
      assertEquals(
          AgentLimits.TURN_MESSAGES + 2,
          thread.rowCount(),
          "the builder's row, a row for each of the first parts, and one for the rest");
      assertEquals(AgentLimits.TURN_MESSAGES + 1, named(thread, "agentReply").size());
      var note = named(thread, "agentRunOn");
      assertEquals(1, note.size());
      assertEquals(AgentThread.RUN_ON, ((JTextComponent) note.getFirst()).getText());
      // Nothing was dropped: the rest is all in the last row.
      var replies = named(thread, "agentReply");
      var last = (JTextComponent) replies.getLast();
      assertEquals(FLOOD - AgentLimits.TURN_MESSAGES, last.getText().strip().length());
      thread.close();
    });
  }

  @Test
  void aHundredThousandToolCallsWithTheirOwnIdsGetALimitOfRowsAndACount() throws Exception {
    var thread = thread();
    long[] worst = new long[1];
    assertTimeoutPreemptively(
        Duration.ofSeconds(60),
        () ->
            worst[0] =
                flood(
                    FLOOD,
                    at ->
                        thread.call(
                            ToolCall.of(
                                Map.of(
                                    "toolCallId", "call-" + at, "kind", "read", "title", "x")))));
    assertTrue(worst[0] < 5_000, "an event of the builder's waited " + worst[0] + " ms");
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(
          AgentLimits.TURN_CALLS + 3,
          thread.rowCount(),
          "the builder's row, the run's summary, the calls that get one, and the row that counts"
              + " the rest");
      var more = (JLabel) named(thread, "agentMoreCalls").getFirst();
      assertEquals(
          String.format(
              "%,d more tool calls or updates in this turn have no row.",
              FLOOD - AgentLimits.TURN_CALLS),
          more.getText());
      assertNotNull(thread.row("call-0"));
      assertNull(thread.row("call-" + (FLOOD - 1)));
      // A request for permission always has a row to be answered in.
      var asked = thread.callFor(ToolCall.of(Map.of("toolCallId", "asks", "kind", "execute")));
      assertSame(asked, thread.row("asks"));
      thread.close();
    });
  }

  @Test
  void theOldestRowsOfALongConversationFoldIntoOneThatCountsThem() throws Exception {
    var thread = thread();
    SwingUtilities.invokeAndWait(() -> {
      var waits = thread.callFor(ToolCall.of(Map.of("toolCallId", "waits", "kind", "execute")));
      waits.asking(true);
      for (int turn = 0; turn < 1_000; turn++) {
        thread.nextTurn();
        thread.said("You", "Turn " + turn);
        thread.text("Agent", AgentSaid.of("Done " + turn));
      }
      thread.settle();
      assertEquals(AgentLimits.ROWS + 1, thread.rowCount(), "the rows kept and the count");
      var earlier = (JLabel) named(thread, "agentEarlierRows").getFirst();
      assertEquals("1,603 earlier rows are not shown.", earlier.getText());
      assertSame(earlier, ((Container) thread.getComponent(0)).getComponent(0));
      assertTrue(
          SwingUtilities.isDescendingFrom(waits, thread),
          "a row that waits for an answer is never folded");
      var last = named(thread, "agentReply").getLast();
      assertEquals("Done 999", ((JTextComponent) last).getText().strip());
      thread.close();
    });
  }

  /// The heading of a row, what a screen reader is told of it, and the details its Copy button puts
  /// on the clipboard all hold the agent's text in code mode.
  @Test
  void aRowsHeadingItsSpokenNameAndItsCopiedDetailsAreInCodeMode() throws Exception {
    var thread = thread();
    SwingUtilities.invokeAndWait(() -> {
      var row =
          thread.callFor(
              ToolCall.of(
                  Map.of(
                      "toolCallId",
                      "hostile",
                      "kind",
                      "execute",
                      "status",
                      "completed",
                      "title",
                      "<html><b>ok</b>\u202E",
                      "rawInput",
                      Map.of("command", "ls \u202Etxt.exe\u0007"))));
      assertEquals("Run", row.title.getText());
      assertEquals("ls \\u202Etxt.exe\\u0007", row.subject.getText());
      assertEquals(
          "Run: ls \\u202Etxt.exe\\u0007", row.toggle.getAccessibleContext().getAccessibleName());
      assertEquals(Boolean.TRUE, row.subject.getClientProperty("html.disable"));
      row.toggle.doClick();
      ((AbstractButton) named(row, "agentToolRawDetails").getFirst()).doClick();
      var raw = row.raw;
      // Copy selects all of this area and copies it, so this is what reaches the clipboard.
      raw.selectAll();
      var copied = raw.getSelectedText();
      // The bell is already an escape in the JSON, so its backslash is the one written out.
      assertTrue(copied.contains("ls \\u202Etxt.exe\\u005Cu0007"), copied);
      assertTrue(copied.contains("<html><b>ok</b>\\u202E"), copied);
      assertFalse(copied.contains("\u202E") || copied.contains("\u0007"), copied);
      thread.close();
    });
  }

  /// A call an agent keeps adding to holds no more than one call's limit, however many updates
  /// come. This counts the characters kept, which is what grows, and not the heap.
  @Test
  void aThousandUpdatesToOneCallKeepItWithinACallsCharacters() throws Exception {
    var thread = thread();
    var text = "\u0101".repeat(AgentLimits.TEXT);
    for (int update = 0; update < 1_000; update++) {
      var sent = new LinkedHashMap<String, Object>();
      sent.put("toolCallId", "one");
      for (int key = 0; key < 60; key++) sent.put("k" + update + "_" + key, text);
      var call = ToolCall.of(sent);
      int at = update;
      SwingUtilities.invokeAndWait(() -> {
        thread.call(call);
        assertTrue(
            thread.callCharacters() <= AgentLimits.CALL_MOST,
            "after " + at + " updates the call holds " + thread.callCharacters());
      });
    }
    SwingUtilities.invokeAndWait(thread::close);
  }

  /// Rows that are each at their limits are within the conversation's characters together. The
  /// oldest give up their long texts and say so, and a call that waits for an answer keeps all of
  /// its own.
  @Test
  void rowsAtTheirLimitsAreWithinTheConversationsCharacters() throws Exception {
    var thread = thread();
    var old = "\u0101old line of text here number\n".repeat(1_600);
    var waits = new AgentThread.CallRow[1];
    for (int row = 0; row < 60; row++) {
      var content = new ArrayList<Object>();
      for (int block = 0; block < 20; block++)
        content.add(
            Map.of(
                "type",
                "diff",
                "path",
                "/f" + block + ".ae",
                "oldText",
                old,
                "newText",
                old + "x"));
      var call = ToolCall.of(Map.of("toolCallId", "c" + row, "kind", "edit", "content", content));
      int at = row;
      SwingUtilities.invokeAndWait(() -> {
        if (at == 0) {
          waits[0] = thread.callFor(call);
          waits[0].hold();
          waits[0].asking(true);
        } else thread.call(call);
        assertTrue(
            thread.callCharacters() <= AgentLimits.CALLS + 2L * AgentLimits.CALL_MOST,
            "after " + at + " rows the calls hold " + thread.callCharacters());
      });
    }
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(waits[0].fields.characters() > 900_000, "the call that waits keeps its text");
      assertFalse(waits[0].shedNote.isVisible());
      var second = (AgentThread.CallRow) named(thread, "agentCall:c1").getFirst();
      assertTrue(second.characters() < 20_000, second.characters() + "");
      second.toggle.doClick();
      assertTrue(second.shedNote.isVisible(), "the row says its texts were dropped");
      assertEquals(20, second.changes.files().size(), "and still names every file");
      var last = (AgentThread.CallRow) named(thread, "agentCall:c59").getFirst();
      assertTrue(last.characters() > 900_000, "the newest calls are whole");
      assertTrue(last.changes.isEmpty(), "a row that is not open compares none of its writes");
      last.toggle.doClick();
      assertFalse(last.shedNote.isVisible());
      assertEquals(20, last.changes.files().size());
      thread.close();
    });
  }

  /// A right click on a message or on a shell call opens that row's menu and names the row that
  /// Copy message and Copy agent command act on. A call that ran no command has nothing to copy.
  @Test
  void aRightClickNamesTheRowTheCopyCommandsActOn() throws Exception {
    var thread = thread();
    SwingUtilities.invokeAndWait(() -> {
      var opened = new ArrayList<Component>();
      thread.onRowMenu((row, shown, x) -> opened.add(row));
      assertNotNull(thread.copyMessageReason(), "no row is named before a click");
      assertNotNull(thread.copyCommandReason());

      thread.settle();
      rightClick(named(thread, "builderWords").getFirst());
      assertEquals(1, opened.size());
      assertEquals("Go", thread.targetMessage());
      assertNull(thread.copyMessageReason());
      assertEquals("Choose a command in the transcript first.", thread.copyCommandReason());

      thread.text("Agent", AgentSaid.of("Done **now**"));
      thread.settle();
      rightClick(named(thread, "agentReply").getFirst());
      assertEquals("Done **now**", thread.targetMessage(), "the reply is copied as its Markdown");

      var shell =
          thread.call(
              ToolCall.of(
                  Map.of(
                      "toolCallId",
                      "shell",
                      "kind",
                      "execute",
                      "rawInput",
                      Map.of("command", "ae plan east.ae"))));
      rightClick(shell);
      assertSame(shell, opened.getLast());
      assertEquals("ae plan east.ae", thread.targetCommand());
      assertNull(thread.copyCommandReason());
      assertNotNull(thread.copyMessageReason());

      var read =
          thread.call(ToolCall.of(Map.of("toolCallId", "read", "kind", "read", "title", "x")));
      rightClick(read);
      assertNull(thread.targetCommand());
      assertEquals("This call ran no command.", thread.copyCommandReason());
      thread.close();
    });
  }

  private static void rightClick(Component part) {
    part.dispatchEvent(
        new MouseEvent(
            part,
            MouseEvent.MOUSE_PRESSED,
            System.currentTimeMillis(),
            0,
            2,
            2,
            1,
            true,
            MouseEvent.BUTTON3));
  }
}
