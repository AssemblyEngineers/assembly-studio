package org.assemblyengine.studio.extensions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.extensions.ComponentCompatibility.State;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class ComponentCompatibilityTest {
  private static final String LOCK = "c".repeat(64);
  private static final Set<String> IDS = Set.of("pulse", "chime");

  record Request(String lock, CompletableFuture<Object> reply) {
    void compatible() {
      reply.complete(Map.of("state", "compatible", "lock", lock, "blocked", List.of()));
    }
  }

  /// Keep a request pending across a lock change, restart or close, without a running executable.
  static final class Engine {
    private final LinkedBlockingQueue<Request> requests = new LinkedBlockingQueue<>();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    volatile LanguageServer.State state = LanguageServer.State.READY;
    volatile long generation = 1;

    LanguageServer server() {
      return (LanguageServer)
          Proxy.newProxyInstance(
              LanguageServer.class.getClassLoader(),
              new Class<?>[] {LanguageServer.class},
              (proxy, method, arguments) ->
                  switch (method.getName()) {
                    case "connectionGeneration" -> generation;
                    case "state" -> state;
                    case "onChange" -> {
                      var listener = (Runnable) arguments[0];
                      listeners.add(listener);
                      yield (Runnable) () -> listeners.remove(listener);
                    }
                    case "request" -> {
                      assertEquals("ae/components/compatibility", arguments[0]);
                      var params = (Map<?, ?>) arguments[1];
                      assertEquals(Set.of("lock"), params.keySet());
                      assertEquals(generation, arguments[2]);
                      var request =
                          new Request((String) params.get("lock"), new CompletableFuture<>());
                      requests.add(request);
                      yield request.reply();
                    }
                    default -> throw new AssertionError(method);
                  });
    }

    Request next() throws InterruptedException {
      var request = requests.poll(5, TimeUnit.SECONDS);
      assertNotNull(request);
      return request;
    }

    boolean idle() {
      return requests.isEmpty();
    }
  }

  @Test
  void aMissingAnswerCancelsTheRequestAndAnUnreadyServerNeverReceivesOne() throws Exception {
    var engine = new Engine();
    var server = engine.server();
    engine.state = LanguageServer.State.RELOADING;
    assertEquals(
        State.UNAVAILABLE,
        ComponentCompatibility.ask(server, LOCK, IDS, Duration.ofMillis(10)).state());
    assertTrue(engine.idle());
    assertTrue(engine.listeners.isEmpty());
    engine.state = LanguageServer.State.PAUSED;
    assertEquals(
        State.UNAVAILABLE,
        ComponentCompatibility.ask(server, LOCK, IDS, Duration.ofMillis(10)).state());
    assertTrue(engine.next().reply().isCancelled());
  }

  @Test
  void rejectsUnboundOrIncompleteRepliesAndUnknownBlockedIds() throws Exception {
    var engine = new Engine();
    var finding = Map.of("code", "AE8006", "message", "Broken.", "help", "Replace it.");
    var blocked = Map.of("id", "pulse", "finding", finding);
    for (var reply :
        List.of(
            Map.of("state", "compatible", "lock", "d".repeat(64), "blocked", List.of()),
            Map.of("state", "compatible", "lock", LOCK),
            Map.of("state", "compatible", "lock", LOCK, "blocked", List.of(blocked, blocked)),
            Map.of(
                "state",
                "compatible",
                "lock",
                LOCK,
                "blocked",
                List.of(Map.of("id", "outside", "finding", finding))),
            Map.of("state", "compatible", "lock", LOCK, "blocked", List.of(), "other", true),
            Map.of("state", "refused", "lock", LOCK, "findings", List.of()),
            Map.of("state", "refused", "lock", LOCK, "findings", List.of(Map.of("code", "AE8006"))),
            Map.of("state", "changed", "lock", LOCK))) {
      var result = CompletableFuture.supplyAsync(() -> ask(engine));
      engine.next().reply().complete(reply);
      assertEquals(State.UNAVAILABLE, result.get().state(), reply::toString);
    }
  }

  @Test
  void aReplyFromAnEarlierConnectionCannotAuthorizeTheCurrentOne() throws Exception {
    var engine = new Engine();
    var result = CompletableFuture.supplyAsync(() -> ask(engine));
    var previous = engine.next();
    engine.generation++;
    previous.compatible();
    assertEquals(State.UNAVAILABLE, result.get().state());
    assertFalse(previous.reply().isCancelled());
  }

  private static ComponentCompatibility.Answer ask(Engine engine) {
    try {
      return ComponentCompatibility.ask(engine.server(), LOCK, IDS);
    } catch (InterruptedException failure) {
      throw new AssertionError(failure);
    }
  }
}
