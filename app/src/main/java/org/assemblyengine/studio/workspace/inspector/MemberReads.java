package org.assemblyengine.studio.workspace.inspector;

import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.workspace.inspector.ElementFormState.Read;
import org.jspecify.annotations.Nullable;

/// Reads an element's settings from the engine, keeps recent replies, and hands each reply back on
/// the event thread only while its read is still current.
///
/// The cache is cleared when the language server's [ReadState] changes or a refresh is forced. It
/// keeps only replies that are not stale and were read for a snapshot, and at most 32 of them.
/// After [#close] no reply is handed back.
final class MemberReads {
  private static final int CACHED = 32;

  /// Where a read's outcome goes, always on the event thread.
  interface Replies {
    void loaded(Read read, WorkspaceClient.Members reply);

    /// The read failed or cannot be used; `problem` is null when there is nothing to say yet.
    void failed(Read read, @Nullable DesignMessage problem);

    /// The builder asked to read the settings again after a failure.
    void retry(Read read);
  }

  private final LanguageServer lsp;
  private final Predicate<Read> current;
  private final Replies replies;
  private final LinkedHashMap<WorkspaceClient.ElementTarget, WorkspaceClient.Members> cache =
      new LinkedHashMap<>();
  private @Nullable ReadState cachedAt;
  private boolean closed;

  /// @param current whether a read still belongs to the shown declaration and its source
  MemberReads(LanguageServer lsp, Predicate<Read> current, Replies replies) {
    this.lsp = lsp;
    this.current = current;
    this.replies = replies;
  }

  /// Clears the cache when the server's state has changed since it was filled, or when `force`.
  void invalidate(ReadState read, boolean force) {
    if (force || !read.equals(cachedAt)) {
      cachedAt = read;
      cache.clear();
    }
  }

  /// Forgets every reply, before the builder retries a read.
  void forget() {
    cache.clear();
  }

  /// Reads `read`'s declaration from `workspace`, or from the cache.
  void load(Read read, WorkspaceClient workspace) {
    var target = read.declaration().target();
    var cached = cache.get(target);
    var request =
        cached == null
            ? workspace.members(
                target.path(), target.start(), read.source().snapshot().orElse(null))
            : CompletableFuture.completedFuture(cached);
    request.whenComplete(
        (reply, failure) -> SwingUtilities.invokeLater(() -> deliver(read, reply, failure)));
  }

  /// Checks freshness on the event thread before a reply can be cached or replace a live form.
  private void deliver(
      Read read, WorkspaceClient.@Nullable Members reply, @Nullable Throwable failure) {
    if (closed || !current.test(read)) return;
    if (failure != null) {
      replies.failed(
          read,
          DesignMessage.loadProblem(
              failure,
              "Studio couldn’t load the settings for " + read.declaration().element().name() + ".",
              () -> replies.retry(read)));
      return;
    }
    // A read that did not fail has its reply.
    var answered = Objects.requireNonNull(reply);
    if (!read.matches(answered)) {
      replies.failed(
          read,
          new DesignMessage(
              DesignMessage.Kind.PROBLEM,
              "The engine returned settings for a different element or design.",
              "",
              new DesignMessage.Action(
                  DesignMessage.RETRY_SETTINGS, "Retry", () -> replies.retry(read))));
      return;
    }
    if (answered.retained().stale() && lsp.checkingDesign()) {
      replies.failed(read, null);
      return;
    }
    replies.loaded(read, answered);
  }

  /// Keeps `reply` for the next read of its declaration, when it can be reused.
  void cache(Read read, WorkspaceClient.Members reply) {
    if (read.source().snapshot().isEmpty() || reply.retained().stale()) return;
    cache.put(read.declaration().target(), reply);
    if (cache.size() > CACHED) cache.pollFirstEntry();
  }

  /// Drops every reply that arrives from now on.
  void close() {
    closed = true;
  }
}
