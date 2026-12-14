package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.assemblyengine.studio.contracts.SitePath;

/// How a restore changes the files of a site, one file at a time. It is a seam so a test can make
/// the writing fail partway, as a crash would; nothing else supplies another one.
public interface FileWrites {
  /// The start of the name of a temporary file, so a crash that leaves one can be cleaned up.
  String TEMPORARY_PREFIX = ".studio-restore-";

  /// Writes into a site with a temporary file in the target's folder and a move onto the target, so
  /// a file is its old bytes or its new bytes and never half of each.
  FileWrites ATOMIC =
      new FileWrites() {
        @Override
        public void put(SitePath.Observation source, Path target) throws IOException {
          var folder = target.getParent();
          Files.createDirectories(folder);
          var temporary = Files.createTempFile(folder, TEMPORARY_PREFIX, ".tmp");
          try {
            source.read(input -> Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING));
            Files.move(
                temporary,
                target,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
          } finally {
            Files.deleteIfExists(temporary);
          }
        }

        @Override
        public void delete(Path target) throws IOException {
          Files.deleteIfExists(target);
        }
      };

  /// Makes `target` hold the bytes of `source`, creating it and its folders when missing.
  ///
  /// @throws IOException if the file cannot be written
  void put(SitePath.Observation source, Path target) throws IOException;

  /// Removes `target`; a file that is already gone is not an error, since a restore that is
  /// finished after a crash deletes again what the first try removed.
  ///
  /// @throws IOException if the file cannot be removed
  void delete(Path target) throws IOException;
}
