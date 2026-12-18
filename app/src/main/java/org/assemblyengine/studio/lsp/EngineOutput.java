package org.assemblyengine.studio.lsp;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/// The recent stderr lines of the current engine connection, and the transport failures Studio
/// records beside them.
///
/// The lines belong to one connection. [#begin] starts a new one and drops the old lines, and a
/// line or read for another connection is ignored, so a stop never shows the output of a process
/// that is not the one that stopped. Bounded to [#LINES] lines of at most [#LINE_LENGTH] chars as
/// read from the stream. Its own monitor guards it; it takes no other lock.
final class EngineOutput {
  static final int LINES = 100;
  static final int LINE_LENGTH = 1024;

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
  /// chars. A retired connection's lines are not kept, but the pipe is read to its end so a process
  /// that writes while it shuts down is never held by a full pipe.
  void read(InputStream stderr, long epoch) {
    try (var in = new BufferedReader(new InputStreamReader(stderr, StandardCharsets.UTF_8))) {
      int c;
      var line = new StringBuilder();
      while ((c = in.read()) != -1) {
        if (c == '\n') {
          append(epoch, line.toString());
          line.setLength(0);
        } else if (line.length() < LINE_LENGTH) line.append((char) c);
      }
    } catch (IOException ignored) {
    }
  }
}
