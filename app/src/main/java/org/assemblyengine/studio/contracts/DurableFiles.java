package org.assemblyengine.studio.contracts;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/// Puts a temporary file in place of its target so that a power cut leaves the old bytes or the new
/// ones, never an empty or partly written file.
///
/// The caller writes the temporary file beside the target, gives it its mode, calls [#force], makes
/// any last check, then calls [#replace] or [#create]. A rename can reach the disk before the
/// renamed file's contents, so the contents are forced first. The folder is forced after the rename
/// so the new name itself survives.
public final class DurableFiles {
  /// The filesystem steps of a replacement. Production uses [#SYSTEM]; a test binds [#STEPS] to see
  /// the order they run in.
  public interface Steps {
    void forceFile(Path file) throws IOException;

    void move(Path temporary, Path target, CopyOption... options) throws IOException;

    void forceFolder(Path folder) throws IOException;
  }

  /// Windows cannot open a folder to force it. Its rename is journaled by NTFS, so a replacement
  /// there carries on without that last step.
  private static final boolean FOLDERS_FORCE =
      !System.getProperty("os.name", "").startsWith("Windows");

  /// The real filesystem. `force(true)` is a full flush on macOS, which takes some milliseconds.
  public static final Steps SYSTEM =
      new Steps() {
        @Override
        public void forceFile(Path file) throws IOException {
          // Forcing through a read channel flushes every write to the file, and works on a
          // temporary whose kept mode is read only.
          try (var channel = FileChannel.open(file, StandardOpenOption.READ)) {
            channel.force(true);
          }
        }

        @Override
        public void move(Path temporary, Path target, CopyOption... options) throws IOException {
          Files.move(temporary, target, options);
        }

        @Override
        public void forceFolder(Path folder) throws IOException {
          if (!FOLDERS_FORCE) return;
          try (var channel = FileChannel.open(folder, StandardOpenOption.READ)) {
            channel.force(true);
          }
        }
      };

  /// Bound only by tests, to observe the steps.
  public static final ScopedValue<Steps> STEPS = ScopedValue.newInstance();

  private DurableFiles() {}

  /// Forces the written contents and mode of `temporary` to disk. Call it before the last check, so
  /// the flush does not widen the gap between that check and the rename.
  ///
  /// @throws IOException if the file cannot be forced
  public static void force(Path temporary) throws IOException {
    steps().forceFile(temporary);
  }

  /// Renames a forced `temporary` over `target` atomically, then forces their folder.
  ///
  /// @throws IOException if the rename fails, leaving the target as it was, or if the folder cannot
  ///   be forced after the rename
  public static void replace(Path temporary, Path target) throws IOException {
    rename(temporary, target);
    forceFolder(target.getParent());
  }

  /// Renames a forced `temporary` over `target` atomically and leaves the folder to the caller, who
  /// must call [#forceFolder] once its renames there are done. A restore of many files uses it so
  /// each folder is flushed once.
  ///
  /// @throws IOException if the rename fails, leaving the target as it was
  public static void rename(Path temporary, Path target) throws IOException {
    steps()
        .move(
            temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
  }

  /// Forces the names in `folder` to disk, so the renames made there survive a power cut.
  ///
  /// @throws IOException if the folder cannot be forced
  public static void forceFolder(Path folder) throws IOException {
    steps().forceFolder(folder);
  }

  /// Renames a `staged` folder, whose contents and subfolders are already forced, to `target`
  /// atomically, then forces the folder that holds the new name. A target folder that is not empty
  /// is never replaced.
  ///
  /// @throws IOException if the rename fails or the holding folder cannot be forced after it
  public static void publishFolder(Path staged, Path target) throws IOException {
    var steps = steps();
    steps.move(staged, target, StandardCopyOption.ATOMIC_MOVE);
    steps.forceFolder(target.getParent());
  }

  /// Renames a forced `temporary` to a `target` that must not exist, then forces their folder.
  ///
  /// @throws java.nio.file.FileAlreadyExistsException if the target exists
  /// @throws IOException if the rename fails or the folder cannot be forced after it
  public static void create(Path temporary, Path target) throws IOException {
    var steps = steps();
    steps.move(temporary, target);
    steps.forceFolder(target.getParent());
  }

  private static Steps steps() {
    return STEPS.orElse(SYSTEM);
  }
}
