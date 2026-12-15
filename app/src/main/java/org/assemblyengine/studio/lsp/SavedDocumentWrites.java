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

/// Coordinates only the disk worker and the Engine watcher. A watch can see a replacement as soon
/// as the move succeeds, before the worker returns and before the editor publishes the save.
public final class SavedDocumentWrites {
  static final SavedDocumentWrites UNTRACKED = new SavedDocumentWrites();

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

  /// A different disk version, including absence, ends the record. A subsequent external change
  /// back to the same bytes then reaches the Engine.
  boolean isEcho(Path site, Path target, boolean deleted) {
    disk.lock();
    try {
      byte[] expected = saved.get(target);
      if (expected == null) return false;
      if (!deleted && matches(site, target, expected)) return true;
      saved.remove(target, expected);
      return false;
    } finally {
      disk.unlock();
    }
  }

  private static boolean matches(Path site, Path target, byte[] expected) {
    try {
      var seen = SitePath.observe(site, site.relativize(target));
      if (seen == null || !seen.attributes().isRegularFile()) return false;
      var digest = sha256();
      seen.read(input ->
          new DigestInputStream(input, digest).transferTo(OutputStream.nullOutputStream()));
      return MessageDigest.isEqual(expected, digest.digest());
    } catch (IOException unreadable) {
      return false;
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
