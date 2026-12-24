package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.studio.contracts.DurableFiles;

/// Copies of the kits a review gave up holding, in a folder of the site that holds no design and no
/// data. The Engine reads designs as `site.ae` and the `.ae` files outside dot folders and the root
/// `data` folder, and data only below `data`, so a `.aekit` file under [#FOLDER] is neither, and no
/// checkpoint covers it. The folder is a visible one, so that the builder finds the copies, unlike
/// `.ae`, which belongs to Studio and the Engine.
///
/// @param folder where the copies are, relative to the site and joined with `/`; empty when there
///   was nothing to copy
/// @param kits the paths of the kits copied, each once
public record SavedKits(String folder, List<String> kits) {
  static final String FOLDER = "saved-kits";

  /// The folder, inside one set of copies, of the versions an undone Keep had kept.
  static final String KEPT_CHANGES = "kept-changes";

  /// The version of `path` that `from` holds, to copy below `under`, which may be empty.
  record Copy(Checkpoint from, String path, String under) {}

  public SavedKits {
    kits = List.copyOf(kits);
  }

  /// Writes each copy into a new folder named `name`, or `name` with a number when that is taken.
  /// Nothing is written over or removed. Copies made before a failure stay.
  ///
  /// @throws IOException if a copy cannot be written, naming it and why
  static SavedKits write(Path site, String name, List<Copy> copies) throws IOException {
    if (copies.isEmpty()) return new SavedKits("", List.of());
    var first = copies.getFirst().path();
    Path folder;
    try {
      folder = newFolder(site, name);
    } catch (IOException failure) {
      throw unsaved(first, FOLDER, failure);
    }
    var said = SiteFiles.relative(site, folder);
    var kits = new ArrayList<String>();
    for (var copy : copies) {
      try {
        copy(site, copy, folder.resolve(copy.under()).resolve(copy.path()));
      } catch (IOException failure) {
        throw unsaved(copy.path(), said, failure);
      }
      if (!kits.contains(copy.path())) kits.add(copy.path());
    }
    return new SavedKits(said, kits);
  }

  private static IOException unsaved(String path, String folder, IOException failure) {
    return new IOException(
        "Studio couldn’t save a copy of "
            + path
            + " in "
            + folder
            + ": "
            + LeftAlone.writeFailure(failure)
            + ".",
        failure);
  }

  /// A folder nothing was in before, so that no copy can land on another file or follow a link.
  private static Path newFolder(Path site, String name) throws IOException {
    var top = site.resolve(FOLDER);
    for (int i = 2; taken(top); i++) top = site.resolve(FOLDER + "-" + i);
    Files.createDirectories(top);
    var folder = top.resolve(name);
    for (int i = 2; ; i++) {
      try {
        return Files.createDirectory(folder);
      } catch (FileAlreadyExistsException used) {
        folder = top.resolve(name + "-" + i);
      }
    }
  }

  /// Whether something other than a folder stands at `path`.
  private static boolean taken(Path path) {
    return Files.exists(path, LinkOption.NOFOLLOW_LINKS)
        && !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS);
  }

  private static void copy(Path site, Copy copy, Path target) throws IOException {
    Files.createDirectories(target.getParent());
    var temporary = Files.createTempFile(target.getParent(), FileWrites.TEMPORARY_PREFIX, ".tmp");
    try {
      Files.copy(copy.from().stored(copy.path()), temporary, StandardCopyOption.REPLACE_EXISTING);
      try (var in = Files.newInputStream(temporary)) {
        if (!SiteFiles.digest(in).equals(copy.from().digests().get(copy.path())))
          throw new IOException("The checkpoint copy has changed.");
      }
      DurableFiles.force(temporary);
      DurableFiles.create(temporary, target);
    } finally {
      Files.deleteIfExists(temporary);
    }
    // The folders were just made, so their own names have to reach the disk too.
    for (var above = target.getParent(); !above.equals(site); above = above.getParent())
      DurableFiles.forceFolder(above.getParent());
  }
}
