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
import org.jspecify.annotations.Nullable;

/// The bytes Studio itself wrote to the site's design sources since the current Engine connection
/// started, so the site watcher can drop its later report of them.
///
/// A record says only what Studio classified, never what the Engine knows: every compile reads the
/// whole site from disk. Two writers record: the disk worker that saves an open document (whose
/// save reaches the Engine as `didSave`), and Studio's report of the files it wrote itself, which
/// always reaches the Engine. The watcher only consults the record, and a different version,
/// including absence, ends it. The watcher never records what it saw: a file can change and change
/// back between two polls while a compile reads the middle version, and such a record would drop
/// the change back. A new connection starts with an empty record, since it reads the site afresh.
///
/// Studio and the watcher see a write of Studio's in either order. The watcher polls (about every
/// ten seconds on macOS), but an immediate one, such as inotify, can see a replacement as soon as
/// the move succeeds, before the worker returns and the editor publishes it. It then reports the
/// write and Studio reports it again: one redundant report, accepted so that Studio's report always
/// follows the open tabs.
public final class SavedDocumentWrites {
  static final SavedDocumentWrites UNTRACKED = new SavedDocumentWrites();

  /// The record of a file Studio removed. Compared by identity, never as a digest.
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

  /// Records the design source Studio just wrote at `target`, a removal included, so the watcher
  /// drops its report of the same bytes. Returns the record, for [#forget], or null when the file
  /// is something else or cannot be read, which leaves no record. Reads the file under the disk
  /// workers' lock, so call it only for design sources, never for a store or a jar.
  byte @Nullable [] recordWritten(Path site, Path target) {
    disk.lock();
    try {
      byte[] now = version(site, target);
      if (now == null) saved.remove(target);
      else saved.put(target, now);
      return now;
    } finally {
      disk.unlock();
    }
  }

  /// Ends `record` of `target`, unless a later write replaced it.
  void forget(Path target, byte[] record) {
    saved.remove(target, record);
  }

  /// Ends every record. A connection that starts reads every file afresh, and a save still being
  /// written records after this, which is right: its bytes are newer than the read.
  void clear() {
    saved.clear();
  }

  /// Whether the watcher's report of `target`, absent when `deleted`, is Studio's own write.
  /// Consults the record only: a different version, including absence, ends it, so a subsequent
  /// change back to the same bytes reaches the Engine.
  boolean isEcho(Path site, Path target, boolean deleted) {
    disk.lock();
    try {
      byte[] expected = saved.get(target);
      if (expected == null) return false;
      boolean same =
          deleted
              ? expected == ABSENT
              : expected != ABSENT && MessageDigest.isEqual(expected, version(site, target));
      if (same) return true;
      saved.remove(target, expected);
      return false;
    } finally {
      disk.unlock();
    }
  }

  /// The digest of the regular file at `target`, [#ABSENT] when nothing is there, or null when it
  /// is something else or cannot be read.
  private static byte @Nullable [] version(Path site, Path target) {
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
