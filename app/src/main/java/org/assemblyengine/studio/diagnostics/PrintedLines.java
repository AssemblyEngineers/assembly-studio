package org.assemblyengine.studio.diagnostics;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;

/// Puts each line that is printed in the log, where private details are masked.
///
/// A flush does nothing, because a line reaches the log only whole: masking can't recognize half a
/// path or half a key.
final class PrintedLines extends OutputStream {
  // Far above any real line. It only keeps output without line ends from filling the memory.
  private static final int LONGEST_LINE = 1 << 20;

  private final Logger logger;
  private final ByteArrayOutputStream line = new ByteArrayOutputStream();

  private PrintedLines(Logger logger) {
    this.logger = logger;
  }

  /// A stream that logs what is printed to it.
  static PrintStream stream(Logger logger) {
    return new PrintStream(new PrintedLines(logger), false, StandardCharsets.UTF_8);
  }

  @Override
  public synchronized void write(int value) {
    if (value == '\n' || line.size() == LONGEST_LINE) log();
    if (value != '\n') line.write(value);
  }

  private void log() {
    var text = line.toString(StandardCharsets.UTF_8).stripTrailing();
    line.reset();
    if (!text.isEmpty()) logger.info(text);
  }
}
