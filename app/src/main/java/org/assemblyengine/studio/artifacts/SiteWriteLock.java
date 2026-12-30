package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.assemblyengine.studio.contracts.SecureDirectories;
import org.assemblyengine.studio.contracts.SitePath;
import org.jspecify.annotations.Nullable;

/// Acceptance, checkpoint restoration and conversion share the same exclusion. Only checkpoint work
/// may reuse an enclosing lock, on the same thread and layout.
public record SiteWriteLock(Path root, @Nullable WorldFormat world) {
  public static final Path PENDING = Path.of(".ae/solver-store-accept.pending");
  public static final Path LOCK = Path.of(".ae/solver-store-accept.lock");
  private static final Set<Path> ACTIVE = ConcurrentHashMap.newKeySet();
  private static final ScopedValue<SiteWriteLock> HELD = ScopedValue.newInstance();

  @FunctionalInterface
  public interface Action<T extends @Nullable Object> {
    T run() throws IOException;
  }

  public void checkLayout() throws IOException {
    if (!Files.notExists(root.resolve(".ae-world"), LinkOption.NOFOLLOW_LINKS)
        || !Files.notExists(root.resolve("world.ae"), LinkOption.NOFOLLOW_LINKS)) {
      if (!Files.notExists(root.resolve(PENDING), LinkOption.NOFOLLOW_LINKS))
        throw new IOException(
            "This world still has " + PENDING + " from the earlier site. Keep the pending files.");
      if (world == null) throw new IOException("Studio needs the open assembly.");
    }
    if (world != null) world.checkCurrent();
    else WorldFormat.checkConversion(root);
  }

  public <T extends @Nullable Object> T restoring(Action<T> action) throws IOException {
    if (HELD.isBound() && equals(HELD.get())) {
      checkLayout();
      return action.run();
    }
    return locked(action);
  }

  public <T extends @Nullable Object> T locked(Action<T> action) throws IOException {
    checkLayout();
    // Closing a second descriptor for the same inode can release a process-owned POSIX lock.
    if (!ACTIVE.add(root))
      throw new IOException("Another window is accepting a result for this site.");
    try (var channel = lockChannel();
        var lock = channel.tryLock()) {
      if (lock == null) throw busy(null);
      checkLayout();
      return ScopedValue.where(HELD, this).call(action::run);
    } catch (OverlappingFileLockException busy) {
      throw busy(busy);
    } finally {
      ACTIVE.remove(root);
    }
  }

  private static IOException busy(@Nullable Throwable cause) {
    return new IOException(
        "Another program is accepting a result for this site. Try again when it finishes.", cause);
  }

  private FileChannel lockChannel() throws IOException {
    var file = world == null ? LOCK : Path.of(".ae-world").resolve(LOCK.getFileName());
    var attrs = SitePath.checkReadable(root, file);
    if (attrs != null && !attrs.isRegularFile())
      throw new IOException("The solver acceptance lock is not a regular file.");
    try {
      // A site can have checkpoints before it has ever run a solver.
      if (world == null && Files.notExists(root.resolve(".ae"), LinkOption.NOFOLLOW_LINKS))
        Files.createDirectory(root.resolve(".ae"));
      return open(file);
    } catch (IOException failure) {
      throw new IOException(
          "Studio can’t open " + file + ". Check the file’s permissions.", failure);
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
