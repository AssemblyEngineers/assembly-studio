package org.assemblyengine.studio.diagnostics;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// What Studio's log holds from when this is opened. A process starts its log only once, so all the
/// tests in one JVM share one log, in a temporary folder.
public final class CapturedLog {
  private static final Duration WAIT = Duration.ofSeconds(10);
  private static final AtomicInteger MARKS = new AtomicInteger();
  private static final Path FOLDER = start();
  private static final Logger LOG = LoggerFactory.getLogger(CapturedLog.class);

  private final String opening = mark();

  public CapturedLog() {
    LOG.warn(opening);
  }

  /// The log since the opening, once every line logged before this call is in the file.
  public String text() throws InterruptedException {
    var end = mark();
    // A warning is not dropped when the log's queue is full.
    LOG.warn(end);
    await(end);
    var text = written();
    text = text.substring(text.indexOf(opening));
    return text.substring(0, text.indexOf(end));
  }

  /// The entries since the opening that `source` logged, each with its stack trace.
  public List<String> from(Class<?> source) throws InterruptedException {
    var entries = new ArrayList<String>();
    // Every line of an entry after its first one is indented.
    for (var entry : text().split("\n(?! )")) {
      if (entry.lines().findFirst().orElse("").contains(" " + source.getName() + ": ")) {
        entries.add(entry);
      }
    }
    return entries;
  }

  /// Waits for a line that holds `part`, which the log's own thread writes.
  public void await(String part) throws InterruptedException {
    long deadline = System.nanoTime() + WAIT.toNanos();
    for (; ; ) {
      var text = written();
      int from = text.indexOf(opening);
      if (from >= 0 && text.indexOf(part, from) >= 0) return;
      if (System.nanoTime() > deadline) {
        throw new AssertionError(
            "No log entry holds " + part + ": " + text.substring(Math.max(0, from)));
      }
      Thread.sleep(10);
    }
  }

  private static String mark() {
    return "captured log mark " + MARKS.incrementAndGet() + ".";
  }

  private static Path start() {
    try {
      var folder = Files.createTempDirectory("studio-test-log");
      LogFolderForTests.start(folder);
      return folder;
    } catch (IOException unavailable) {
      throw new UncheckedIOException(unavailable);
    }
  }

  private static String written() {
    return LogFolderForTests.read(FOLDER);
  }
}
