package org.assemblyengine.studio.lsp;

import org.jspecify.annotations.Nullable;

/// Why `ae serve` stopped its compile process, and what starts the next check of the design.
///
/// The engine answers every query the process held with the stop and announces it, then acts by
/// reason: after an overflow it starts a new process and asks for the open text again; after a time
/// limit it starts a new process but refuses the same inputs until they change; after an exit or a
/// result it couldn't store it starts no process until the next request.
enum CompileStop {
  TIME_LIMIT(
      "time_limit",
      Next.CHANGED_INPUTS,
      "Design checks stopped because they took too long. They run again once the design, world"
          + " snapshot or block list changes."),
  OVERFLOW(
      "overflow",
      Next.ENGINE,
      "Design checks restarted because too many changes arrived at once. They continue by"
          + " themselves."),
  EXITED(
      "exited",
      Next.NEXT_REQUEST,
      "Design checks stopped because the engine’s checker ended. They start again when you edit"
          + " the design or choose Retry design checks."),
  RESOURCE(
      "resource",
      Next.NEXT_REQUEST,
      "Design checks stopped because the engine couldn’t store their results. They start again when"
          + " you edit the design or choose Retry design checks."),
  /// A reason this Studio does not know. Only a new process is certain to check again.
  UNKNOWN(
      null, Next.RESTART, "Design checks stopped. Restart the engine to check the design again.");

  /// What starts the next check.
  enum Next {
    /// The engine, by itself.
    ENGINE,
    /// Any request that needs a compile, such as the query an edit or Retry sends.
    NEXT_REQUEST,
    /// Only inputs that differ from the ones that stopped.
    CHANGED_INPUTS,
    /// Only a new engine process.
    RESTART
  }

  private final @Nullable String word;
  private final Next next;
  private final String sentence;

  CompileStop(@Nullable String word, Next next, String sentence) {
    this.word = word;
    this.next = next;
    this.sentence = sentence;
  }

  /// The stop for the `reason` of an `ae/compile/stopped` or a `Compile stopped` refusal.
  static CompileStop of(@Nullable Object reason) {
    for (var stop : values()) if (stop.word != null && stop.word.equals(reason)) return stop;
    return UNKNOWN;
  }

  /// The engine's word for the reason, or null for one this Studio does not know.
  @Nullable String word() {
    return word;
  }

  /// What happened and what starts the next check, for the person.
  String sentence() {
    return sentence;
  }

  /// Whether the engine checks again with no request from Studio, so the check has not ended.
  boolean checksAgainByItself() {
    return next == Next.ENGINE;
  }

  /// Whether asking again, with the same inputs, starts a check.
  boolean retry() {
    return next == Next.NEXT_REQUEST;
  }
}
