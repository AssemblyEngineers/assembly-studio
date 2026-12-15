package org.assemblyengine.studio.lsp;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public final class SiteWatchTestSupport {
  private SiteWatchTestSupport() {}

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
