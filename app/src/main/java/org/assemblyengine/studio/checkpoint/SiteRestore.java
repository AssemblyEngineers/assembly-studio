package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.assemblyengine.studio.artifacts.SiteWriteLock;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.contracts.WorldFiles;
import org.assemblyengine.studio.contracts.WorldFolder;
import org.jspecify.annotations.Nullable;

/// The only code in the store that changes the site's files, through its [FileWrites]. Each write
/// or delete is checked against the version it was approved for at the moment it happens, so an
/// outside save made after the check that planned the restore stops it as a [RestoreConflict]
/// instead of being overwritten. Any other failure after a change is a [RestoreInterrupted].
///
/// Each step rechecks the layout under the shared writer lock.
///
/// Not locked: the store calls it only under its own lock, after the plan has been checked and the
/// restore recorded.
final class SiteRestore {
  private final Path site;
  private final Path folder;
  private final FileWrites writes;
  private final @Nullable WorldCheckpoint world;
  private final SiteWriteLock layout;

  /// @param folder the store folder, whose checkpoint copies supply the restored bytes
  SiteRestore(Path site, Path folder, FileWrites writes, @Nullable WorldCheckpoint world) {
    this.site = site;
    this.folder = folder;
    this.writes = writes;
    this.world = world;
    layout = new SiteWriteLock(site, world == null ? null : world.world());
  }

  /// Applies `plan` from checkpoint `from`: creates folders, writes, deletes, then removes folders,
  /// in that order, and forces the written folders before returning. On a disk that ignores case,
  /// what stands under another spelling of a written path is removed first and the folders above it
  /// are renamed, so the file comes back under its own name.
  ///
  /// On retry, a matching target permits a no-op. Only a mutation that returns successfully
  /// supplies new confirmation evidence for the journal.
  ///
  /// @param approved the version each file path was approved against, or
  ///   [CheckpointStore#MISSING_FILE]
  /// @param backup the saved copy a conflict or interruption reports, or 0
  /// @param resumed whether this finishes an earlier attempt, so targets already restored are kept
  /// @return the steps this call carried out
  /// @throws RestoreConflict if a target changed from its approved version
  /// @throws RestoreInterrupted if another failure came after at least one change
  Restoration apply(
      Checkpoint from, Restoration plan, Map<String, String> approved, long backup, boolean resumed)
      throws IOException {
    return apply(from, plan, approved, backup, resumed, step -> {});
  }

  @FunctionalInterface
  interface Progress {
    void completed(Restoration step) throws IOException;
  }

  Restoration apply(
      Checkpoint from,
      Restoration plan,
      Map<String, String> approved,
      long backup,
      boolean resumed,
      Progress progress)
      throws IOException {
    unconverted();
    var written = new ArrayList<String>();
    var deleted = new ArrayList<String>();
    var created = new ArrayList<String>();
    var removed = new ArrayList<String>();
    var folders = new LinkedHashSet<Path>();
    try {
      for (var path : plan.createFolders()) {
        unconverted();
        checkFolderTarget(path);
        WorldFiles.createDirectories(site.resolve(path));
        respellFolders(path + "/", folders);
        created.add(path);
      }
      var inTheWay = inTheWay(plan);
      for (var path : inTheWay) {
        if (delete(from, path, approved.get(path), resumed)) deleted.add(path);
        confirm(path, new Restoration(List.of(), List.of(path)), progress);
      }
      for (var path : plan.written()) {
        if (put(from, path, approved.get(path), resumed, folders)) written.add(path);
        folders.add(site.resolve(path).getParent());
        confirm(path, new Restoration(List.of(path), List.of()), progress);
      }
      for (var path : plan.deleted()) {
        if (inTheWay.contains(path)) continue;
        if (delete(from, path, approved.get(path), resumed)) deleted.add(path);
        confirm(path, new Restoration(List.of(), List.of(path)), progress);
      }
      removeFolders(plan, removed);
      // Before the journal that records this restore is cleared, so the restore is redone after
      // a power cut that lost a rename.
      if (world == null) writes.forceFolders(folders);
    } catch (IOException failure) {
      var completed = new Restoration(written, deleted, created, removed);
      if (failure instanceof TargetChanged conflict)
        throw new RestoreConflict(conflict.path(), from, completed, backup, conflict);
      if (completed.empty()) throw failure;
      throw new RestoreInterrupted(from, completed, backup, failure);
    }
    layout.checkLayout();
    // A world may have private files with the same prefix beside a target. Only the writer
    // knows which temporary it created, and it cleans up that exact path on failure.
    if (world == null) removeTemporaries(from, folders);
    return new Restoration(written, deleted, created, removed);
  }

  private void removeFolders(Restoration plan, List<String> removed) throws IOException {
    for (var path : plan.removeFolders()) {
      layout.checkLayout();
      if (checkFolderTarget(path)) removeFolder(path);
      removed.add(path);
      if (world != null) forceParents(path);
    }
  }

  private void confirm(String path, Restoration step, Progress progress) throws IOException {
    if (world == null) return;
    forceParents(path);
    world.checkBoundary(path);
    progress.completed(step);
  }

  // A restored file can require new directories. Force the child before the name of its parent.
  private void forceParents(String path) throws IOException {
    for (var dir = site.resolve(path).getParent();
        dir != null && dir.startsWith(site);
        dir = dir.getParent())
      if (!WorldFiles.notExists(dir, LinkOption.NOFOLLOW_LINKS)) writes.forceStep(dir);
  }

  /// The deletions that must come before the writes: what stands at or under a written path or
  /// another spelling of it, and a file where one of its folders belongs.
  private Set<String> inTheWay(Restoration plan) throws IOException {
    var others = new LinkedHashSet<>(plan.written());
    for (var path : plan.written()) otherSpelling(path).ifPresent(others::add);
    var found = new LinkedHashSet<String>();
    for (var path : plan.deleted())
      if (others.stream()
          .anyMatch(other ->
              path.equals(other) || path.startsWith(other + "/") || other.startsWith(path + "/")))
        found.add(path);
    return found;
  }

  /// The first part of `path` that is there under another spelling, as it is spelled now.
  private Optional<String> otherSpelling(String path) throws IOException {
    var names = path.split("/");
    var at = new StringBuilder();
    // A component store's folder, and what is above it, is used as it is spelled.
    int first = path.startsWith(".ae/") ? 2 : 0;
    for (int i = 0; i < names.length; i++) {
      at.append(at.isEmpty() ? "" : "/").append(names[i]);
      if (i < first) continue;
      try {
        SitePath.requireWritable(site, Path.of(at.toString()));
        var found = SiteFiles.spelling(site, at.toString());
        if (found.isEmpty()) return found;
        var here = SiteFiles.below(at.toString());
        var there = SiteFiles.below(found.get());
        if (!there.equals(here))
          return Optional.of(at.substring(0, at.length() - here.length()) + there);
      } catch (IOException unwritable) {
        // Writing the file is refused for the same reason, and says it.
        return Optional.empty();
      }
    }
    return Optional.empty();
  }

  private void respellFolders(String path, Set<Path> folders) throws IOException {
    for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', slash + 1)) {
      var wanted = path.substring(0, slash);
      var found = otherSpelling(wanted);
      if (found.isEmpty()) continue;
      var target = site.resolve(wanted);
      unconverted();
      writes.rename(site.resolve(found.get()), target);
      folders.add(target.getParent());
    }
  }

  private void unconverted() throws IOException {
    layout.checkLayout();
  }

  /// [#requireApproved] at the moment of a write or delete, with the folder's form asked again.
  private void requireUnconverted(String path, @Nullable String approved) throws IOException {
    unconverted();
    if (world != null) world.checkBoundary(path);
    requireApproved(path, approved);
  }

  /// Checks that the file at `path` is still the `approved` version and can be written.
  ///
  /// @throws TargetChanged if it is not
  /// @throws IOException if a folder above it was swapped, which says nothing about the file. The
  ///   restore then stays unfinished, to be finished once the folder is back, and is not recorded
  ///   as a conflict.
  void requireApproved(String path, @Nullable String approved) throws IOException {
    try {
      SitePath.requireWritable(site, Path.of(path));
      if (standing(path).equals(approved)) return;
    } catch (WorldFolder.Swapped swapped) {
      throw swapped;
    } catch (IOException changed) {
      throw new TargetChanged(path, changed);
    }
    throw new TargetChanged(path, null);
  }

  /// The version of the site file at `path` now: its digest, or [CheckpointStore#MISSING_FILE]. A
  /// file under another spelling is another file.
  String present(String path) throws IOException {
    var file = SiteFiles.inside(site, path);
    return SiteFiles.regularFile(site, file) && SiteFiles.spelled(site, path)
        ? SiteFiles.digest(site, Path.of(path))
        : CheckpointStore.MISSING_FILE;
  }

  /// [#present] of a file about to be written, where a folder at its path or a file in place of one
  /// of its folders means there is none yet.
  String standing(String path) throws IOException {
    return SiteFiles.displaced(site, path) ? CheckpointStore.MISSING_FILE : present(path);
  }

  private boolean put(
      Checkpoint from, String path, @Nullable String approved, boolean resumed, Set<Path> folders)
      throws IOException {
    unconverted();
    if (resumed
        && from.digests().getOrDefault(path, CheckpointStore.MISSING_FILE).equals(approved)) {
      requireApproved(path, approved);
      return false;
    }
    // Staging also uses the target's parent. Check its path before creating anything there.
    try {
      SitePath.requireWritable(site, Path.of(path));
      removeEmptyFolder(site.resolve(path));
      SiteFiles.regularFile(site, site.resolve(path));
    } catch (WorldFolder.Swapped swapped) {
      throw swapped;
    } catch (IOException changed) {
      throw new TargetChanged(path, changed);
    }
    var copy = from.stored(path);
    respellFolders(path, folders);
    var other = otherSpelling(path);
    if (other.isPresent()) {
      // It appeared after the approval. It is replaced only when nothing in it would be lost.
      if (!SiteFiles.digest(site, Path.of(other.get())).equals(from.digests().get(path)))
        throw new TargetChanged(other.get(), null);
      unconverted();
      writes.rename(site.resolve(other.get()), site.resolve(path));
      return true;
    }
    // A folder put back under its first name can bring the file along, already as wanted.
    var wanted = from.digests().get(path);
    if (!Objects.equals(approved, wanted) && present(path).equals(wanted)) return true;
    writes.put(
        SiteFiles.required(folder, folder.relativize(copy)),
        site.resolve(path),
        () -> requireUnconverted(path, approved));
    return true;
  }

  /// Takes away a folder where a file is to be written, when it holds no file. A crash between the
  /// removal of the last file in a folder and of the folder leaves one. A folder with anything else
  /// in it stays, and the write is refused.
  private static void removeEmptyFolder(Path at) throws IOException {
    if (!WorldFiles.isDirectory(at, LinkOption.NOFOLLOW_LINKS)) return;
    try (var children = WorldFiles.newDirectoryStream(at)) {
      for (var child : children) removeEmptyFolder(child);
    }
    try {
      WorldFiles.delete(at);
    } catch (DirectoryNotEmptyException full) {
      // What it holds is left, and the caller sees a folder still standing.
    }
  }

  private boolean delete(Checkpoint from, String path, @Nullable String approved, boolean resumed)
      throws IOException {
    unconverted();
    var target = site.resolve(path);
    boolean mutate = !resumed || !CheckpointStore.MISSING_FILE.equals(approved);
    // With nothing approved there is nothing to remove, and the name may now find another file.
    if (CheckpointStore.MISSING_FILE.equals(approved)) requireApproved(path, approved);
    else writes.delete(target, () -> requireUnconverted(path, approved));
    var store = SiteFiles.coveringStore(from.storePaths(), path);
    var parent = Objects.requireNonNull(target.getParent());
    // World solve folders are explicitly accounted for by the restore plan. In particular
    // deleting a newly created table must never prune the world's metadata directory.
    if (store != null
        || world == null && !SiteFiles.solveDirectory(SiteFiles.relative(site, parent)))
      prune(parent, site.resolve(store == null ? "data" : store));
    return mutate;
  }

  private boolean checkFolderTarget(String path) throws IOException {
    try {
      SitePath.requireWritable(site, Path.of(path));
      return SiteFiles.directoryExists(site, path);
    } catch (WorldFolder.Swapped swapped) {
      throw swapped;
    } catch (IOException changed) {
      throw new TargetChanged(path, changed);
    }
  }

  private void removeFolder(String path) throws IOException {
    try {
      WorldFiles.deleteIfExists(site.resolve(path));
    } catch (DirectoryNotEmptyException changed) {
      throw new TargetChanged(path, changed);
    }
  }

  /// Removes folders left empty, without removing the site, `data`, or a declared store root.
  private void prune(Path from, Path boundary) {
    // Both ends are inside the site, so the walk reaches one of them before it runs out of names.
    for (var at = from;
        !at.equals(site) && !at.equals(boundary);
        at = Objects.requireNonNull(at.getParent())) {
      try {
        if (SiteFiles.directoryExists(site, SiteFiles.relative(site, at))) WorldFiles.delete(at);
      } catch (NoSuchFileException gone) {
        // Already removed, so the next one up may be empty too.
      } catch (DirectoryNotEmptyException full) {
        return;
      } catch (IOException unremovable) {
        // A leftover empty folder is harmless; the restore is done without it.
        return;
      }
    }
  }

  /// A crash can leave the temporary file of an atomic write beside its target.
  private void removeTemporaries(Checkpoint from, Set<Path> folders) {
    for (var directory : folders) {
      try (Stream<Path> children = WorldFiles.list(directory)) {
        for (var child : children.toList()) {
          var name = child.getFileName().toString();
          if (name.startsWith(FileWrites.TEMPORARY_PREFIX)
              && name.endsWith(".tmp")
              && !from.contains(SiteFiles.relative(site, child))) WorldFiles.deleteIfExists(child);
        }
      } catch (IOException unreadable) {
        // The folder is gone or unreadable, and so holds nothing to clean.
      }
    }
  }
}
