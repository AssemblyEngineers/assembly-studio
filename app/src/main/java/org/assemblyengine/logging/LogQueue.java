// Copied from engine/logging in assembly-engine by update_pin.py. Change the original.
package org.assemblyengine.logging;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.event.Level;

/// The lines between the threads that log and the thread that writes. Adding a line never waits for
/// a file. When the queue is full, the least important lines go first, and the oldest among them.
final class LogQueue {
  /// What the writer takes in one go: lines in the order they were logged, and how many were
  /// dropped since the last time.
  record Batch(List<LogLine> lines, long dropped) {
    Batch {
      lines = List.copyOf(lines);
    }
  }

  /// A line with its place in the order, which the queues of several levels do not keep.
  private record Entry(long number, LogLine line) {}

  // A rough count of what a line takes besides its text.
  private static final int LINE_OVERHEAD = 200;

  private final int capacity;
  // Held only to move lines in memory, never while one is formatted or written.
  private final ReentrantLock lock = new ReentrantLock();
  private final Condition filled = lock.newCondition();
  private final Condition idle = lock.newCondition();
  // One queue for each level, the least important one first.
  private final SequencedMap<Level, ArrayDeque<Entry>> levels = new LinkedHashMap<>();
  private long added;
  private long dropped;
  private int size;
  private boolean writing;
  private boolean closed;

  /// Makes a queue for about this many characters.
  LogQueue(int capacity) {
    this.capacity = capacity;
    for (Level level : List.of(Level.values()).reversed()) {
      levels.put(level, new ArrayDeque<>());
    }
  }

  /// Adds a line, or drops it when the queue is full of more important ones.
  void add(LogLine line) {
    lock.lock();
    try {
      if (closed) return;
      int needed = sizeOf(line);
      makeRoom(needed, line.level());
      if (size + needed > capacity) {
        dropped++;
        return;
      }

      levels.computeIfAbsent(line.level(), _ -> new ArrayDeque<>()).add(new Entry(added++, line));
      size += needed;
      filled.signal();
    } finally {
      lock.unlock();
    }
  }

  /// Drops lines that are at most as important as this level until the new one fits, if it can.
  private void makeRoom(int needed, Level level) {
    for (var least : levels.entrySet()) {
      if (least.getKey().toInt() > level.toInt()) return;
      ArrayDeque<Entry> entries = least.getValue();
      while (size + needed > capacity && !entries.isEmpty()) {
        size -= sizeOf(entries.remove().line());
        dropped++;
      }
    }
  }

  /// Waits for lines and takes them all. The queue counts as busy until [#written()] is called.
  Batch take() throws InterruptedException {
    var entries = new ArrayList<Entry>();
    long missing;
    lock.lock();
    try {
      while (size == 0) filled.await();
      for (ArrayDeque<Entry> level : levels.values()) {
        entries.addAll(level);
        level.clear();
      }
      missing = dropped;
      dropped = 0;
      size = 0;
      writing = true;
    } finally {
      lock.unlock();
    }
    entries.sort(Comparator.comparingLong(Entry::number));
    return new Batch(entries.stream().map(Entry::line).toList(), missing);
  }

  /// Says that the lines of the last batch are dealt with.
  void written() {
    lock.lock();
    try {
      writing = false;
      if (size == 0) idle.signalAll();
    } finally {
      lock.unlock();
    }
  }

  /// Takes no more lines, for when nothing will write them.
  void close() {
    lock.lock();
    try {
      closed = true;
      levels.values().forEach(ArrayDeque::clear);
      size = 0;
      writing = false;
      idle.signalAll();
    } finally {
      lock.unlock();
    }
  }

  /// Waits until every line is written, but no longer than this.
  void awaitWritten(Duration limit) throws InterruptedException {
    long left = limit.toNanos();
    lock.lock();
    try {
      while ((size > 0 || writing) && left > 0) left = idle.awaitNanos(left);
    } finally {
      lock.unlock();
    }
  }

  private static int sizeOf(LogLine line) {
    return line.text().length() + LINE_OVERHEAD;
  }
}
