package org.assemblyengine.studio.lsp;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/// The messages waiting for the writer thread, in the order they were queued.
///
/// Callers on the event thread only ever take this object's own lock, and only for a few map
/// operations, so a slow pipe cannot make them wait. A message that is marked replaceable and is
/// the newest of its key is replaced by the next one of that key, which then goes to the end. The
/// replacement stops at any message of the same key that was queued after it: a save or a close
/// stays between the changes on either side of it.
final class Outbox<T> {
  private static final class Entry<T> {
    final @Nullable Object key;
    final boolean replaceable;
    final T value;

    Entry(@Nullable Object key, boolean replaceable, T value) {
      this.key = key;
      this.replaceable = replaceable;
      this.value = value;
    }
  }

  /// What [#offer] did.
  ///
  /// @param accepted false when the queue was full and the message was dropped
  /// @param wake whether the caller must start a drain, because none is running
  /// @param displaced the unsent message the offered one replaced, or null
  record Offered<T>(boolean accepted, boolean wake, @Nullable T displaced) {}

  private final int limit;
  private final ArrayDeque<Entry<T>> queue = new ArrayDeque<>();
  private final Map<Object, Entry<T>> newest = new HashMap<>();
  private boolean draining;

  Outbox(int limit) {
    this.limit = limit;
  }

  /// Queues a message. A null `key` never replaces anything and is never replaced.
  synchronized Offered<T> offer(@Nullable Object key, boolean replaceable, T value) {
    @Nullable T displaced = null;
    var old = key == null ? null : newest.get(key);
    if (replaceable && old != null && old.replaceable) {
      queue.remove(old);
      displaced = old.value;
    }
    if (queue.size() >= limit) return new Offered<>(false, false, displaced);
    var entry = new Entry<>(key, replaceable, value);
    queue.addLast(entry);
    if (key != null) newest.put(key, entry);
    boolean wake = !draining;
    draining = true;
    return new Offered<>(true, wake, displaced);
  }

  /// Takes the oldest message. An empty answer ends the drain that asked.
  synchronized Optional<T> poll() {
    var entry = queue.pollFirst();
    if (entry == null) {
      draining = false;
      return Optional.empty();
    }
    if (entry.key != null && newest.get(entry.key) == entry) newest.remove(entry.key);
    return Optional.of(entry.value);
  }

  /// Removes the unsent messages the test accepts and returns them, in order.
  synchronized List<T> removeIf(Predicate<T> test) {
    var removed = new ArrayList<T>();
    var kept = new ArrayDeque<Entry<T>>();
    for (var entry : queue) {
      if (test.test(entry.value)) removed.add(entry.value);
      else kept.addLast(entry);
    }
    queue.clear();
    queue.addAll(kept);
    newest.clear();
    for (var entry : queue) if (entry.key != null) newest.put(entry.key, entry);
    return removed;
  }

  /// The number of unsent messages.
  synchronized int size() {
    return queue.size();
  }
}
