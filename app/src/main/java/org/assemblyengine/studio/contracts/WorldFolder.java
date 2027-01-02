package org.assemblyengine.studio.contracts;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.READ;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Descriptor-relative operations below the folder of a world or site. Checking a real path and
/// then reopening it by name would allow a changed ancestor to redirect a copy or a restore.
public final class WorldFolder {
  private static final Path ROOT = Path.of("");

  private WorldFolder() {}

  /// Opens the folder at `relative` below `root`, following no link on the way down.
  public static SecureDirectoryStream<Path> directory(Path root, @Nullable Path relative)
      throws IOException {
    DirectoryStream<Path> stream;
    try {
      stream = Files.newDirectoryStream(root);
    } catch (IOException failure) {
      throw new SitePath.ReadFailure(ROOT, true, failure);
    }
    if (!(stream instanceof SecureDirectoryStream<Path> dir)) {
      stream.close();
      throw new IOException("This filesystem cannot open the solver files safely.");
    }
    if (relative == null || relative.equals(ROOT)) return dir;
    try {
      for (var name : relative) {
        var next = SecureDirectories.openChild(dir, name);
        dir.close();
        dir = next;
      }
      return dir;
    } catch (IOException | RuntimeException e) {
      dir.close();
      throw e;
    }
  }

  /// Opens a file below `root`. The options must include [java.nio.file.LinkOption#NOFOLLOW_LINKS].
  public static FileChannel channel(Path root, Path relative, Set<? extends OpenOption> options)
      throws IOException {
    try (var directory = directory(root, relative.getParent())) {
      var opened = directory.newByteChannel(relative.getFileName(), options);
      if (opened instanceof FileChannel file) return file;
      opened.close();
      throw new IOException("The filesystem cannot sync solver files.");
    }
  }

  /// Forces the names in a folder to disk.
  public static void sync(Path root, @Nullable Path relative) throws IOException {
    try (var directory = directory(root, relative);
        var channel = directory.newByteChannel(Path.of("."), Set.of(READ, NOFOLLOW_LINKS))) {
      if (!(channel instanceof FileChannel file))
        throw new IOException("Cannot sync the site directory.");
      file.force(true);
    }
  }

  public static void rename(Path root, Path source, Path target) throws IOException {
    try (var from = directory(root, source.getParent());
        var to = directory(root, target.getParent())) {
      from.move(source.getFileName(), to, target.getFileName());
    }
  }

  /// Removes a file, or an empty folder when `folder` is set.
  public static void delete(Path root, Path relative, boolean folder) throws IOException {
    try (var directory = directory(root, relative.getParent())) {
      if (folder) directory.deleteDirectory(relative.getFileName());
      else directory.deleteFile(relative.getFileName());
    }
  }
}
