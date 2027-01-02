package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collection;
import java.util.Objects;
import org.assemblyengine.studio.contracts.DurableFiles;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.contracts.WorldFiles;

/// How a restore changes the files of a site, one file at a time. Tests can interrupt a restore or
/// simulate a save by another editor between files.
public interface FileWrites {
  /// The start of the name of a temporary file, so a crash that leaves one can be cleaned up.
  String TEMPORARY_PREFIX = ".studio-restore-";

  /// Writes into a site with a temporary file in the target's folder and a move onto the target, so
  /// a file is its old bytes or its new bytes and never half of each. The contents are forced
  /// before the move; the folder is left to [#forceFolders].
  FileWrites ATOMIC =
      new FileWrites() {
        @Override
        public void put(SitePath.Observation source, Path target) throws IOException {
          put(source, target, () -> {});
        }

        @Override
        public void put(SitePath.Observation source, Path target, MutationCheck check)
            throws IOException {
          var folder = Objects.requireNonNull(target.getParent());
          WorldFiles.createDirectories(folder);
          var temporary = WorldFiles.createTempFile(folder, TEMPORARY_PREFIX, ".tmp");
          try {
            source.read(
                input -> WorldFiles.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING));
            DurableFiles.force(temporary);
            check.verify();
            DurableFiles.rename(temporary, target);
          } catch (IOException | RuntimeException | Error failed) {
            try {
              WorldFiles.deleteIfExists(temporary);
            } catch (IOException leftover) {
              failed.addSuppressed(leftover);
            }
            throw failed;
          }
        }

        @Override
        public void delete(Path target) throws IOException {
          WorldFiles.deleteIfExists(target);
        }
      };

  /// Makes `target` hold the bytes of `source`, creating it and its folders when missing.
  ///
  /// @throws IOException if the file cannot be written
  void put(SitePath.Observation source, Path target) throws IOException;

  /// The target must still match the approved version when the staged copy is ready to replace it.
  /// The check and the move are separate filesystem operations.
  default void put(SitePath.Observation source, Path target, MutationCheck check)
      throws IOException {
    check.verify();
    put(source, target);
  }

  /// Forces the folders [#put] renamed files into, once a restore has put all of them, so each
  /// folder is flushed once however many of its files were restored. A folder that cannot be forced
  /// is logged, as [DurableFiles#forceFolder] says.
  default void forceFolders(Collection<Path> folders) {
    for (var folder : folders) DurableFiles.forceFolder(folder);
  }

  /// A world restore publishes durable progress per file, including deletions. If a folder cannot
  /// be forced the journal must remain at the last confirmed step.
  default void forceStep(Path folder) throws IOException {
    DurableFiles.forceFolderRequired(folder);
  }

  /// Gives the file or folder at `from` the name `to`, which differs only in a way the disk
  /// ignores, such as case.
  ///
  /// @throws IOException if it cannot be renamed
  default void rename(Path from, Path to) throws IOException {
    WorldFiles.move(from, to, StandardCopyOption.ATOMIC_MOVE);
  }

  /// Removes `target`; a file that is already gone is not an error, since a restore that is
  /// finished after a crash deletes again what the first try removed.
  ///
  /// @throws IOException if the file cannot be removed
  void delete(Path target) throws IOException;

  /// Removes the target only after checking its approved version.
  default void delete(Path target, MutationCheck check) throws IOException {
    check.verify();
    delete(target);
  }

  @FunctionalInterface
  interface MutationCheck {
    void verify() throws IOException;
  }
}
