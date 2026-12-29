package org.assemblyengine.studio.lsp;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.ObjLongConsumer;
import org.jspecify.annotations.Nullable;

/// The listeners for the notifications a client of `ae serve` may hear.
///
/// A listener runs on the reader thread of the connection the notification came from. One that
/// fails neither stops the listeners after it nor ends the connection.
final class NotificationListeners {
  /// The notifications a caller may listen for, which `ae serve` sends for the tool sessions and
  /// jobs a client began.
  private static final Set<String> SUBSCRIBABLE =
      Set.of("ae/tool/preview", "ae/job/progress", "ae/worker/stopped");

  private final Map<String, CopyOnWriteArrayList<ObjLongConsumer<Map<String, @Nullable Object>>>>
      subscribers = new ConcurrentHashMap<>();

  static void requireSubscribable(String method) {
    if (!SUBSCRIBABLE.contains(method))
      throw new IllegalArgumentException("Not a notification to listen for: " + method);
  }

  /// Adds a listener for `method` and returns what removes it.
  Runnable subscribe(String method, ObjLongConsumer<Map<String, @Nullable Object>> listener) {
    requireSubscribable(method);
    var list = subscribers.computeIfAbsent(method, m -> new CopyOnWriteArrayList<>());
    list.add(listener);
    return () -> list.remove(listener);
  }

  /// Hands a notification to its listeners with the generation `receive` checked it against. Each
  /// gets the same read-only parameters.
  void publish(String method, Map<String, @Nullable Object> params, long epoch) {
    var list = subscribers.get(method);
    if (list == null) return;
    var shared = Collections.unmodifiableMap(params);
    for (var listener : list) {
      try {
        listener.accept(shared, epoch);
      } catch (RuntimeException failed) {
        // A listener's fault is the listener's. Ending the connection for it would stop every
        // other part of Studio that talks to the service.
      }
    }
  }
}
