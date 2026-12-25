package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;

/// One canonical JSON file of a plan, read an entry at a time, so that a read holds one entry and
/// not the file. The caller matches the text around the entries exactly and each entry is checked
/// as canonical, which leaves the whole file canonical. Interrupting the thread stops the read.
final class PlanJsonStream {
  private static final int BUFFER_BYTES = 1 << 16;
  private static final int MAX_DEPTH = 32;

  /// The text around the entries is not what the file's shape calls for. The caller reads the file
  /// whole to say what is wrong with it.
  static final class Mismatch extends IOException {
    Mismatch() {
      super("Unexpected plan file shape");
    }
  }

  /// Reads one entry of an array.
  interface Entry {
    void read() throws IOException;
  }

  private final InputStream input;
  private final MessageDigest digest;
  private final String name;
  private final long maximum;
  private final int entryMaximum;
  private final CharsetDecoder decoder =
      StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT);
  private final byte[] buffer = new byte[BUFFER_BYTES];
  private int from;
  private int to;
  private long length;
  private byte[] entry = new byte[256];

  /// @param digest takes every byte read, or null when the file has no fingerprint to compare
  /// @param maximum the most bytes the file may hold
  /// @param entryMaximum the most bytes one entry may hold
  PlanJsonStream(
      InputStream input, MessageDigest digest, String name, long maximum, int entryMaximum) {
    this.input = input;
    this.digest = digest;
    this.name = name;
    this.maximum = maximum;
    this.entryMaximum = entryMaximum;
  }

  /// Bytes read so far.
  long length() {
    return length;
  }

  /// Consumes the ASCII text.
  void expect(String text) throws IOException {
    for (int i = 0; i < text.length(); i++) {
      if (!take(text.charAt(i))) throw new Mismatch();
    }
  }

  /// Reads the rest of the file without keeping it, so that a file given up part way still has its
  /// fingerprint.
  void drain() throws IOException {
    while (fill()) from = to;
  }

  /// Reads an array, with `each` reading each entry, and returns how many there were.
  int array(Entry each) throws IOException {
    expect("[");
    if (take(']')) return 0;
    int count = 0;
    do {
      each.read();
      count++;
    } while (take(','));
    expect("]");
    return count;
  }

  void end() throws IOException {
    if (peek() >= 0) throw new Mismatch();
  }

  /// The value that starts here, which ends before the comma or bracket that follows it.
  Object value() throws IOException {
    int size = 0;
    int depth = 0;
    while (true) {
      int next = peek();
      if (next < 0 || depth == 0 && (next == ',' || next == ']' || next == '}')) break;
      from++;
      size = keep(size, next);
      if (next == '"') {
        size = string(size);
        if (depth == 0) break;
      } else if (next == '{' || next == '[') {
        if (++depth > MAX_DEPTH)
          throw new ArtifactJson.LimitException("File exceeds the nesting limit");
      } else if ((next == '}' || next == ']') && --depth == 0) {
        break;
      }
    }
    return ArtifactJson.parse(decoder.decode(ByteBuffer.wrap(entry, 0, size)).toString());
  }

  /// Keeps the rest of a string whose opening quote is kept, through its closing quote or to the
  /// end of the file.
  private int string(int size) throws IOException {
    boolean escape = false;
    for (int next = peek(); next >= 0; next = peek()) {
      from++;
      size = keep(size, next);
      if (!escape && next == '"') break;
      escape = !escape && next == '\\';
    }
    return size;
  }

  private int keep(int size, int next) throws ArtifactJson.LimitException {
    if (size == entry.length) grow();
    entry[size] = (byte) next;
    return size + 1;
  }

  private void grow() throws ArtifactJson.LimitException {
    if (entry.length >= entryMaximum)
      throw PlanLimits.tooLarge(
          "%s holds an entry of more than %,d bytes, the most Studio reads.", name, entryMaximum);
    entry = Arrays.copyOf(entry, (int) Math.min(entryMaximum, entry.length * 2L));
  }

  private boolean take(char expected) throws IOException {
    if (peek() != expected) return false;
    from++;
    return true;
  }

  private int peek() throws IOException {
    return from < to || fill() ? Byte.toUnsignedInt(buffer[from]) : -1;
  }

  private boolean fill() throws IOException {
    if (Thread.currentThread().isInterrupted())
      throw new InterruptedIOException("Reading the plan was stopped");
    int read = input.read(buffer);
    if (read < 0) return false;
    length += read;
    // The size was checked before the file was opened, so this is a file that grew.
    if (length > maximum) throw PlanLimits.tooLarge("%s grew while Studio was reading it.", name);
    if (digest != null) digest.update(buffer, 0, read);
    from = 0;
    to = read;
    return read > 0 || fill();
  }
}
