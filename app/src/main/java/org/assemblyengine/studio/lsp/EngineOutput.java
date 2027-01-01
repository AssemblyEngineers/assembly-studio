package org.assemblyengine.studio.lsp;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// The recent stderr lines of the current engine connection, and the transport failures Studio
/// records beside them. Every line read from stderr also goes to Studio's log.
///
/// The lines belong to one connection. [#begin] starts a new one and drops the old lines, and a
/// line or read for another connection is ignored, so a stop never shows the output of a process
/// that is not the one that stopped. Bounded to [#LINES] lines of at most [#LINE_LENGTH] chars as
/// read from the stream; the log takes up to [#LOGGED_LENGTH] of a line. Its own monitor guards it;
/// it takes no other lock.
final class EngineOutput {
  static final int LINES = 100;
  static final int LINE_LENGTH = 1024;
  // Below the length at which the log's writer cuts a line itself.
  static final int LOGGED_LENGTH = 16 * 1024;

  private static final Logger LOG = LoggerFactory.getLogger(EngineOutput.class);

  private final List<String> lines = new ArrayList<>();
  private long epoch;

  /// Starts keeping the lines of the connection `epoch`, dropping every earlier one.
  synchronized void begin(long epoch) {
    this.epoch = epoch;
    lines.clear();
  }

  /// Keeps `line` when it belongs to the current connection, dropping the oldest past the bound.
  synchronized void append(long epoch, String line) {
    if (epoch != this.epoch) return;
    if (lines.size() == LINES) lines.removeFirst();
    lines.add(line);
  }

  /// The lines kept for the connection `epoch`, or none once another connection has begun.
  synchronized List<String> lines(long epoch) {
    return epoch == this.epoch ? List.copyOf(lines) : List.of();
  }

  /// The lines kept for the current connection.
  synchronized List<String> snapshot() {
    return List.copyOf(lines);
  }

  /// Reads `stderr` of the connection `epoch` to its end, keeping each line cut to [#LINE_LENGTH]
  /// chars and logging it cut to [#LOGGED_LENGTH]. A retired connection's lines are logged, since
  /// they explain a stop, but not kept here. The pipe is read to its end so a process that writes
  /// while it shuts down is never held by a full pipe.
  void read(InputStream stderr, long epoch) {
    var line = new StringBuilder();
    try (var in = new BufferedReader(new InputStreamReader(stderr, StandardCharsets.UTF_8))) {
      int c;
      while ((c = in.read()) != -1) {
        if (c == '\n') {
          keep(epoch, line);
          line.setLength(0);
          // One more than is logged, to tell whether the last word ends there.
        } else if (line.length() <= LOGGED_LENGTH) line.append((char) c);
      }
    } catch (IOException ignored) {
      // The pipe can close under the reader when Studio ends the process.
    }
    // A process that stops in the middle of a line has often just said why.
    if (!line.isEmpty()) keep(epoch, line);
  }

  private void keep(long epoch, StringBuilder line) {
    var logged = line.length() > LOGGED_LENGTH ? wholeWords(line) + "[cut]" : line.toString();
    LOG.info("engine stderr generation={} {}", epoch, logged);
    append(epoch, line.substring(0, Math.min(line.length(), LINE_LENGTH)));
  }

  /// `line` up to its last space. The log knows an address or a secret by its shape, which half a
  /// word no longer has.
  private static String wholeWords(StringBuilder line) {
    int end = line.length();
    while (end > 0 && !Character.isWhitespace(line.charAt(end - 1))) end--;
    return line.substring(0, end);
  }
}
