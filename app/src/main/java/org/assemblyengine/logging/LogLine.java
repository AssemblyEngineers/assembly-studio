// Copied from engine/logging in assembly-engine by update_pin.py. Change the original.
package org.assemblyengine.logging;

import java.time.Instant;
import org.slf4j.event.Level;

/// One thing a program logged, before masking. The text holds the message and, on the lines below
/// it, the stack trace.
record LogLine(Instant time, Level level, String thread, String logger, String text) {
  // A stack trace of this length has several hundred frames.
  static final int TEXT_LENGTH = 32_000;
  private static final int END_LENGTH = 8_000;
  private static final String CUT = "(some of this entry was left out here)";

  LogLine {
    text = shortened(text);
  }

  /// A long text without its middle, since a stack trace says most in its first lines and in the
  /// last cause. The end starts at a line of its own: a password cut off from the word that
  /// announces it would escape the masking.
  private static String shortened(String text) {
    if (text.length() <= TEXT_LENGTH) return text;
    String start = text.substring(0, TEXT_LENGTH - END_LENGTH);
    int lineEnd = text.indexOf('\n', text.length() - END_LENGTH);
    String end = lineEnd < 0 ? "" : text.substring(lineEnd);
    return start + "\n" + CUT + end;
  }
}
