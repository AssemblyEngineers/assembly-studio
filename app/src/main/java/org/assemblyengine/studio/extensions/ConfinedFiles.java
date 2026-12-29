package org.assemblyengine.studio.extensions;

import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.studio.contracts.SecureDirectories;

/// Opens paths already selected by host policy. No path component may turn into a symlink before
/// opening.
public final class ConfinedFiles {
  private ConfinedFiles() {}

  /// Reads a complete regular file from a host-validated absolute path, refusing growth and
  /// truncation.
  public static byte[] readBytes(Path target, int maxBytes) throws IOException {
    if (maxBytes < 0) throw new IllegalArgumentException("The byte limit must be nonnegative.");
    // A validated absolute path of a file has a parent.
    try (var directory = openDirectory(Objects.requireNonNull(target.getParent()));
        var channel = openFile(directory, target);
        var input = Channels.newInputStream(channel)) {
      long size = channel.size();
      if (size > maxBytes) throw new IOException("The file exceeds the byte limit.");
      var bytes = new byte[(int) size];
      if (input.readNBytes(bytes, 0, bytes.length) != bytes.length || input.read() != -1)
        throw new IOException("The file changed while it was being read.");
      return bytes;
    }
  }

  static SeekableByteChannel openFile(SecureDirectoryStream<Path> directory, Path target)
      throws IOException {
    var name = target.getFileName();
    if (!directory
        .getFileAttributeView(name, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS)
        .readAttributes()
        .isRegularFile()) throw new IOException("A regular site file is required");
    return directory.newByteChannel(
        name, Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
  }

  static SecureDirectoryStream<Path> openDirectory(Path directory) throws IOException {
    // Canonicalization permits internal links. Descriptor-relative NOFOLLOW traversal prevents
    // a link replacement between canonicalization and opening from escaping the site.
    DirectoryStream<Path> initial = Files.newDirectoryStream(directory.getRoot());
    if (!(initial instanceof SecureDirectoryStream<Path> secure)) {
      initial.close();
      throw new UnsupportedOperationException(
          "Confined site reads require secure directory streams");
    }
    try {
      for (var segment : directory) {
        var next = SecureDirectories.openChild(secure, segment);
        try {
          secure.close();
        } catch (IOException failure) {
          next.close();
          throw failure;
        }
        secure = next;
      }
      return secure;
    } catch (IOException | RuntimeException | Error failure) {
      secure.close();
      throw failure;
    }
  }
}
