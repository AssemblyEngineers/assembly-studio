package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.contracts.WorldFiles;
import org.jspecify.annotations.Nullable;

/// What a restore from a checkpoint would do to the site as it is now, and whether it may. It only
/// reads the site and the store: a plan names the covered files to write back and the files created
/// since to delete, and [#check] refuses a plan before any write when one of its paths could not
/// safely be changed or lies outside what the checkpoint covers.
///
/// A plan never deletes a kit whose content the checkpoint cannot account for, and a kit that
/// cannot be read or written is left out of the plan and named, so the others are still restored.
///
/// Not locked: the store calls it only under its own lock.
final class RestoreScope {
  /// A plan, the data files the current design names that existed, unheld, at the checkpoint, and
  /// the kits the plan leaves as they are. The data files are inputs an accept depends on, never
  /// files a reject deletes.
  record Scope(Restoration plan, List<String> referencedData, List<LeftAlone> leftAlone) {}

  private static final class Draft {
    private final List<String> write = new ArrayList<>();
    private final Set<String> delete = new LinkedHashSet<>();
    private final List<String> inputs = new ArrayList<>();
    private final Map<String, String> left = new TreeMap<>();
    // Files that are one of those to write under another name.
    private final Set<String> aliases = new TreeSet<>();

    /// Whether this file is named already, under this spelling or one that differs in case.
    private boolean listed(String path) {
      return left.keySet().stream().anyMatch(path::equalsIgnoreCase);
    }
  }

  private final Path site;
  private final Path folder;
  private final @Nullable WorldCheckpoint world;

  /// @param folder the store folder, whose checkpoint copies [#check] verifies
  RestoreScope(Path site, Path folder, @Nullable WorldCheckpoint world) {
    this.site = site;
    this.folder = folder;
    this.world = world;
  }

  /// What restoring `checkpoint` would write and delete now.
  Restoration plan(Checkpoint checkpoint) throws IOException {
    return inspect(checkpoint).plan();
  }

  /// [#plan], with the data the current design newly names and what it leaves alone.
  Scope inspect(Checkpoint current) throws IOException {
    var draft = new Draft();
    if (world != null) return inspectWorld(current, world, draft);
    var stored = SiteFiles.storeFiles(site, current.storePaths());
    findWrites(current, draft);
    var design = SiteFiles.designFiles(site);
    for (var path : design) if (!current.contains(path)) draft.delete.add(path);
    findDataDeletes(current, design, draft);
    // A file is removed before it comes back under its own name, and not left alone.
    for (var alias : draft.aliases) {
      if (current.contains(alias)) continue;
      draft.left.remove(alias);
      draft.delete.add(alias);
    }
    for (var path : stored) if (!current.contains(path)) draft.delete.add(path);
    // What stands in the way of a held kit may all be files this restore removes.
    for (var path : List.copyOf(draft.left.keySet()))
      if (current.contains(path) && free(path, draft.delete)) {
        draft.left.remove(path);
        draft.write.add(path);
      }
    var plan = directoryPlan(current, draft.write, List.copyOf(draft.delete), path -> true);
    var left =
        draft.left.entrySet().stream()
            .map(entry -> new LeftAlone(entry.getKey(), entry.getValue()))
            .toList();
    return new Scope(plan, draft.inputs, left);
  }

  private Scope inspectWorld(Checkpoint current, WorldCheckpoint world, Draft draft)
      throws IOException {
    for (var store : current.storePaths()) world.checkStore(store);
    findWrites(current, draft);
    for (var path : world.designs()) if (!current.contains(path)) draft.delete.add(path);
    for (var path : world.files()) if (!current.contains(path)) draft.delete.add(path);
    for (var path : SiteFiles.storeFiles(site, current.storePaths()))
      if (!current.contains(path)) draft.delete.add(path);
    if (!draft.left.isEmpty()) throw new IOException("Cannot restore " + draft.left.keySet());
    return new Scope(
        directoryPlan(current, draft.write, List.copyOf(draft.delete), path -> true),
        List.of(),
        List.of());
  }

  private void findWrites(Checkpoint current, Draft draft) throws IOException {
    for (var group : List.of(current.designFiles(), current.dataFiles(), current.storeFiles()))
      for (var path : group) findWrite(current, path, draft);
  }

  private void findWrite(Checkpoint current, String path, Draft draft) throws IOException {
    var target = SiteFiles.inside(site, path);
    if (world == null ? SiteFiles.kitPath(path) : world.kit(path)) {
      var why = SiteFiles.blocked(site, path);
      if (why != null && world == null) {
        draft.left.put(path, why);
        return;
      }
    }
    if (!SiteFiles.regularFile(site, target)) draft.write.add(path);
    else if (!SiteFiles.spelled(site, path)) {
      draft.write.add(path);
      SiteFiles.spelling(site, path)
          .filter(found -> found.startsWith("data/"))
          .ifPresent(draft.aliases::add);
    } else if (!SiteFiles.digest(site, Path.of(path)).equals(current.digests().get(path)))
      draft.write.add(path);
  }

  private void findDataDeletes(Checkpoint current, List<String> design, Draft draft)
      throws IOException {
    var data = SiteFiles.data(site);
    var named = Set.copyOf(SiteFiles.namedData(site, design, data.files()));
    var unheld = SiteFiles.unheldKits(site, data, named);
    var covered = new TreeSet<>(named);
    for (var path : data.files()) if (SiteFiles.kitPath(path)) covered.add(path);
    covered.removeAll(unheld.keySet());
    covered.removeIf(current::contains);
    // Kits that were there, are not held and are gone. A kit that is new may be one of them.
    var missing =
        current.knownData().stream()
            .filter(SiteFiles::kitPath)
            .filter(path -> !current.contains(path) && !data.has(path))
            .toList();
    var known = Set.copyOf(current.knownData());
    for (var path : covered) {
      boolean isNamed = named.contains(path);
      if (known.contains(path)) {
        if (isNamed) draft.inputs.add(path);
        if (SiteFiles.kitPath(path)) draft.left.put(path, LeftAlone.NOT_COVERED);
      } else {
        var why = whyKept(current, path, isNamed, !missing.isEmpty());
        if (why == null) draft.delete.add(path);
        else draft.left.put(path, why);
      }
    }
    unheld.forEach((path, why) -> {
      if (!current.contains(path) && !draft.listed(path)) draft.left.put(path, why);
    });
    for (var path : missing) {
      var why = SiteFiles.blocked(site, path);
      if (why == null) draft.left.put(path, LeftAlone.GONE);
      else if (!draft.listed(path)) draft.left.put(path, why);
    }
  }

  /// Whether a file can be written at `path` once `removed` are deleted: nothing stands there, or
  /// what stands there goes with them. A folder without a file in it holds nothing, so a folder at
  /// the path is in the way only for a file under it that stays, and a file where a folder belongs
  /// only while it stays.
  boolean free(String path, Set<String> removed) throws IOException {
    var at = site;
    var names = path.split("/");
    for (int i = 0; i < names.length; i++) {
      at = at.resolve(names[i]);
      BasicFileAttributes entry;
      try {
        entry = WorldFiles.readAttributes(at, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      } catch (NoSuchFileException gone) {
        return true;
      } catch (AccessDeniedException denied) {
        return false;
      }
      boolean last = i == names.length - 1;
      if (last) return entry.isDirectory() && emptied(WorldFiles.toRealPath(at), entries(removed));
      if (!entry.isDirectory())
        return entry.isRegularFile() && entries(removed).contains(WorldFiles.toRealPath(at));
    }
    return false;
  }

  /// The entries at `paths` as the disk spells them. A disk that ignores case or Unicode form finds
  /// an entry under a path that names it otherwise, so the text of two paths does not say whether
  /// they are one entry.
  private Set<Path> entries(Set<String> paths) {
    var found = new HashSet<Path>();
    for (var path : paths) {
      try {
        found.add(WorldFiles.toRealPath(site.resolve(path)));
      } catch (IOException gone) {
        // Nothing stands there to remove.
      }
    }
    return found;
  }

  /// Whether nothing stays in `folder` once `removed` are deleted: every file in it, at any depth,
  /// is among them.
  private static boolean emptied(Path folder, Set<Path> removed) throws IOException {
    try (var children = WorldFiles.newDirectoryStream(folder)) {
      for (var child : children) {
        boolean goes =
            WorldFiles.isDirectory(child, LinkOption.NOFOLLOW_LINKS)
                ? emptied(child, removed)
                : removed.contains(child);
        if (!goes) return false;
      }
    }
    return true;
  }

  /// Why a file made since `current` was taken is not deleted, or null when it is.
  private static @Nullable String whyKept(
      Checkpoint current, String path, boolean named, boolean kitsMissing) {
    if (current.behindLink(path)) return LeftAlone.WAS_LINKED;
    if (!SiteFiles.kitPath(path)) return null;
    if (kitsMissing) return LeftAlone.MAY_BE_MOVED;
    // An earlier checkpoint knew a kit no design names by nothing but its name.
    return current.everyKit() || named ? null : LeftAlone.NOT_COVERED;
  }

  /// The changed kits of `plan` that no design names, now or at the checkpoint, so that they change
  /// nothing the engine places.
  Set<String> unnamedKits(Checkpoint from, Restoration plan) throws IOException {
    var kits = new HashSet<String>();
    for (var path : plan.filePaths())
      if (world == null ? SiteFiles.kitPath(path) : world.kit(path)) kits.add(path);
    if (kits.isEmpty()) return kits;
    if (world != null) {
      var assembly = world.world().assembly();
      var live = site.resolve(assembly);
      var saved = from.directory().resolve("files").resolve(assembly);
      for (var root : List.of(live, saved)) {
        var designs =
            SiteFiles.designFiles(root).stream()
                .filter(path -> !path.equals("assembly.ae"))
                .toList();
        SiteFiles.namedData(root, designs, SiteFiles.dataFiles(root))
            .forEach(path -> kits.remove(assembly + "/" + path));
      }
      return kits;
    }
    var design = SiteFiles.designFiles(site);
    SiteFiles.namedData(site, design, SiteFiles.dataFiles(site)).forEach(kits::remove);
    var files = from.directory().resolve("files");
    SiteFiles.namedData(files, from.designFiles(), from.dataFiles()).forEach(kits::remove);
    return kits;
  }

  /// A plan of `write` and `delete` from `from`, with the solve folders to create or remove among
  /// those `included` admits.
  Restoration directoryPlan(
      Checkpoint from, List<String> write, List<String> delete, Predicate<String> included)
      throws IOException {
    // Older manifests did not record which empty folders existed. Do not invent that information.
    if (from.solveDirectories().isEmpty()) return new Restoration(write, delete);
    var before = new TreeSet<>(from.solveDirectories().get());
    var live =
        new TreeSet<>(world == null ? SiteFiles.solveDirectories(site) : world.directories());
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
  Set<String> solveParents(Iterable<String> paths) {
    var parents = new HashSet<String>();
    for (var path : paths) {
      for (var parent = Path.of(path).getParent();
          parent != null && solveDirectory(parent.toString());
          parent = parent.getParent()) parents.add(parent.toString());
    }
    return parents;
  }

  private boolean solveDirectory(String path) {
    return world == null ? SiteFiles.solveDirectory(path) : world.directory(path);
  }

  boolean dataLike(String path) {
    return world == null
        ? SiteFiles.dataLike(path)
        : world.data(path) || SiteFiles.extensionStore(path);
  }

  /// What happened to each file of `plan` since the checkpoint, sorted by path.
  List<FileChange> changes(Restoration plan) throws IOException {
    var all = new ArrayList<FileChange>();
    for (var path : plan.written()) {
      var kind =
          SiteFiles.blocked(site, path) == null
                  && SiteFiles.regularFile(site, site.resolve(path))
                  && SiteFiles.spelled(site, path)
              ? FileChange.Kind.CHANGED
              : FileChange.Kind.DELETED;
      all.add(new FileChange(path, kind, dataLike(path)));
    }
    for (var path : plan.deleted())
      all.add(new FileChange(path, FileChange.Kind.ADDED, dataLike(path)));
    all.sort(Comparator.comparing(FileChange::path));
    return all;
  }

  /// Checks every path of `plan` before any is changed, so a bad one stops a restore, or the
  /// finishing of one, before it has written anything.
  void check(Checkpoint from, Restoration plan) throws IOException {
    check(from, plan, null);
  }

  /// [#check] of a redo, which may also delete a file that `leaving`, the checkpoint it goes
  /// forward from, holds.
  void check(Checkpoint from, Restoration plan, @Nullable Checkpoint leaving) throws IOException {
    if (world != null) world.checkPlan(from, plan, leaving);
    var removed = new HashSet<>(plan.deleted());
    removed.addAll(plan.removeFolders());
    for (var dir : plan.createFolders()) checkFolderCreation(from, dir);
    for (var dir : plan.removeFolders()) checkFolderRemoval(from, dir, removed);
    for (var path : plan.written()) checkWrite(from, path, removed);
    for (var path : plan.deleted()) checkDelete(from, path, leaving);
  }

  private void checkFolderCreation(Checkpoint from, String dir) throws IOException {
    if (!solveDirectory(dir) || !from.solveDirectories().orElse(List.of()).contains(dir))
      throw new IOException("Not a checkpoint folder: " + dir);
    SitePath.requireWritable(site, Path.of(dir));
    SiteFiles.directoryExists(site, dir);
  }

  private void checkFolderRemoval(Checkpoint from, String dir, Set<String> removed)
      throws IOException {
    if (!solveDirectory(dir)
        || from.solveDirectories().isEmpty()
        || from.solveDirectories().get().contains(dir))
      throw new IOException("Cannot remove this checkpoint folder: " + dir);
    if (!SiteFiles.directoryExists(site, dir)) return;
    try (var children = WorldFiles.newDirectoryStream(site.resolve(dir))) {
      for (var child : children)
        if (!removed.contains(site.relativize(child).toString()))
          throw new IOException(
              "The folder contains another file or folder: " + dir + ". The restore stopped.");
    }
  }

  private void checkWrite(Checkpoint from, String path, Set<String> removed) throws IOException {
    if (!from.contains(path))
      throw new IOException("The restore names a file the checkpoint lacks: " + path);
    try {
      SitePath.requireWritable(site, Path.of(path));
    } catch (IOException refused) {
      // A folder spelled another way is the builder's to rename, so say that where it shows.
      if (!String.valueOf(refused.getMessage()).contains(" must be spelled ")) throw refused;
      throw new CheckpointStore.Refused(refused.getMessage() + " Rename it, then try again.");
    }
    var target = SiteFiles.inside(site, path);
    if (!free(path, removed)) {
      var why = SiteFiles.blocked(site, path);
      // Only undoing what stands there too, with the same restore, makes room.
      if (LeftAlone.FOLDER_IN_PLACE.equals(why) || LeftAlone.FILE_IN_PLACE.equals(why))
        throw new IOException(
            "Something is in the way of " + path + ". Undo all the changes together.");
      SiteFiles.regularFile(site, target);
    }
    var copy = from.stored(path);
    if (!SiteFiles.digest(folder, folder.relativize(copy)).equals(from.digests().get(path)))
      throw new IOException("The checkpoint copy has changed: " + path);
  }

  private void checkDelete(Checkpoint from, String path, @Nullable Checkpoint leaving)
      throws IOException {
    var target = SiteFiles.inside(site, path);
    // Replaying an interrupted restore may no longer see the design that named new data.
    boolean covered =
        world != null
            ? world.covers(from, path, leaving)
            : SiteFiles.designPath(path)
                || (SiteFiles.namedDataPath(path) && !from.knownData().contains(path))
                || SiteFiles.coveringStore(from.storePaths(), path) != null
                || (leaving != null && leaving.contains(path));
    if (!covered || from.contains(path))
      throw new IOException("The restore cannot delete a file outside its changes: " + path);
    SitePath.requireWritable(site, Path.of(path));
    // A restore that stopped may already have put a folder or a file here in its place.
    if (!SiteFiles.displaced(site, path)) SiteFiles.regularFile(site, target);
  }
}
