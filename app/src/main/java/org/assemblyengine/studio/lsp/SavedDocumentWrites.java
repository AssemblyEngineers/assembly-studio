package org.assemblyengine.studio.lsp;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.assemblyengine.studio.contracts.SitePath;

/// The version of each site file the Engine already knows, so that one disk version is reported to
/// it once.
///
/// Three writers record here: the disk worker that saves an open document (whose save reaches the
/// Engine as `didSave`), Studio's report of the files it wrote itself, and the site watcher. Studio
/// and the watcher both see a write Studio made, in either order: the watcher polls (about every
/// ten seconds on macOS) and can also see a replacement as soon as the move succeeds, before the
/// worker returns and before the editor publishes it. Whichever classifies a version first records
/// it and reports it; the other finds it known and drops it.
public final class SavedDocumentWrites {
  static final SavedDocumentWrites UNTRACKED = new SavedDocumentWrites();

  /// The version of a file known to be absent. Compared by identity, never as a digest.
  private static final byte[] ABSENT = new byte[0];

  private final ReentrantLock disk = new ReentrantLock();
  private final Map<Path, byte[]> saved = new ConcurrentHashMap<>();

  SavedDocumentWrites() {}

  /// Opens a worker scope for a write to the canonical disk target. Close on the same worker even
  /// if the write fails. The watcher can classify the replacement as soon as the scope closes.
  public Recording beginWrite(Path target) {
    var recording = new Recording(target);
    if (this != UNTRACKED) disk.lock();
    return recording;
  }

  public final class Recording implements AutoCloseable {
    private final Path target;
    private boolean open = true;

    private Recording(Path target) {
      this.target = target;
    }

    /// Records the exact text of a successful replacement while the write scope is still open.
    public void saved(String text) {
      if (SavedDocumentWrites.this == UNTRACKED) return;
      if (!open || !disk.isHeldByCurrentThread())
        throw new IllegalStateException("Save recording is not held by this worker");
      remember(target, text);
    }

    @Override
    public void close() {
      if (!open) return;
      if (SavedDocumentWrites.this != UNTRACKED) disk.unlock();
      open = false;
    }
  }

  /// A writer that already completed can report its bytes without taking the disk workers' lock.
  void remember(Path target, String text) {
    saved.put(target, sha256().digest(text.getBytes(StandardCharsets.UTF_8)));
  }

  /// Whether the Engine already knows the version now at `target`, absent when `deleted`. When it
  /// does not, records that version as known: the caller reports it. A different disk version,
  /// including absence, replaces the record, so a subsequent change back to earlier bytes still
  /// reaches the Engine.
  boolean known(Path site, Path target, boolean deleted) {
    disk.lock();
    try {
      byte[] now = deleted ? ABSENT : version(site, target);
      byte[] expected = saved.get(target);
      if (now != null && expected != null && same(expected, now)) return true;
      if (now == null) saved.remove(target);
      else saved.put(target, now);
      return false;
    } finally {
      disk.unlock();
    }
  }

  private static boolean same(byte[] expected, byte[] now) {
    if (expected == ABSENT || now == ABSENT) return expected == now;
    return MessageDigest.isEqual(expected, now);
  }

  /// The digest of the regular file at `target`, [#ABSENT] when nothing is there, or null when it
  /// is something else or cannot be read, which no record matches.
  private static byte[] version(Path site, Path target) {
    try {
      var seen = SitePath.observe(site, site.relativize(target));
      if (seen == null) return ABSENT;
      if (!seen.attributes().isRegularFile()) return null;
      var digest = sha256();
      seen.read(input ->
          new DigestInputStream(input, digest).transferTo(OutputStream.nullOutputStream()));
      return digest.digest();
    } catch (IOException unreadable) {
      return null;
    }
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException missing) {
      throw new IllegalStateException("SHA-256 is unavailable", missing);
    }
  }
}
