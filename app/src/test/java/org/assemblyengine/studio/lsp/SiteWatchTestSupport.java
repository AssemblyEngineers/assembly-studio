package org.assemblyengine.studio.lsp;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public final class SiteWatchTestSupport {
  private SiteWatchTestSupport() {}

  public static SavedDocumentWrites trackSavedWrites() {
    return new SavedDocumentWrites();
  }

  /// Asks the watcher's write record to classify the current bytes at the canonical disk target, as
  /// the watcher does: it only consults, and a different version ends the record.
  public static boolean isOwnWrite(SavedDocumentWrites writes, Path site, Path target) {
    return writes.isEcho(site, target, false);
  }

  /// Asks the record, as the watcher does for a deletion event, whether Studio removed `target`.
  public static boolean isOwnDeletion(SavedDocumentWrites writes, Path site, Path target) {
    return writes.isEcho(site, target, true);
  }

  /// Completes after the watcher sees this path. The result says whether it queued a notification.
  public static CompletableFuture<Boolean> nextObservation(LanguageServerSession session, Path file)
      throws Exception {
    var result = new CompletableFuture<Boolean>();
    session
        .watchedBatchProcessedForTest((observed, forwarded) -> {
          if (contains(observed, file)) result.complete(contains(forwarded, file));
        })
        .get(15, TimeUnit.SECONDS);
    return result;
  }

  /// As [#nextObservation(LanguageServerSession, Path)], for a server with no session around it.
  public static CompletableFuture<Boolean> nextObservation(LiveLanguageServer server, Path file)
      throws Exception {
    var result = new CompletableFuture<Boolean>();
    server
        .watchedBatchProcessedForTest((observed, forwarded) -> {
          if (contains(observed, file)) result.complete(contains(forwarded, file));
        })
        .get(15, TimeUnit.SECONDS);
    return result;
  }

  /// Completes after the watcher queues an Engine notification that this path changed.
  public static CompletableFuture<Void> nextForwardedChange(
      LanguageServerSession session, Path file) {
    var result = new CompletableFuture<Void>();
    session.watchedBatchProcessedForTest((observed, forwarded) -> {
      if (contains(forwarded, file)) result.complete(null);
    });
    return result;
  }

  private static boolean contains(List<Map<String, Object>> changes, Path file) {
    return changes.stream()
        .map(change -> Path.of(URI.create((String) change.get("uri"))))
        .anyMatch(file::equals);
  }
}
