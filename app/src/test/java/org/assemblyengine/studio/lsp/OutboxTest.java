package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/// The queue between the event thread and the writer thread, with no process involved.
class OutboxTest {
  private static List<String> drain(Outbox<String> outbox) {
    var out = new ArrayList<String>();
    for (var next = outbox.poll(); next.isPresent(); next = outbox.poll()) out.add(next.get());
    return out;
  }

  @Test
  void aBurstOfChangesKeepsOnlyTheNewestAtTheEnd() {
    var outbox = new Outbox<String>(8);
    outbox.offer("a", false, "open a");
    outbox.offer("a", true, "change a 2");
    outbox.offer(null, false, "request");
    var last = outbox.offer("a", true, "change a 3");

    assertEquals("change a 2", last.displaced());
    assertEquals(List.of("open a", "request", "change a 3"), drain(outbox));
  }

  @Test
  void aChangeNeverCrossesALaterMessageForTheSameDocument() {
    var outbox = new Outbox<String>(8);
    outbox.offer("a", false, "open");
    outbox.offer("a", true, "change 2");
    outbox.offer("a", false, "save");
    var next = outbox.offer("a", true, "change 3");
    outbox.offer("a", false, "close");
    var after = outbox.offer("a", true, "change after close");

    assertNull(next.displaced());
    assertNull(after.displaced());
    assertEquals(
        List.of("open", "change 2", "save", "change 3", "close", "change after close"),
        drain(outbox));
  }

  @Test
  void documentsDoNotReplaceEachOther() {
    var outbox = new Outbox<String>(8);
    outbox.offer("a", true, "change a");
    outbox.offer("b", true, "change b");
    outbox.offer("a", true, "change a again");
    assertEquals(List.of("change b", "change a again"), drain(outbox));
  }

  @Test
  void aMessageWithoutAKeyIsNeverReplaced() {
    var outbox = new Outbox<String>(8);
    outbox.offer(null, true, "one");
    outbox.offer(null, true, "two");
    assertEquals(List.of("one", "two"), drain(outbox));
  }

  @Test
  void onlyTheOfferThatStartsADrainAsksForOne() {
    var outbox = new Outbox<String>(8);
    assertTrue(outbox.offer("a", false, "1").wake());
    assertFalse(outbox.offer("a", false, "2").wake());
    drain(outbox);
    assertTrue(outbox.offer("a", false, "3").wake());
  }

  @Test
  void aFullQueueRefusesButAReplacementStillFits() {
    var outbox = new Outbox<String>(2);
    assertTrue(outbox.offer("a", true, "a1").accepted());
    assertTrue(outbox.offer(null, false, "x").accepted());
    assertFalse(outbox.offer(null, false, "y").accepted());
    assertTrue(outbox.offer("a", true, "a2").accepted());
    assertEquals(List.of("x", "a2"), drain(outbox));
  }

  @Test
  void removingMessagesKeepsTheOrderAndTheReplacementRules() {
    var outbox = new Outbox<String>(8);
    outbox.offer("a", false, "open a");
    outbox.offer("a", true, "change a");
    outbox.offer(null, false, "request");
    var removed = outbox.removeIf(m -> m.startsWith("open"));
    assertEquals(List.of("open a"), removed);
    assertEquals("change a", outbox.offer("a", true, "newer").displaced());
    assertEquals(List.of("request", "newer"), drain(outbox));
  }
}
