package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.junit.jupiter.api.Test;

class PinnedChannelTest {
  /// A channel whose connection the test replaces by hand.
  private static final class Channel implements ServeChannel {
    long generation = 1;
    final List<String> sent = new ArrayList<>();
    final List<CompletableFuture<Object>> replies = new ArrayList<>();
    final List<Consumer<Map<String, Object>>> listeners = new ArrayList<>();

    @Override
    public long generation() {
      return generation;
    }

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      sent.add(method);
      var reply = new CompletableFuture<Object>();
      replies.add(reply);
      return reply;
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
      sent.add(method);
      return true;
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      listeners.add(listener);
      return () -> listeners.remove(listener);
    }
  }

  private final Channel channel = new Channel();
  private final AtomicInteger stale = new AtomicInteger();
  private final ServeChannel pinned = ServeChannel.pinned(channel, 1, stale::incrementAndGet);

  @Test
  void messagesForAReplacedConnectionAreRefusedUnsent() {
    channel.generation = 2;
    assertFalse(pinned.notify("ae/tool/move", Map.of(), "key"));
    var request = pinned.request("ae/tool/insert", Map.of());
    var failure = assertThrows(ExecutionException.class, () -> request.get(5, TimeUnit.SECONDS));
    assertInstanceOf(LanguageServer.EngineRestartedException.class, failure.getCause());
    assertEquals(List.of(), channel.sent);
    assertEquals(2, stale.get());
  }

  @Test
  void aReplyThatArrivesAfterTheConnectionWasReplacedIsDropped() {
    var request = pinned.request("ae/tool/insert", Map.of());
    assertEquals(List.of("ae/tool/insert"), channel.sent);
    channel.generation = 2;
    channel.replies.getFirst().complete(Map.of("session", "1"));
    var failure = assertThrows(ExecutionException.class, () -> request.get(5, TimeUnit.SECONDS));
    assertInstanceOf(LanguageServer.EngineRestartedException.class, failure.getCause());
    assertEquals(1, stale.get());
  }

  @Test
  void aReplyOnTheSameConnectionPassesThrough() throws Exception {
    var request = pinned.request("ae/tool/insert", Map.of());
    channel.replies.getFirst().complete("handled");
    assertEquals("handled", request.get(5, TimeUnit.SECONDS));
    assertTrue(pinned.notify("ae/tool/move", Map.of(), "key"));
    assertEquals(0, stale.get());
  }

  @Test
  void cancellingTheReplyCancelsTheRequestOnTheWire() {
    var request = pinned.request("ae/tool/insert", Map.of());
    request.cancel(false);
    assertTrue(channel.replies.getFirst().isCancelled());
  }
}
