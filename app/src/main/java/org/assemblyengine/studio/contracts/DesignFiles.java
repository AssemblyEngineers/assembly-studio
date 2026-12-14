package org.assemblyengine.studio.contracts;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.concurrent.ThreadLocalRandom;

/// Files of a site that Studio writes whole, through a temporary file moved over the target.
///
/// The move keeps the temporary file's mode. `Files.createTempFile` makes a file readable by its
/// owner only, so a design file written through one would end up unlike the rest of the site.
public final class DesignFiles {
  private DesignFiles() {}

  /// The site block and locked libraries cannot hold a new site element.
  public static boolean acceptsElements(Path path) {
    var normalized = path.normalize();
    return !normalized.isAbsolute()
        && !normalized.startsWith("..")
        && normalized.toString().endsWith(".ae")
        && !normalized.equals(Path.of("site.ae"))
        && !normalized.startsWith(Path.of(".ae", "libraries"));
  }

  /// Creates an empty temporary file beside `target` with the mode any new file gets.
  ///
  /// @param prefix the start of the temporary file's name, so a crash that leaves one is
  ///   recognizable
  /// @throws IOException if the file cannot be created
  public static Path temporaryBeside(Path target, String prefix) throws IOException {
    var folder = target.getParent();
    while (true) {
      var temporary =
          folder.resolve(
              prefix + Long.toUnsignedString(ThreadLocalRandom.current().nextLong(), 36) + ".tmp");
      try {
        // No attributes, so the system applies the umask as it does to a plain new file.
        return Files.createFile(temporary);
      } catch (FileAlreadyExistsException taken) {
        // Another file has the name; draw another.
      }
    }
  }

  /// Gives `temporary` the mode `target` has, once its bytes are written, so replacing a file keeps
  /// its mode. A missing target leaves the new file's mode as it is.
  ///
  /// @throws IOException if the mode cannot be read or set
  public static void keepMode(Path temporary, Path target) throws IOException {
    try {
      Files.setPosixFilePermissions(temporary, Files.getPosixFilePermissions(target));
    } catch (NoSuchFileException | UnsupportedOperationException ignored) {
      // A missing target, or a filesystem without POSIX permissions, has no mode to keep.
    }
  }
}
