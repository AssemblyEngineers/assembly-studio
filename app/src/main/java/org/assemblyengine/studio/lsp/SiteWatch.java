package org.assemblyengine.studio.lsp;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Function;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.contracts.LibraryStore;
import org.assemblyengine.studio.lsp.DocumentLifecycle.Buffer;
import org.assemblyengine.studio.lsp.LanguageServer.FileEvent;
import org.jspecify.annotations.Nullable;

/// The site watcher of the current engine connection, and how disk changes become the
/// `didChangeWatchedFiles` the engine is sent: those the watcher sees, and those Studio reports it
/// wrote itself, which reach the engine at once instead of at the watcher's next poll.
///
/// Studio's report is always sent, and records the design sources it names; the watcher drops a
/// change whose bytes Studio recorded, its own saves included (see [SavedDocumentWrites]). For
/// both, a file whose disk text equals the buffer open for it is no source edit. The server
/// decides, under its lock, whether a batch still belongs to the connection that saw it. The
/// watcher is installed and released only under that lock, and closed on another thread, since
/// closing a watch service can wait on its poller.
final class SiteWatch {
  /// What the server answers for the watch of one connection.
  interface Changes {
    /// Whether the connection `epoch` takes watched changes now.
    boolean accepting(long epoch);

    /// Under the server's lock: runs `install` and returns true when the connection `epoch` still
    /// owns `process`.
    boolean adopt(long epoch, Process process, Runnable install);

    /// The watch of `epoch` overflowed when `failure` is null, or failed with it; the server may
    /// end `process` so a fresh one sees the site again.
    void fault(long epoch, Process process, @Nullable Exception failure);

    /// Sends `changes` to the engine; returns false when the connection has moved on.
    boolean report(List<Map<String, Object>> changes, boolean sourceChanged, long epoch);

    /// Asks the engine to read the site again after the watch was registered.
    void rescan(long epoch);
  }

  private final Path site;
  private final @Nullable Path assembly;
  private final Path lock;
  private final SavedDocumentWrites written;
  private final Function<Path, @Nullable Buffer> openBuffer;
  private final Changes changes;
  private volatile @Nullable SiteWatcher watcher;
  private volatile BiConsumer<List<Map<String, Object>>, List<Map<String, Object>>> processed =
      (observed, forwarded) -> {};

  /// @param openBuffer the buffer open for a site-relative path, read under the server's lock
  SiteWatch(
      Path site,
      @Nullable Path assembly,
      SavedDocumentWrites written,
      Function<Path, @Nullable Buffer> openBuffer,
      Changes changes) {
    this.site = site;
    this.assembly = assembly;
    this.lock = site.resolve(LibraryStore.lock(assembly != null));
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
              assembly,
              reported -> {
                changed(reported, epoch);
                if (reported.isEmpty()) registered.complete(null);
              },
              () -> changes.fault(epoch, p, null),
              failure -> changes.fault(epoch, p, failure),
              false);
      if (!changes.adopt(epoch, p, () -> watcher = active)) {
        active.close();
        return;
      }
      active.run();
    } catch (IOException e) {
      changes.fault(epoch, p, e);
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

  /// Studio wrote `files`, relative to the site, other than by saving an open document. Sends them
  /// all to the connection `epoch`, on the calling thread, and records the design sources among
  /// them, kits included, so the watcher drops its later report. Only design sources are read and
  /// hashed, under the write record's lock, which a save worker holds while it writes one file; a
  /// store or a jar is sent unrecorded, and the watcher reports it once more.
  ///
  /// Nothing is recorded while the connection takes no changes, and what was recorded is ended when
  /// the connection moved on before the report went out: the watcher then reports the files, or the
  /// next connection reads the site afresh.
  void written(List<Path> files, long epoch) {
    if (!changes.accepting(epoch)) return;
    var observed = new ArrayList<Map<String, Object>>();
    var recorded = new HashMap<Path, byte[]>();
    for (var relative : files) {
      var file = site.resolve(relative).normalize();
      // A folder Studio made holds nothing the engine reads; its files are reported themselves.
      if (Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) continue;
      var event =
          Files.exists(file, LinkOption.NOFOLLOW_LINKS) ? FileEvent.CHANGED : FileEvent.DELETED;
      observed.add(Map.of("uri", file.toUri().toString(), "type", event.wire));
      if (designSource(file)) {
        var record = written.recordWritten(site, file);
        if (record != null) recorded.put(file, record);
      }
    }
    if (observed.isEmpty()) return;
    if (!changes.report(observed, observed.stream().anyMatch(this::designSourceEvent), epoch))
      recorded.forEach(written::forget);
  }

  private void changed(List<Map<String, Object>> reported, long epoch) {
    if (!changes.accepting(epoch)) return;
    if (reported.isEmpty()) {
      changes.rescan(epoch);
      return;
    }
    var forwarded = reported.stream().filter(change -> !ownWrite(change)).toList();
    if (!forwarded.isEmpty()
        && !changes.report(forwarded, forwarded.stream().anyMatch(this::designSourceEvent), epoch))
      return;
    processed.accept(reported, forwarded);
  }

  /// A design file, a kit or the site's lock: what Studio writes small and the engine compiles.
  private boolean designSource(Path file) {
    String name = file.getFileName().toString();
    return DesignFiles.hasDesignName(file) || name.endsWith(".aekit") || file.equals(lock);
  }

  private boolean designSourceEvent(Map<String, Object> change) {
    var file = Path.of(URI.create((String) change.get("uri")));
    String name = file.getFileName().toString();
    if (!DesignFiles.hasDesignName(file) && !name.endsWith(".aekit"))
      return file.equals(lock) || name.endsWith(".jar");
    var open = openBuffer.apply(site.relativize(file));
    // Studio saving an already checked open buffer is not a second source edit.
    if (open == null || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return true;
    try {
      return !open.text().equals(Files.readString(file));
    } catch (IOException unreadable) {
      return true;
    }
  }

  private boolean ownWrite(Map<String, Object> change) {
    var file = Path.of(URI.create((String) change.get("uri"))).toAbsolutePath().normalize();
    return written.isEcho(site, file, Objects.equals(change.get("type"), FileEvent.DELETED.wire));
  }
}
