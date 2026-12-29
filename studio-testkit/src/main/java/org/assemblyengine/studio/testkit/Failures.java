package org.assemblyengine.studio.testkit;

import org.jspecify.annotations.Nullable;

/// Keeps the first failure when every operation in a sequence must be attempted.
final class Failures {
  private final @Nullable Throwable primary;
  private @Nullable Throwable failure;

  Failures() {
    this(null);
  }

  Failures(@Nullable Throwable primary) {
    this.primary = primary;
    failure = primary;
  }

  void run(Runnable operation) {
    try {
      operation.run();
    } catch (RuntimeException | Error caught) {
      if (failure == null) failure = caught;
      else if (failure != caught) failure.addSuppressed(caught);
    }
  }

  boolean failed() {
    return failure != null;
  }

  void finish() {
    // A supplied primary is already propagating from the operation that failed.
    if (primary != null) return;
    if (failure instanceof RuntimeException error) throw error;
    if (failure instanceof Error error) throw error;
  }
}
