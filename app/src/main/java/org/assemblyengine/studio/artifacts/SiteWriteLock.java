package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.contracts.SecureDirectories;
import org.assemblyengine.studio.contracts.SitePath;
import org.jspecify.annotations.Nullable;

/// Acceptance, checkpoint restoration and conversion share the same exclusion. Only checkpoint work
/// may reuse an enclosing lock, on the same thread and layout.
public record SiteWriteLock(Path root, @Nullable WorldFormat world) {
  public static final Path PENDING = Path.of(".ae/solver-store-accept.pending");
  public static final Path LOCK = Path.of(".ae/solver-store-accept.lock");
  public static final Path WORLD_PENDING = Path.of(".ae-world").resolve(PENDING.getFileName());
  private static final Set<Path> ACTIVE = ConcurrentHashMap.newKeySet();
  private static final ScopedValue<SiteWriteLock> HELD = ScopedValue.newInstance();

  @FunctionalInterface
  public interface Action<T extends @Nullable Object> {
    T run() throws IOException;
  }

  public void checkLayout() throws IOException {
    WorldFormat.checkConversion(root);
    if (world != null
        || !Files.exists(root.resolve("site.ae"), LinkOption.NOFOLLOW_LINKS)
            && !Files.notExists(root.resolve(".ae-world"), LinkOption.NOFOLLOW_LINKS)) {
      if (!Files.notExists(root.resolve(PENDING), LinkOption.NOFOLLOW_LINKS))
        throw new IOException(
            "This world still has " + PENDING + " from the earlier site. Keep the pending files.");
      if (world == null) throw new NewerWorld.Refused();
    }
    if (world == null) {
      NewerWorld.requireOlderForm(root);
    } else {
      if (!root.equals(world.root())
          || Files.exists(root.resolve("site.ae"), LinkOption.NOFOLLOW_LINKS))
        throw new IOException("The site layout changed. Reopen the site.");
      world.checkCurrent();
    }
  }

  private boolean sameScope(SiteWriteLock other) {
    return root.equals(other.root())
        && (world == null
            ? other.world == null
            : other.world != null && world.sameScope(other.world));
  }

  public <T extends @Nullable Object> T restoring(Action<T> action) throws IOException {
    if (HELD.isBound() && sameScope(HELD.get())) {
      checkLayout();
      return action.run();
    }
    return locked(action);
  }

  public <T extends @Nullable Object> T locked(Action<T> action) throws IOException {
    checkLayout();
    // Closing a second descriptor for the same inode can release a process-owned POSIX lock.
    if (!ACTIVE.add(root))
      throw new Busy("Another window is accepting a result for this site.", null);
    try (var channel = lockChannel();
        var lock = channel.tryLock()) {
      if (lock == null) throw busy(null);
      if (!checkLockFile()) throw new IOException("The solver acceptance lock disappeared.");
      checkLayout();
      return ScopedValue.where(HELD, this).call(action::run);
    } catch (OverlappingFileLockException busy) {
      throw busy(busy);
    } finally {
      ACTIVE.remove(root);
    }
  }

  public static final class Busy extends IOException {
    private Busy(String message, @Nullable Throwable cause) {
      super(message, cause);
    }
  }

  private static Busy busy(@Nullable Throwable cause) {
    return new Busy(
        "Another program is accepting a result for this site. Try again when it finishes.", cause);
  }

  private boolean checkLockFile() throws IOException {
    var attrs = SitePath.checkReadable(root, LOCK);
    if (attrs == null) return false;
    if (!attrs.isRegularFile()
        || !Objects.equals(
            1, Files.getAttribute(root.resolve(LOCK), "unix:nlink", LinkOption.NOFOLLOW_LINKS)))
      throw new IOException("The solver acceptance lock must be a single regular file.");
    return true;
  }

  private FileChannel lockChannel() throws IOException {
    if (!checkLockFile()) {
      var pending = world == null ? PENDING : WORLD_PENDING;
      if (!Files.notExists(root.resolve(pending), LinkOption.NOFOLLOW_LINKS))
        throw new IOException("The lock is missing for " + pending + ". Keep the pending files.");
    }
    try {
      Files.createDirectories(root.resolve(".ae"));
      return open(LOCK);
    } catch (IOException failure) {
      throw new IOException(
          "Studio can’t open " + LOCK + ". Check the file’s permissions.", failure);
    }
  }

  private FileChannel open(Path file) throws IOException {
    try (var directory = Files.newDirectoryStream(root)) {
      if (!(directory instanceof SecureDirectoryStream<Path> parent))
        throw new IOException("This filesystem cannot open the solver files safely.");
      try (var metadata = SecureDirectories.openChild(parent, file.getName(0))) {
        var channel =
            metadata.newByteChannel(
                file.getFileName(),
                Set.of(
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS));
        if (channel instanceof FileChannel result) return result;
        channel.close();
        throw new IOException("The filesystem cannot lock the solver files.");
      }
    }
  }
}
