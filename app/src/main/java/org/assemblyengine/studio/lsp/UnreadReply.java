package org.assemblyengine.studio.lsp;

import java.util.function.Function;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;

/// A reply that arrived whole and met an `Error` in what Studio did with it: Studio's failure, not
/// the engine's. The connection is sound, so only the call it answers fails. A future would keep
/// the `Error` to itself, and its caller would tell the maintainer what the `Error` says.
public final class UnreadReply extends RuntimeException {
  private UnreadReply(Error error) {
    super(
        error instanceof OutOfMemoryError
            ? "Studio ran out of memory reading the engine’s reply."
            : "Studio couldn’t read the engine’s reply.",
        error);
  }

  /// `read`, which takes the reply to a request of `method`, failing with an [UnreadReply] where it
  /// would throw an `Error`.
  public static <T, R> Function<T, R> reading(String method, Function<T, R> read) {
    return reply -> {
      try {
        return read.apply(reply);
      } catch (Error error) {
        StudioDiagnostics.record(
            "engine reply unread method=" + method + " error=" + error.getClass().getSimpleName());
        throw new UnreadReply(error);
      }
    };
  }
}
