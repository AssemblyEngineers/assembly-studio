package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.studio.artifacts.SiteWriteLock;
import org.assemblyengine.studio.contracts.DurableFiles;
import org.assemblyengine.studio.contracts.WorldFiles;
import org.jspecify.annotations.Nullable;

/// Copies of the kits a review gave up holding, in a folder of the site that holds no design and no
/// data. The Engine reads designs as `site.ae` and the `.ae` files outside dot folders and the root
/// `data` folder, and data only below `data`, so a `.aekit` file under [#FOLDER] is neither, and no
/// checkpoint covers it. The folder is a visible one, so that the builder finds the copies, unlike
/// `.ae`, which belongs to Studio and the Engine.
///
/// @param folder where the copies are, relative to the site and joined with `/`; empty when there
///   was nothing to copy
/// @param kits the paths of the kits copied, each once
/// @param unread the paths of the kits of which the checkpoint's own copy is damaged or gone, so
///   that no copy of it was made
public record SavedKits(String folder, List<String> kits, List<String> unread) {
  static final String FOLDER = "saved-kits";

  /// The folder, inside one set of copies, of the versions an undone Keep had kept.
  static final String KEPT_CHANGES = "kept-changes";

  /// The version of `path` that `from` holds, to copy below `under`, which may be empty.
  record Copy(Checkpoint from, String path, String under) {}

  public SavedKits {
    kits = List.copyOf(kits);
    unread = List.copyOf(unread);
  }

  /// Writes each copy that can be read into a new folder named `name`, or `name` with a number when
  /// that is taken. Nothing is written over. A copy that cannot be read is left out, since no later
  /// try could read it.
  ///
  /// @throws IOException if a copy cannot be written, naming it and why; what was made is removed
  static Press write(Path site, String name, List<Copy> copies) throws IOException {
    var layout = new SiteWriteLock(site, null).holdingFolder();
    return layout.restoring(() -> write(site, name, copies, layout));
  }

  static Press write(Path site, String name, List<Copy> copies, SiteWriteLock layout)
      throws IOException {
    layout.checkLayout();
    var readable = new ArrayList<Copy>();
    var unread = new LinkedHashSet<String>();
    for (var copy : copies)
      if (copy.from().readable(copy.path())) readable.add(copy);
      else unread.add(copy.path());
    var press = new Press(site);
    var kits = new LinkedHashSet<String>();
    String said = "";
    if (!readable.isEmpty()) {
      var path = readable.getFirst().path();
      var target = site.resolve(FOLDER);
      said = FOLDER;
      try {
        var folder = press.newFolder(name);
        said = SiteFiles.relative(site, folder);
        for (var copy : readable) {
          path = copy.path();
          target = folder.resolve(copy.under()).resolve(path);
          press.copy(copy, target);
          kits.add(path);
        }
      } catch (IOException failure) {
        press.discard(failure);
        throw unsaved(path, said, target, failure);
      }
    }
    press.saved = new SavedKits(said, List.copyOf(kits), List.copyOf(unread));
    return press;
  }

  private static IOException unsaved(String path, String folder, Path target, IOException failure) {
    var tooLong =
        failure instanceof FileSystemException file
            && String.valueOf(file.getReason()).contains("name too long");
    return new IOException(
        tooLong
            ? "Studio couldn’t save a copy of "
                + path
                + ", because the path of the copy is too long for this disk: "
                + target
                + "."
            : "Studio couldn’t save a copy of "
                + path
                + " in "
                + folder
                + ": "
                + LeftAlone.writeFailure(failure)
                + ".",
        failure);
  }

  /// One run of the copies, with what it made, so that a run that fails takes back that and no
  /// more.
  static final class Press {
    private final Path site;
    // In the order they were made, so that removing them from the end empties each folder first.
    private final List<Path> made = new ArrayList<>();
    private @Nullable SavedKits saved;

    private Press(Path site) {
      this.site = site;
    }

    SavedKits saved() {
      // write() sets it before it hands the press out.
      return Objects.requireNonNull(saved);
    }

    /// Removes the files and folders this run made. A folder something else has written into since
    /// stays with it.
    void discard(Throwable failure) {
      for (var path : made.reversed()) {
        try {
          WorldFiles.deleteIfExists(path);
        } catch (DirectoryNotEmptyException used) {
          // Not this run's to empty.
        } catch (IOException leftover) {
          failure.addSuppressed(leftover);
        }
      }
      made.clear();
    }

    /// A folder nothing was in before, so that no copy can land on another file or follow a link.
    private Path newFolder(String name) throws IOException {
      var top = site.resolve(FOLDER);
      for (int i = 2; taken(top); i++) top = site.resolve(FOLDER + "-" + i);
      folders(top);
      var folder = top.resolve(name);
      for (int i = 2; ; i++) {
        try {
          made.add(WorldFiles.createDirectory(folder));
          return folder;
        } catch (FileAlreadyExistsException used) {
          folder = top.resolve(name + "-" + i);
        }
      }
    }

    /// Whether something stands at `path` that cannot hold a new folder.
    private static boolean taken(Path path) {
      if (!WorldFiles.exists(path, LinkOption.NOFOLLOW_LINKS)) return false;
      return !WorldFiles.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
          || !WorldFiles.isWritable(path)
          || !WorldFiles.isExecutable(path);
    }

    /// Creates `folder` and each folder above it that is missing.
    private void folders(Path folder) throws IOException {
      if (WorldFiles.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) return;
      folders(Objects.requireNonNull(folder.getParent()));
      made.add(WorldFiles.createDirectory(folder));
    }

    /// A folder that is held open reaches places no path can, so a copy that nobody could open by
    /// its path is refused here. The look is by path and nothing is done with what it finds.
    private static void requireNameable(Path target) throws IOException {
      try {
        Files.readAttributes(target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      } catch (NoSuchFileException free) {
        // The disk takes the name.
      }
    }

    private void copy(Copy copy, Path target) throws IOException {
      requireNameable(target);
      var parent = Objects.requireNonNull(target.getParent());
      folders(parent);
      var temporary = WorldFiles.createTempFile(parent, FileWrites.TEMPORARY_PREFIX, ".tmp");
      try {
        WorldFiles.copy(
            copy.from().stored(copy.path()), temporary, StandardCopyOption.REPLACE_EXISTING);
        try (var in = WorldFiles.newInputStream(temporary)) {
          if (!SiteFiles.digest(in).equals(copy.from().digests().get(copy.path())))
            throw new IOException("The checkpoint copy has changed.");
        }
        DurableFiles.force(temporary);
        try {
          DurableFiles.create(temporary, target);
        } finally {
          // The rename happened if the temporary is gone, even when something after it failed.
          if (WorldFiles.notExists(temporary)) made.add(target);
        }
      } finally {
        WorldFiles.deleteIfExists(temporary);
      }
      // The folders were just made, so their own names have to reach the disk too.
      for (var above = parent;
          !above.equals(site);
          above = Objects.requireNonNull(above.getParent()))
        DurableFiles.forceFolder(Objects.requireNonNull(above.getParent()));
    }
  }
}
