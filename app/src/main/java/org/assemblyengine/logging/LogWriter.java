// Copied from engine/logging in assembly-engine by update_pin.py. Change the original.
package org.assemblyengine.logging;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.slf4j.event.Level;

/// Turns queued lines into text and hands them to the output, on a thread of its own. Nothing that
/// goes wrong here reaches the program that logs: lines that cannot be written are counted, and the
/// next ones that can be written say how many are missing.
final class LogWriter {
  // Some thousand lines. A program that is this far behind has a folder that does not answer.
  private static final int QUEUE_LENGTH = 4_000_000;
  // Small enough that the operating system takes it in one piece.
  private static final int WRITE_LENGTH = 200_000;

  // Programs that write into the same file can be started with different time zones. The user's own
  // would also say roughly where they are, in a file that is made to be passed on.
  private static final ZoneOffset ZONE = ZoneOffset.UTC;
  private static final DateTimeFormatter TIME =
      DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSxxx", Locale.ROOT);

  private final LogOutput output;
  private final Path home;
  private final LogQueue queue = new LogQueue(QUEUE_LENGTH);
  private final long process = ProcessHandle.current().pid();
  private long missing;

  /// Makes a writer that masks for the user with this home folder. It writes nothing before
  /// [#start()].
  LogWriter(LogOutput output, Path home) {
    this.output = output;
    this.home = home;
  }

  /// Starts the thread. If a fault in this code ends the thread, logging is over and the program
  /// goes on, without the handler that would report the fault as the program's own.
  void start() {
    Thread.ofPlatform()
        .daemon()
        .name("log-writer")
        .uncaughtExceptionHandler((_, _) -> queue.close())
        .start(this::run);
  }

  /// Hands a line over to be written.
  void log(LogLine line) {
    queue.add(line);
  }

  /// Waits until every line is written, but no longer than this.
  void awaitWritten(Duration limit) throws InterruptedException {
    queue.awaitWritten(limit);
  }

  /// Writes until the process ends. Nothing interrupts this thread in a working program.
  private void run() {
    // Made here because it takes several milliseconds, which the program need not wait for.
    var masking = new Masking(home);
    try {
      while (true) {
        write(queue.take(), masking);
        queue.written();
      }
    } catch (InterruptedException _) {
      queue.close();
    }
  }

  /// Writes a batch in pieces that end between two entries.
  private void write(LogQueue.Batch batch, Masking masking) {
    missing += batch.dropped();
    var text = new StringBuilder();
    Instant last = batch.lines().getFirst().time();
    int count = 0;
    for (LogLine line : batch.lines()) {
      text.append(format(line, masking));
      last = line.time();
      count++;
      if (text.length() >= WRITE_LENGTH) {
        append(text, last, count, masking);
        text.setLength(0);
        count = 0;
      }
    }
    if (count > 0) append(text, last, count, masking);
  }

  /// Hands finished text over and keeps count of the lines that are lost.
  private void append(StringBuilder text, Instant time, int count, Masking masking) {
    String notice = missing == 0 ? "" : format(notice(time), masking);
    LocalDate day = time.atOffset(ZONE).toLocalDate();
    try {
      output.append(day, (notice + text).getBytes(StandardCharsets.UTF_8));
      missing = 0;
    } catch (IOException _) {
      missing += count;
    }
  }

  /// The entry that tells a reader of a gap.
  private LogLine notice(Instant time) {
    String text =
        missing + " log entries are missing near here: there were too many, or writing failed";
    return new LogLine(
        time, Level.WARN, Thread.currentThread().getName(), LogWriter.class.getName(), text);
  }

  /// The entry as it stands in the file. Lines after the first are indented, so that only the start
  /// of an entry looks like one.
  private String format(LogLine line, Masking masking) {
    String text = line.text().strip().replace("\r\n", "\n").replace('\r', '\n');
    // The logger is the name of a class. Masked together with the text, one that is called
    // TokenReader would make the first word look like a secret.
    String masked =
        ("[" + process + " " + masking.mask(line.thread()) + "] ")
            + (line.logger() + ": " + line.shortened(masking.mask(text)));
    var entry = new StringBuilder(masked.length() + 64);
    TIME.formatTo(line.time().atOffset(ZONE), entry);
    entry.append(' ').append(line.level()).append(' ');
    for (int at = 0; at < masked.length(); at++) {
      char letter = masked.charAt(at);
      if (letter == '\n') {
        entry.append("\n    ");
      } else {
        entry.append(Character.isISOControl(letter) && letter != '\t' ? '?' : letter);
      }
    }
    return entry.append('\n').toString();
  }
}
