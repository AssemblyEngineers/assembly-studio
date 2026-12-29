package org.assemblyengine.studio.lsp;

import java.util.Map;
import org.assemblyengine.studio.lsp.LanguageContext.Change;
import org.assemblyengine.studio.lsp.LanguageContext.Input;
import org.assemblyengine.studio.lsp.LanguageServer.SavedInput;
import org.jspecify.annotations.Nullable;

/// The confirmed inputs of one connection and the inputs still owed to the site.
///
/// LiveLanguageServer owns the lock and admits and settles requests under it. A missing input in a
/// reply can leave a saved choice outstanding: KEEP only keeps what this engine already uses.
final class ContextSelection {
  record Request(Change snapshot, Change registry, boolean restoring) {
    Map<String, @Nullable Object> parameters() {
      return LanguageContext.params(snapshot, registry);
    }
  }

  private @Nullable LanguageContext confirmed;
  // The remaining slots of a carried selection. Only confirmed's generation describes this
  // connection.
  private @Nullable LanguageContext outstanding;
  private @Nullable Throwable refusal;
  private @Nullable Request restoration;
  private int pendingChoices;

  ContextSelection(@Nullable LanguageContext inherited) {
    outstanding = inherited == null || inherited.empty() ? null : inherited;
  }

  @Nullable LanguageContext confirmed() {
    return confirmed;
  }

  @Nullable LanguageContext chosen() {
    return confirmed == null ? outstanding : confirmed;
  }

  @Nullable Throwable refusal() {
    return refusal;
  }

  boolean restoring() {
    return restoration != null;
  }

  boolean canRetry() {
    // A replay queued behind an unanswered user choice could put a saved input back over it.
    return refusal != null && outstanding != null && restoration == null && pendingChoices == 0;
  }

  @Nullable Request restore() {
    if (outstanding == null) return null;
    return new Request(select(outstanding.snapshot()), select(outstanding.registry()), true);
  }

  private static Change select(@Nullable Input input) {
    return input == null ? Change.KEEP : Change.select(input.selector());
  }

  void sent(Request request) {
    if (request.restoring()) restoration = request;
    else pendingChoices++;
  }

  /// Studio queues context requests in order, and the engine answers each on its reader before
  /// handling the next. Even with a newer choice queued, this reply says what the engine accepted.
  void accepted(Request request, LanguageContext accepted) {
    confirmed = accepted;
    if (outstanding != null) {
      var snapshot = remaining(outstanding.snapshot(), accepted.snapshot(), request.snapshot());
      var registry = remaining(outstanding.registry(), accepted.registry(), request.registry());
      outstanding = saved(accepted.generation(), snapshot, registry);
    }
    // A user choice can only be queued after a replay that is still outstanding. Its accepted
    // context supersedes any replay refusal which a timeout callback has yet to deliver.
    if (!request.restoring()) pendingChoices--;
    restoration = null;
    refusal = null;
  }

  private static @Nullable Input remaining(
      @Nullable Input saved, @Nullable Input accepted, Change change) {
    // An accepted CLEAR retires the saved choice even if the worker already had no input.
    return accepted == null && !Change.CLEAR.equals(change) ? saved : null;
  }

  /// A refusal or timeout supplies no accepted inputs. A newer accepted choice can already have
  /// retired the replay by the time its timeout completion runs.
  boolean failed(Request request, Throwable failure) {
    if (!request.restoring()) {
      pendingChoices--;
      return canRetry();
    }
    if (request != restoration) return false;
    restoration = null;
    refusal = failure;
    return true;
  }

  boolean matchesCompile(long generation) {
    // ae/status names a generation but cannot confirm the selectors of an unanswered request.
    return generation == (confirmed == null ? 0 : confirmed.generation());
  }

  boolean accountsForSavedInputs(long generation) {
    return outstanding == null && matchesCompile(generation);
  }

  @Nullable SavedInput unchosenSavedInput() {
    if (confirmed == null || outstanding == null) return null;
    return outstanding.snapshot() != null ? SavedInput.SNAPSHOT : SavedInput.BLOCK_LIST;
  }

  @Nullable LanguageContext forReconnect() {
    if (confirmed == null) return outstanding;
    var snapshot = confirmed.snapshot();
    var registry = confirmed.registry();
    if (outstanding != null) {
      if (snapshot == null) snapshot = outstanding.snapshot();
      if (registry == null) registry = outstanding.registry();
    }
    return saved(confirmed.generation(), snapshot, registry);
  }

  void reconnecting() {
    outstanding = forReconnect();
    confirmed = null;
    refusal = null;
    restoration = null;
    pendingChoices = 0;
  }

  private static @Nullable LanguageContext saved(
      long generation, @Nullable Input snapshot, @Nullable Input registry) {
    return snapshot == null && registry == null
        ? null
        : new LanguageContext(generation, snapshot, registry);
  }
}
