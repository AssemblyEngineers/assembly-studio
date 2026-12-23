package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.contracts.SitePath;

/// What a restore from a checkpoint would do to the site as it is now, and whether it may. It only
/// reads the site and the store: a plan names the covered files to write back and the files created
/// since to delete, and [#check] refuses a plan before any write when one of its paths could not
/// safely be changed or lies outside what the checkpoint covers.
///
/// Not locked: the store calls it only under its own lock.
final class RestoreScope {
  /// A plan, and the data files the current design names that existed, unnamed, at the checkpoint.
  /// Those are inputs an accept depends on, never files a reject deletes.
  record Scope(Restoration plan, List<String> referencedData) {}

  private final Path site;
  private final Path folder;

  /// @param folder the store folder, whose checkpoint copies [#check] verifies
  RestoreScope(Path site, Path folder) {
    this.site = site;
    this.folder = folder;
  }

  /// What restoring `checkpoint` would write and delete now.
  Restoration plan(Checkpoint checkpoint) throws IOException {
    return inspect(checkpoint).plan();
  }

  /// [#plan], with the data the current design newly names.
  Scope inspect(Checkpoint current) throws IOException {
    var write = new ArrayList<String>();
    var stored = SiteFiles.storeFiles(site, current.storePaths());
    for (var group : List.of(current.designFiles(), current.dataFiles(), current.storeFiles())) {
      for (var path : group) {
        var target = SiteFiles.inside(site, path);
        if (!SiteFiles.regularFile(site, target)
            || !SiteFiles.digest(site, Path.of(path)).equals(current.digests().get(path)))
          write.add(path);
      }
    }
    var delete = new ArrayList<String>();
    var design = SiteFiles.designFiles(site);
    for (var path : design) if (!current.contains(path)) delete.add(path);
    var data = SiteFiles.dataFiles(site);
    var known = Set.copyOf(current.knownData());
    var inputs = new ArrayList<String>();
    var named = new HashSet<>(SiteFiles.namedData(site, design, data));
    var covered = new TreeSet<>(named);
    covered.addAll(SiteFiles.kitFiles(data));
    for (var path : covered) {
      if (current.contains(path)) continue;
      if (!known.contains(path)) delete.add(path);
      // An unnamed kit that was there and is not held means the checkpoint is from before Studio
      // kept every kit: there is no copy to put back, and nothing here depends on it.
      else if (named.contains(path)) inputs.add(path);
    }
    for (var path : stored) if (!current.contains(path)) delete.add(path);
    return new Scope(directoryPlan(current, write, delete, path -> true), inputs);
  }

  /// A plan of `write` and `delete` from `from`, with the solve folders to create or remove among
  /// those `included` admits.
  Restoration directoryPlan(
      Checkpoint from, List<String> write, List<String> delete, Predicate<String> included)
      throws IOException {
    // Older manifests did not record which empty folders existed. Do not invent that information.
    if (from.solveDirectories().isEmpty()) return new Restoration(write, delete);
    var before = new TreeSet<>(from.solveDirectories().get());
    var live = new TreeSet<>(SiteFiles.solveDirectories(site));
    return new Restoration(
        write,
        delete,
        before.stream().filter(included).filter(path -> !live.contains(path)).toList(),
        live.descendingSet().stream()
            .filter(included)
            .filter(path -> !before.contains(path))
            .toList());
  }

  /// For a scoped undo or redo, only folders of the affected solves may be restored.
  static Set<String> solveParents(Iterable<String> paths) {
    var parents = new HashSet<String>();
    for (var path : paths) {
      for (var parent = Path.of(path).getParent();
          parent != null && SiteFiles.solveDirectory(parent.toString());
          parent = parent.getParent()) parents.add(parent.toString());
    }
    return parents;
  }

  /// What happened to each file of `plan` since the checkpoint, sorted by path.
  List<FileChange> changes(Restoration plan) throws IOException {
    var all = new ArrayList<FileChange>();
    for (var path : plan.written()) {
      var kind =
          SiteFiles.regularFile(site, site.resolve(path))
              ? FileChange.Kind.CHANGED
              : FileChange.Kind.DELETED;
      all.add(new FileChange(path, kind, SiteFiles.dataLike(path)));
    }
    for (var path : plan.deleted())
      all.add(new FileChange(path, FileChange.Kind.ADDED, SiteFiles.dataLike(path)));
    all.sort(Comparator.comparing(FileChange::path));
    return all;
  }

  /// Checks every path of `plan` before any is changed, so a bad one stops a restore, or the
  /// finishing of one, before it has written anything.
  void check(Checkpoint from, Restoration plan) throws IOException {
    var removed = new HashSet<>(plan.deleted());
    removed.addAll(plan.removeFolders());
    for (var dir : plan.createFolders()) checkFolderCreation(from, dir);
    for (var dir : plan.removeFolders()) checkFolderRemoval(from, dir, removed);
    for (var path : plan.written()) checkWrite(from, path);
    for (var path : plan.deleted()) checkDelete(from, path);
  }

  private void checkFolderCreation(Checkpoint from, String dir) throws IOException {
    if (!SiteFiles.solveDirectory(dir) || !from.solveDirectories().orElse(List.of()).contains(dir))
      throw new IOException("Not a checkpoint folder: " + dir);
    SitePath.requireWritable(site, Path.of(dir));
    SiteFiles.directoryExists(site, dir);
  }

  private void checkFolderRemoval(Checkpoint from, String dir, Set<String> removed)
      throws IOException {
    if (!SiteFiles.solveDirectory(dir)
        || from.solveDirectories().isEmpty()
        || from.solveDirectories().get().contains(dir))
      throw new IOException("Cannot remove this checkpoint folder: " + dir);
    if (!SiteFiles.directoryExists(site, dir)) return;
    try (var children = Files.newDirectoryStream(site.resolve(dir))) {
      for (var child : children)
        if (!removed.contains(site.relativize(child).toString()))
          throw new IOException(
              "The folder contains another file or folder: " + dir + ". Nothing was restored.");
    }
  }

  private void checkWrite(Checkpoint from, String path) throws IOException {
    if (!from.contains(path))
      throw new IOException("The restore names a file the checkpoint lacks: " + path);
    SitePath.requireWritable(site, Path.of(path));
    SiteFiles.regularFile(site, SiteFiles.inside(site, path));
    var copy = from.stored(path);
    if (!SiteFiles.digest(folder, folder.relativize(copy)).equals(from.digests().get(path)))
      throw new IOException("The checkpoint copy has changed: " + path);
  }

  private void checkDelete(Checkpoint from, String path) throws IOException {
    var target = SiteFiles.inside(site, path);
    // Replaying an interrupted restore may no longer see the design that named new data.
    boolean covered =
        SiteFiles.designPath(path)
            || (SiteFiles.namedDataPath(path) && !from.knownData().contains(path))
            || SiteFiles.coveringStore(from.storePaths(), path) != null;
    if (!covered || from.contains(path))
      throw new IOException("The restore cannot delete a file outside its changes: " + path);
    SitePath.requireWritable(site, Path.of(path));
    SiteFiles.regularFile(site, target);
  }
}
