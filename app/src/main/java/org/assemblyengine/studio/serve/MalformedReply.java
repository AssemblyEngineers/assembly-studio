package org.assemblyengine.studio.serve;

import java.io.IOException;

/// A reply or notification from `ae serve` that does not satisfy the contract's schema, or whose
/// values do not fit their declared types. It is the engine's fault, or a version mismatch, and
/// nothing a retry changes, so it is kept apart from a [ServeError] refusal.
public sealed class MalformedReply extends IOException permits JobClient.UnreadableResult {
  private final String method;

  MalformedReply(String method, RuntimeException cause) {
    super("Malformed " + method + ": " + cause.getMessage(), cause);
    this.method = method;
  }

  /// The request method or notification the bad message answered or carried.
  public String method() {
    return method;
  }
}
