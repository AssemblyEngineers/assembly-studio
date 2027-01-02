// Copied from engine/logging in assembly-engine by update_pin.py. Change the original.
package org.assemblyengine.logging;

import java.time.Duration;
import java.time.InstantSource;
import java.time.ZoneId;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

/// Turns on the log file of this process. Code logs through SLF4J and needs nothing from here.
///
/// Until [#start(LogSettings)] is called, and in a program that never calls it, loggers do nothing.
/// A program that wants its first moments in the log calls it first of all: it touches no file, so
/// it costs the program next to nothing.
public final class Logging {
  // Enough for a slow disk. A folder that answers even later must not hold up the end of a program.
  private static final Duration LAST_LINES_WITHIN = Duration.ofSeconds(1);

  /// What a line needs on its way to the writer.
  private record Running(LogWriter writer, Level level, InstantSource clock) {}

  private static volatile @Nullable Running running;

  private Logging() {}

  /// Starts logging. From here on, every line is written shortly after it is logged, and the last
  /// ones when the process ends, be it in order, through an uncaught exception or on a signal. Only
  /// a process that is killed, or that halts itself without [#writeOut()], loses the lines it
  /// logged in its last moment.
  ///
  /// A log that cannot be written is not reported and changes nothing else for the program.
  ///
  /// @throws IllegalStateException if this process already logs
  public static synchronized void start(LogSettings settings) {
    if (running != null) throw new IllegalStateException("this process already logs");
    var files = new LogFiles(settings.folder(), settings.filePrefix(), LogFiles.Limits.STANDARD);
    var writer = new LogWriter(files, settings.home(), ZoneId.systemDefault());
    writer.start();
    running = new Running(writer, settings.level(), settings.clock());
    try {
      Runtime.getRuntime().addShutdownHook(new Thread(() -> finish(writer), "log-writer-end"));
    } catch (IllegalStateException ending) {
      // As after an early Ctrl-C. Nothing waits for the writer then, but the program must not fail.
      log(Level.WARN, Logging.class.getName(), "the last lines may be missing: " + ending);
    }
    // While SLF4J looks for its provider, it gives other threads loggers that lose lines and prints
    // a warning about them. Here the program usually has no other threads yet.
    LoggerFactory.getILoggerFactory();
  }

  /// Whether lines of this level are written.
  static boolean writes(Level level) {
    Running current = running;
    return current != null && level.toInt() >= current.level().toInt();
  }

  /// Logs a line with the current time and thread.
  static void log(Level level, String logger, String text) {
    Running current = running;
    if (current == null) return;
    String thread = Thread.currentThread().getName();
    current.writer().log(new LogLine(current.clock().instant(), level, thread, logger, text));
  }

  /// Gives the lines logged so far a short time to be written, for a program that is about to halt
  /// itself: a halt runs no shutdown hooks. Does nothing in a process that does not log.
  public static void writeOut() {
    Running current = running;
    if (current != null) finish(current.writer());
  }

  /// Gives the last lines time to be written while the process ends.
  private static void finish(LogWriter writer) {
    try {
      writer.awaitWritten(LAST_LINES_WITHIN);
    } catch (InterruptedException _) {
      Thread.currentThread().interrupt();
    }
  }
}
