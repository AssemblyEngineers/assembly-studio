package org.assemblyengine.studio.extensions;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.assemblyengine.studio.extensions.ExtensionCalls.Notice;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.jspecify.annotations.Nullable;

/// The Engine alone decides whether a lock's components fit together. Studio only validates the
/// response and its identity before allowing a consent question or loading a class.
final class ComponentCompatibility {
  private static final Duration DEADLINE = Duration.ofSeconds(10);

  enum State {
    COMPATIBLE,
    REFUSED,
    CHANGED,
    UNAVAILABLE
  }

  record Answer(State state, Set<String> blocked, List<Notice> notices, long connection) {
    Answer {
      blocked = Set.copyOf(blocked);
      notices = List.copyOf(notices);
    }

    static Answer unavailable() {
      return new Answer(State.UNAVAILABLE, Set.of(), List.of(), -1);
    }
  }

  private ComponentCompatibility() {}

  /// A window can open before its server finishes initializing. Waiting here holds only the
  /// extension check's virtual thread. A failed source check still leaves the server available.
  static Answer ask(LanguageServer server, String lock, Set<String> ids)
      throws InterruptedException {
    return ask(server, lock, ids, DEADLINE);
  }

  static Answer ask(LanguageServer server, String lock, Set<String> ids, Duration deadline)
      throws InterruptedException {
    try {
      long connection = awaitConnection(server, deadline);
      var reply = server.request("ae/components/compatibility", Map.of("lock", lock), connection);
      try {
        var value = reply.get(deadline.toNanos(), TimeUnit.NANOSECONDS);
        if (!current(server, connection)) return Answer.unavailable();
        return decode(value, lock, ids, connection);
      } finally {
        if (!reply.isDone()) reply.cancel(false);
      }
    } catch (ExecutionException | TimeoutException | RuntimeException failure) {
      return Answer.unavailable();
    }
  }

  private static long awaitConnection(LanguageServer server, Duration deadline)
      throws InterruptedException, ExecutionException, TimeoutException {
    var ready = new CompletableFuture<Long>();
    Runnable probe =
        () -> {
          long connection = server.connectionGeneration();
          switch (server.state()) {
            case READY, PAUSED -> ready.complete(connection);
            case STOPPED -> ready.completeExceptionally(new IllegalStateException());
            case UNAVAILABLE -> {
              // Engine discovery can still be running before a session has a first connection.
              if (!(server instanceof LanguageServerSession) || connection != 0)
                ready.completeExceptionally(new IllegalStateException());
            }
            case RELOADING -> {}
          }
        };
    var unsubscribe = server.onChange(probe);
    try {
      probe.run();
      return ready.get(deadline.toNanos(), TimeUnit.NANOSECONDS);
    } finally {
      unsubscribe.run();
    }
  }

  static boolean current(LanguageServer server, long connection) {
    var state = server.state();
    return (state == LanguageServer.State.READY || state == LanguageServer.State.PAUSED)
        && connection == server.connectionGeneration();
  }

  private static Answer decode(
      @Nullable Object value, String lock, Set<String> ids, long connection) {
    if (!(value instanceof Map<?, ?> map) || !(map.get("state") instanceof String state))
      throw invalid();
    return switch (state) {
      case "changed" -> {
        exact(map, "state");
        yield new Answer(State.CHANGED, Set.of(), List.of(), connection);
      }
      case "unavailable" -> {
        if (!map.containsKey("finding")) {
          exact(map, "state");
          yield Answer.unavailable();
        }
        exact(map, "state", "finding");
        yield new Answer(
            State.UNAVAILABLE, Set.of(), List.of(finding(map.get("finding"))), connection);
      }
      case "refused" -> {
        exact(map, "state", "lock", "findings");
        if (!lock.equals(map.get("lock"))
            || !(map.get("findings") instanceof List<?> items)
            || items.isEmpty()) throw invalid();
        yield new Answer(
            State.REFUSED,
            Set.of(),
            items.stream().map(ComponentCompatibility::finding).toList(),
            connection);
      }
      case "compatible" -> compatible(map, lock, ids, connection);
      default -> throw invalid();
    };
  }

  private static Answer compatible(Map<?, ?> map, String lock, Set<String> ids, long connection) {
    exact(map, "state", "lock", "blocked");
    if (!lock.equals(map.get("lock")) || !(map.get("blocked") instanceof List<?> entries))
      throw invalid();
    var blocked = new HashSet<String>();
    var notices = new ArrayList<Notice>();
    String previous = "";
    for (var entry : entries) {
      if (!(entry instanceof Map<?, ?> item)
          || !(item.get("id") instanceof String id)
          || !ids.contains(id)
          || id.compareTo(previous) <= 0
          || !blocked.add(id)) throw invalid();
      previous = id;
      exact(item, "id", "finding");
      notices.add(finding(item.get("finding")));
    }
    return new Answer(State.COMPATIBLE, blocked, notices, connection);
  }

  private static Notice finding(@Nullable Object value) {
    if (!(value instanceof Map<?, ?> map)
        || !(map.get("code") instanceof String code)
        || !code.matches("AE[0-9]{4}")
        || !(map.get("message") instanceof String message)
        || message.isBlank()
        || !(map.get("help") instanceof String help)) throw invalid();
    exact(map, "code", "message", "help");
    return new Notice(code + " " + message + (help.isEmpty() ? "" : "\n" + help), null);
  }

  private static void exact(Map<?, ?> map, String... names) {
    if (!map.keySet().equals(Set.of(names))) throw invalid();
  }

  private static IllegalArgumentException invalid() {
    return new IllegalArgumentException("Invalid component compatibility response");
  }
}
