package org.assemblyengine.studio.diagnostics;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import org.slf4j.Logger;

/// Puts what is printed in the log, where private details are masked.
///
/// Masking looks at one log entry at a time, and a key can stand on the line after its name. So a
/// text that is printed in one call becomes one entry, however many lines it has. Bytes that are
/// written directly wait for a flush or the next printed line, because Java's console handler
/// writes a long record in several parts. Only a line that another thread prints between two of
/// them still divides such a record. A line without its end waits for the rest, because masking
/// can't recognize half a path or half a key. What still waits when Studio exits is lost.
final class PrintedLines extends PrintStream {
  // Far above any real text. It only keeps output without line ends from filling the memory.
  private static final int LONGEST_TEXT = 1 << 20;

  private static final byte[] LINE_END = System.lineSeparator().getBytes(StandardCharsets.UTF_8);

  private final Logger logger;
  private final ByteArrayOutputStream waiting = new ByteArrayOutputStream();

  PrintedLines(Logger logger) {
    super(OutputStream.nullOutputStream(), false, StandardCharsets.UTF_8);
    this.logger = logger;
  }

  @Override
  public void print(String text) {
    var printed = String.valueOf(text);
    synchronized (this) {
      add(printed.getBytes(StandardCharsets.UTF_8));
      if (printed.endsWith("\n")) logWholeLines();
    }
  }

  @Override
  public void print(Object value) {
    print(String.valueOf(value));
  }

  /// Java would print the parts of a formatted text one by one.
  @Override
  public PrintStream format(String format, Object... arguments) {
    print(String.format(format, arguments));
    return this;
  }

  @Override
  public PrintStream format(Locale locale, String format, Object... arguments) {
    print(String.format(locale, format, arguments));
    return this;
  }

  @Override
  public synchronized void write(int value) {
    add(new byte[] {(byte) value});
  }

  /// Also gets the line end of every `println`, in a call of its own, which completes the text.
  @Override
  public synchronized void write(byte[] bytes, int offset, int length) {
    var written = Arrays.copyOfRange(bytes, offset, offset + length);
    add(written);
    if (Arrays.equals(written, LINE_END)) logWholeLines();
  }

  @Override
  public synchronized void flush() {
    logWholeLines();
  }

  private void add(byte[] bytes) {
    waiting.writeBytes(bytes);
    if (waiting.size() > LONGEST_TEXT) log(waiting.size());
  }

  private void logWholeLines() {
    var bytes = waiting.toByteArray();
    int end = bytes.length;
    while (end > 0 && bytes[end - 1] != '\n') end--;
    if (end > 0) log(end);
  }

  private void log(int end) {
    var bytes = waiting.toByteArray();
    waiting.reset();
    waiting.write(bytes, end, bytes.length - end);
    var text = new String(bytes, 0, end, StandardCharsets.UTF_8).stripTrailing();
    if (!text.isEmpty()) logger.info(text);
  }
}
