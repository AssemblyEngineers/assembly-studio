package org.assemblyengine.studio.lsp;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.assemblyengine.studio.contracts.DesignFiles;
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
///
/// The same writers are dated for [#writtenAt], so that a late notice of a write is not taken for a
/// change made when it arrives.
///
/// Apart from the records, this keeps what stood at each design file and kit when the connection
/// last read the site or was told of the file. A solve of one element is answered from the compile
/// the engine already holds, so [#untold] names the files that differ, for Studio to report before
/// it asks.
public final class SavedDocumentWrites {
  static final SavedDocumentWrites UNTRACKED = new SavedDocumentWrites();

  /// The record of a file Studio removed. Compared by identity, never as a digest.
  private static final byte[] ABSENT = new byte[0];

  private final ReentrantLock disk = new ReentrantLock();
  private final Map<Path, byte[]> saved = new ConcurrentHashMap<>();

  // Neither a new connection nor another version ends these, unlike `saved`: every answer asks the
  // file system again, and only [#endDates] takes them back.
  private final Map<Path, Written> dated = new ConcurrentHashMap<>();

  private final Map<Path, Map<String, Object>> told = new ConcurrentHashMap<>();

  /// The [#state] of a file the file system says too little of. Such a file is always reported.
  private static final Map<String, Object> UNKNOWN = Map.of();

  /// What the file system said of a file Studio wrote, and the [System#nanoTime] just after.
  private record Written(Map<String, Object> stamp, long at) {}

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
      date(target);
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
      date(target);
      return now;
    } finally {
      disk.unlock();
    }
  }

  /// Whether a path under a site is one the engine reads as part of the design: a design file or a
  /// kit file. One under any folder whose name starts with a dot is neither: the agent's runtime
  /// writes under `.claude`, and such a file there marked an open review as needing another check.
  public static boolean designFile(Path relative) {
    var name = relative.toString();
    if (!DesignFiles.hasDesignName(relative) && !name.endsWith(".aekit")) return false;
    for (int i = 0; i < relative.getNameCount() - 1; i++)
      if (relative.getName(i).toString().startsWith(".")) return false;
    return true;
  }

  /// Every design file and kit of `site` with its [#state]. A file or folder that cannot be read is
  /// left out. Walks the site, so call it off the event thread.
  static Map<Path, Map<String, Object>> designs(Path site) {
    var found = new HashMap<Path, Map<String, Object>>();
    try {
      Files.walkFileTree(
          site,
          new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path folder, BasicFileAttributes attributes) {
              return !folder.equals(site) && folder.getFileName().toString().startsWith(".")
                  ? FileVisitResult.SKIP_SUBTREE
                  : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
              if (designFile(site.relativize(file))) found.put(file, state(file));
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException unreadable) {
              return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(
                Path folder, @Nullable IOException unreadable) {
              return FileVisitResult.CONTINUE;
            }
          });
    } catch (IOException incomplete) {
      // A file the walk did not reach counts as changed when its notice arrives.
    }
    return found;
  }

  /// Dates every design file and kit of `site` as a run starts, whoever wrote it, so a late notice
  /// of a save made before the run is not taken for a change since. Returns what [#designs] found,
  /// for [#untold]. Call it off the event thread.
  Map<Path, Map<String, Object>> dateDesigns(Path site) {
    var found = designs(site);
    found.keySet().forEach(this::date);
    return found;
  }

  /// A connection is about to read the site, where [#designs] found `found`.
  void reading(Map<Path, Map<String, Object>> found) {
    told.putAll(found);
  }

  /// The files of `found`, and those gone since, that are not as the connection last read them or
  /// was told. A gone one is dated here, as [#dateDesigns] dates the others.
  List<Path> untold(Map<Path, Map<String, Object>> found) {
    var untold = new ArrayList<Path>();
    found.forEach((file, state) -> {
      if (state.equals(UNKNOWN) || !state.equals(told.get(file))) untold.add(file);
    });
    for (var file : told.keySet()) {
      if (found.containsKey(file) || !Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) continue;
      var gone = gone(file);
      if (gone != null) dated.put(file, new Written(gone, System.nanoTime()));
      untold.add(file);
    }
    return untold;
  }

  /// The engine is about to be told of `file`, so it reads what stands there now or something
  /// newer. Call before the report is sent, under the lock that orders reports.
  void telling(Path site, Path file) {
    if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS))
      told.keySet().removeIf(known -> known.startsWith(file));
    else if (designFile(site.relativize(file)) && !Files.isDirectory(file))
      told.put(file, state(file));
  }

  /// The engine was told of Studio's save of the open document at `file`. Takes what the write's
  /// date saw, since this runs on the event thread.
  void toldSave(Path file) {
    var written = dated.get(file);
    if (written != null) told.put(file, written.stamp());
  }

  /// A time, by [System#nanoTime], at which `target` was already as it is now, for a file Studio
  /// wrote or one dated as a run started. Empty when anything has written, replaced or touched it
  /// since, even with the same bytes, and for any other file. It waits for a save in progress: a
  /// watcher can hear of the replacement before it is dated.
  public OptionalLong writtenAt(Path target) {
    disk.lock();
    try {
      var written = dated.get(target);
      if (written == null) return OptionalLong.empty();
      var now = stamp(target, LinkOption.NOFOLLOW_LINKS);
      if (now == null && Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) now = gone(target);
      return written.stamp().equals(now) ? OptionalLong.of(written.at()) : OptionalLong.empty();
    } finally {
      disk.unlock();
    }
  }

  /// Takes back every date, for a watcher that cannot vouch for them: a folder moved away and back
  /// leaves each file in it as Studio left it, after another stood in its place.
  public void endDates() {
    dated.clear();
  }

  private void date(Path target) {
    var stamp = stamp(target, LinkOption.NOFOLLOW_LINKS);
    if (stamp == null) return;
    var written = new Written(stamp, System.nanoTime());
    // A second report of one write keeps the earlier time, which a solve may have started after.
    dated.merge(target, written, (old, now) -> old.stamp().equals(stamp) ? old : now);
  }

  /// Equal only while nothing has written, replaced or touched the file at `target`: the change
  /// time, unlike the other times, cannot be set back. HFS+ keeps these times in whole seconds, so
  /// there a change in place of the same length within the second of the stamp can leave it equal.
  /// Null when it is not a regular file, or where the file system keeps no change time.
  private static @Nullable Map<String, Object> stamp(Path target, LinkOption... options) {
    try {
      var seen =
          Files.readAttributes(
              target, "unix:isRegularFile,ino,size,lastModifiedTime,ctime", options);
      return Boolean.TRUE.equals(seen.get("isRegularFile")) ? seen : null;
    } catch (IOException | UnsupportedOperationException unknown) {
      return null;
    }
  }

  /// What [#told] keeps of the design file at `target`. Unlike a date it follows a link, so a
  /// linked file that has not changed is not reported at every solve.
  private static Map<String, Object> state(Path target) {
    var stamp = stamp(target);
    return stamp == null ? UNKNOWN : stamp;
  }

  /// The date of a file that is gone holds while the folder that would hold it is as it was, since
  /// adding or removing an entry changes that. Null where no such folder can be read.
  private static @Nullable Map<String, Object> gone(Path target) {
    for (var folder = target.getParent(); folder != null; folder = folder.getParent()) {
      try {
        return Map.of(
            "gone", Files.readAttributes(folder, "unix:ino,ctime", LinkOption.NOFOLLOW_LINKS));
      } catch (NoSuchFileException removed) {
        // The folder went with the file.
      } catch (IOException | UnsupportedOperationException unknown) {
        return null;
      }
    }
    return null;
  }

  /// Ends `record` of `target`, unless a later write replaced it.
  void forget(Path target, byte[] record) {
    saved.remove(target, record);
  }

  /// Ends every record. A connection that starts reads every file afresh, and a save still being
  /// written records after this, which is right: its bytes are newer than the read.
  void clear() {
    saved.clear();
    told.clear();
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
