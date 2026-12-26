package org.assemblyengine.studio.contracts;

import java.io.IOException;
import java.nio.file.LinkOption;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.BasicFileAttributeView;

/// Walks directories through open descriptors.
public final class SecureDirectories {
  private SecureDirectories() {}

  /// Opens one child of an open directory without following a link. Use it in place of
  /// [SecureDirectoryStream#newDirectoryStream], which before JDK 28 mishandles a child that opens
  /// but is no directory (JDK-8392711): it closes one descriptor twice and leaves another open. The
  /// second close takes whatever any thread opened under that number in between, so an unrelated
  /// read or save fails, or goes to another file.
  ///
  /// The type is therefore asked first. A child replaced by a file between the question and the
  /// open still reaches the fault. A link is left to the open, which refuses it.
  public static SecureDirectoryStream<Path> openChild(SecureDirectoryStream<Path> parent, Path name)
      throws IOException {
    var child =
        parent
            .getFileAttributeView(name, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS)
            .readAttributes();
    if (!child.isDirectory() && !child.isSymbolicLink())
      throw new NotDirectoryException(name.toString());
    return parent.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS);
  }
}
