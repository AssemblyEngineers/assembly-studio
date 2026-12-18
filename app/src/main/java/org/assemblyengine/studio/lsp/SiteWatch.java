package org.assemblyengine.studio.lsp;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Function;
import org.assemblyengine.studio.lsp.DocumentLifecycle.Buffer;
import org.assemblyengine.studio.lsp.LanguageServer.FileEvent;

/// The site watcher of the current engine connection, and how disk changes become the
/// `didChangeWatchedFiles` the engine is sent: those the watcher sees, and those Studio reports it
/// wrote itself, which reach the engine at once instead of at the watcher's next poll.
///
/// Both pass the same rules. A disk version the engine already knows is dropped, whether Studio's
/// save, Studio's report or the watcher recorded it, so each of Studio's writes is reported once
/// whichever sees it first. A file whose disk text equals the buffer open for it is no source edit.
/// The server decides, under its lock, whether a batch still belongs to the connection that saw it.
/// The watcher is installed and released only under that lock, and closed on another thread, since
/// closing a watch service can wait on its poller.
final class SiteWatch {
  /// What the server answers for the watch of one connection.
  interface Changes {
    /// Whether the connection `epoch` takes watched changes now.
    boolean accepting(long epoch);

    /// Under the server's lock: runs `install` and returns true when the connection `epoch` still
    /// owns `process`.
    boolean adopt(long epoch, Process process, Runnable install);

    /// The watch of `epoch` overflowed, or failed when `overflow` is false; the server may end
    /// `process` so a fresh one sees the site again.
    void fault(long epoch, Process process, boolean overflow);

    /// Sends `changes` to the engine; returns false when the connection has moved on.
    boolean report(List<Map<String, Object>> changes, boolean sourceChanged, long epoch);

    /// Asks the engine to read the site again after the watch was registered.
    void rescan(long epoch);
  }

  private final Path site;
  private final SavedDocumentWrites written;
  private final Function<Path, Buffer> openBuffer;
  private final Changes changes;
  private volatile SiteWatcher watcher;
  private volatile BiConsumer<List<Map<String, Object>>, List<Map<String, Object>>> processed =
      (observed, forwarded) -> {};

  /// @param openBuffer the buffer open for a site-relative path, read under the server's lock
  SiteWatch(
      Path site, SavedDocumentWrites written, Function<Path, Buffer> openBuffer, Changes changes) {
    this.site = site;
    this.written = written;
    this.openBuffer = openBuffer;
    this.changes = changes;
  }

  /// Watches the site for the connection `epoch` of `p` until the watcher is released. Completes
  /// `registered` once every directory is registered. Runs on the calling thread.
  void watch(Process p, long epoch, CompletableFuture<Void> registered) {
    try {
      var active =
          new SiteWatcher(
              site,
              reported -> {
                changed(reported, epoch);
                if (reported.isEmpty()) registered.complete(null);
              },
              () -> changes.fault(epoch, p, true),
              failure -> changes.fault(epoch, p, false));
      if (!changes.adopt(epoch, p, () -> watcher = active)) {
        active.close();
        return;
      }
      active.run();
    } catch (IOException e) {
      changes.fault(epoch, p, false);
    }
  }

  /// Closes the watcher on another thread. Called under the server's lock.
  void release() {
    var old = watcher;
    watcher = null;
    if (old == null) return;
    Thread.ofVirtual()
        .start(() -> {
          try {
            old.close();
          } catch (IOException ignored) {
          }
        });
  }

  /// Hears each batch after it is processed: what was observed and what was forwarded.
  void onBatchForTest(BiConsumer<List<Map<String, Object>>, List<Map<String, Object>>> listener) {
    processed = listener;
  }

  /// Studio wrote `files`, relative to the site, other than by saving an open document. Reports the
  /// versions the engine does not know yet to the connection `epoch`, on the calling thread. Takes
  /// the write record's lock, which a save worker holds while it writes one file.
  ///
  /// Nothing is recorded while the connection takes no changes: the watcher then reports the files
  /// to a later connection, or the next connection reads the site afresh.
  void written(List<Path> files, long epoch) {
    if (!changes.accepting(epoch)) return;
    var observed = new ArrayList<Map<String, Object>>();
    for (var relative : files) {
      var file = site.resolve(relative).normalize();
      // A folder Studio made holds nothing the engine reads; its files are reported themselves.
      if (Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) continue;
      var event =
          Files.exists(file, LinkOption.NOFOLLOW_LINKS) ? FileEvent.CHANGED : FileEvent.DELETED;
      observed.add(Map.of("uri", file.toUri().toString(), "type", event.wire));
    }
    forward(observed, epoch);
  }

  private void changed(List<Map<String, Object>> reported, long epoch) {
    if (!changes.accepting(epoch)) return;
    if (reported.isEmpty()) {
      changes.rescan(epoch);
      return;
    }
    var forwarded = forward(reported, epoch);
    if (forwarded != null) processed.accept(reported, forwarded);
  }

  /// Sends the changes in `observed` whose versions the engine does not know yet. Returns them, or
  /// null when the connection has moved on.
  private List<Map<String, Object>> forward(List<Map<String, Object>> observed, long epoch) {
    var forwarded = observed.stream().filter(change -> !known(change)).toList();
    if (!forwarded.isEmpty()
        && !changes.report(forwarded, forwarded.stream().anyMatch(this::designSourceEvent), epoch))
      return null;
    return forwarded;
  }

  private boolean designSourceEvent(Map<String, Object> change) {
    var file = Path.of(URI.create((String) change.get("uri")));
    String name = file.getFileName().toString();
    if (!name.endsWith(".ae")) return name.equals("ae.lock") || name.endsWith(".jar");
    var open = openBuffer.apply(site.relativize(file));
    // Studio saving an already checked open buffer is not a second source edit.
    if (open == null || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return true;
    try {
      return !open.text().equals(Files.readString(file));
    } catch (IOException unreadable) {
      return true;
    }
  }

  private boolean known(Map<String, Object> change) {
    var file = Path.of(URI.create((String) change.get("uri"))).toAbsolutePath().normalize();
    return written.known(site, file, Objects.equals(change.get("type"), FileEvent.DELETED.wire));
  }
}
