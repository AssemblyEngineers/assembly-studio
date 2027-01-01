package org.assemblyengine.studio.diagnostics;

import java.util.IdentityHashMap;
import java.util.Map;

/// The classes, frames and causes of a failure without its messages. An extension, an agent or the
/// Engine can put a design, a conversation or a server name in a message, and the log keeps none of
/// them. Hand this to the logger as the failure, and never the original.
public final class TraceOnly extends Throwable {
  private static final long serialVersionUID = 1L;
  private final String type;

  private TraceOnly(Throwable original) {
    type = original.getClass().getName();
  }

  public static TraceOnly of(Throwable failure) {
    return copy(failure, new IdentityHashMap<>());
  }

  /// Causes can form a cycle, so each failure is copied once.
  private static TraceOnly copy(Throwable original, Map<Throwable, TraceOnly> made) {
    var known = made.get(original);
    if (known != null) {
      return known;
    }
    var copy = new TraceOnly(original);
    made.put(original, copy);
    try {
      copy.setStackTrace(original.getStackTrace());
      var cause = original.getCause();
      if (cause != null) {
        copy.initCause(copy(cause, made));
      }
      for (var suppressed : original.getSuppressed()) {
        copy.addSuppressed(copy(suppressed, made));
      }
    } catch (RuntimeException unreadable) {
      // A failure class can override these methods. Its name is still worth logging, and a broken
      // one must not fail the code that reports it.
    }
    return copy;
  }

  /// A printed stack trace starts each section with this, in place of the class and message.
  @Override
  public String toString() {
    return type;
  }
}
