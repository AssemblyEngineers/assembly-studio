package org.assemblyengine.studio.lsp;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.jspecify.annotations.Nullable;

/// The requests one connection to `ae serve` has sent and not yet seen answered, each owned from
/// the moment it is admitted until exactly one of these settles it: its reply, its caller's
/// cancellation or timeout, or the end of the connection.
///
/// A connection owns one table and never shares it, and ids are unique across connections, so a
/// reply can only settle a request of the connection it was read from. Once [#end] has run the
/// table admits nothing more: a request that races the end is refused with the same ending rather
/// than left waiting on a connection that will never answer.
final class PendingRequests {
  /// What [#admit] decided.
  sealed interface Admission {
    /// The request waits, and `reply` settles once.
    record Admitted(CompletableFuture<Object> reply) implements Admission {}

    /// The request was not sent, for the reason `failure` gives.
    record Refused(LiveLanguageServer.RequestFailure failure) implements Admission {}
  }

  private final int limit;
  private final int backgroundLimit;
  private final int reserved;
  private final Map<Long, CompletableFuture<Object>> waiting = new LinkedHashMap<>();
  private final Set<Long> background = new HashSet<>();
  private @Nullable ConnectionEnding ended;

  /// @param limit the most requests the connection holds unanswered
  /// @param backgroundLimit the most of them background streams hold
  /// @param reserved the places background streams never take, kept for requests someone waits on
  PendingRequests(int limit, int backgroundLimit, int reserved) {
    this.limit = limit;
    this.backgroundLimit = backgroundLimit;
    this.reserved = reserved;
  }

  synchronized Admission admit(long id, boolean inBackground) {
    if (ended != null) return new Admission.Refused(LiveLanguageServer.RequestFailure.ended(ended));
    if (waiting.size() >= limit
        || inBackground
            && (waiting.size() >= limit - reserved || background.size() >= backgroundLimit))
      return new Admission.Refused(
          new LiveLanguageServer.RequestFailure(
              "The engine is busy.", "Too many pending requests"));
    var reply = new CompletableFuture<Object>();
    waiting.put(id, reply);
    if (inBackground) background.add(id);
    return new Admission.Admitted(reply);
  }

  /// Whether `reply` still waits under `id`, so its message is still worth writing.
  synchronized boolean waiting(long id, CompletableFuture<Object> reply) {
    return waiting.get(id) == reply;
  }

  /// Takes the request a reply answers, or null when none waits under `id` any longer.
  synchronized @Nullable CompletableFuture<Object> answer(long id) {
    background.remove(id);
    return waiting.remove(id);
  }

  /// Takes `reply` out of the table for its caller, and returns false when something else already
  /// took it: a reply, the end of the connection, or an earlier withdrawal.
  synchronized boolean withdraw(long id, CompletableFuture<Object> reply) {
    if (!waiting.remove(id, reply)) return false;
    background.remove(id);
    return true;
  }

  /// Ends the table and returns the requests still waiting, in the order they were admitted, for
  /// the caller to fail with `ending`. Only the first ending counts.
  synchronized List<CompletableFuture<Object>> end(ConnectionEnding ending) {
    if (ended == null) ended = ending;
    var left = new ArrayList<>(waiting.values());
    waiting.clear();
    background.clear();
    return left;
  }
}
