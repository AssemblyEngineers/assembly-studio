package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.assemblyengine.studio.checkpoint.CheckpointStore.StaleReview;
import org.assemblyengine.studio.contracts.DurableFiles;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.contracts.WorldFiles;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.jspecify.annotations.Nullable;

/// Copies a site's covered files into a new checkpoint folder. A checkpoint can become the only
/// copy of the site's earlier files as soon as the site changes, so the folder is complete, with
/// its manifest, and forced to disk before [#take] returns, and only then can the store name it. A
/// failed copy leaves no folder behind.
///
/// It reads the site and writes only under `checkpoints/`. Not locked: the store calls it only
/// under its own lock, and chooses the number and the store declarations.
final class SiteSnapshot {
  private final Path site;
  private final Path checkpoints;
  private final @Nullable WorldCheckpoint world;

  SiteSnapshot(Path site, Path checkpoints, @Nullable WorldCheckpoint world) {
    this.site = site;
    this.checkpoints = checkpoints;
    this.world = world;
  }

  /// Takes checkpoint `id` into `checkpoints/<id>`, replacing whatever that folder held.
  ///
  /// @param designCells the site-relative design cells file to keep, checked against the schema
  /// @param storeDirectories the component store declarations to copy
  /// @param scopedPaths data files a reviewed decision covers, kept even when no design names them
  /// @param replaced the data the checkpoint before this one holds. A folder or a file in the way
  ///   of one of them is recorded as being there, so that keeping it is not taken for a deletion
  ///   that undoing the acceptance would have to reverse
  /// @param reviewed the digests a review showed; the copy must match them exactly
  /// @throws StaleReview if the copied files differ from `reviewed`
  /// @throws IOException if a file cannot be read or copied, the cells are not valid, or there are
  ///   more kits than a checkpoint takes in
  Checkpoint take(
      long id,
      Optional<String> designCells,
      List<String> storeDirectories,
      List<String> scopedPaths,
      List<String> replaced,
      Optional<Map<String, String>> reviewed)
      throws IOException {
    if (world != null) return worldCopy(id, designCells, storeDirectories, reviewed);
    var present = SiteFiles.data(site);
    var data = snapshotData(present, scopedPaths, replaced);
    SiteFiles.requireKitRoom(data.stream().filter(SiteFiles::kitPath).count());
    var known = known(present);
    for (var path : replaced) if (SiteFiles.blocked(site, path) != null) known.add(path);
    return copy(id, designCells, storeDirectories, known, data, reviewed);
  }

  private static SortedSet<String> known(SiteFiles.Data present) {
    var known = new TreeSet<>(present.files());
    known.addAll(present.kitLinks());
    known.addAll(present.folderLinks());
    return known;
  }

  /// The copy kept before files are replaced, which must hold what is about to go however many kits
  /// there are.
  Checkpoint takeBackup(long id, List<String> storeDirectories, List<String> scopedPaths)
      throws IOException {
    if (world != null) return worldCopy(id, Optional.empty(), storeDirectories, Optional.empty());
    var present = SiteFiles.data(site);
    return copy(
        id,
        Optional.empty(),
        storeDirectories,
        known(present),
        snapshotData(present, scopedPaths, List.of()),
        Optional.empty());
  }

  private Checkpoint worldCopy(
      long id, Optional<String> cells, List<String> stores, Optional<Map<String, String>> reviewed)
      throws IOException {
    var scope = Objects.requireNonNull(world);
    var files = scope.files();
    for (var store : stores) scope.checkStore(store);
    return copy(id, cells, stores, new TreeSet<>(files), files, reviewed);
  }

  private Checkpoint copy(
      long id,
      Optional<String> designCells,
      List<String> storeDirectories,
      SortedSet<String> known,
      List<String> data,
      Optional<Map<String, String>> reviewed)
      throws IOException {
    if (world == null) NewerWorld.requireOlderForm(site);
    else world.world().checkCurrent();
    var directory = checkpoints.resolve(Long.toString(id));
    StoreFiles.deleteTree(directory);
    try {
      var files = directory.resolve("files");
      WorldFiles.createDirectories(files);
      var design = world == null ? SiteFiles.designFiles(site) : world.designs();
      var stored = SiteFiles.storeFiles(site, storeDirectories);
      var digests = new LinkedHashMap<String, String>();
      var paths = new ArrayList<String>(design.size() + data.size() + stored.size());
      paths.addAll(design);
      paths.addAll(data);
      paths.addAll(stored);
      for (var path : paths) {
        var copy = SiteFiles.inside(files, path);
        WorldFiles.createDirectories(Objects.requireNonNull(copy.getParent()));
        SiteFiles.required(site, Path.of(path)).read(input -> WorldFiles.copy(input, copy));
        digests.put(path, SiteFiles.digest(files, Path.of(path)));
      }
      if (reviewed.isPresent()) checkReviewedDigests(reviewed.get(), digests);
      boolean cells = designCells.isPresent();
      if (designCells.isPresent()) {
        // Reading it checks the path and the schema before anything is kept.
        DesignCellsFile.read(site, designCells.get());
        WorldFiles.copy(site.resolve(designCells.get()), directory.resolve(Checkpoint.CELLS));
      }
      var taken =
          new Checkpoint(
              id,
              Instant.now(),
              design,
              data,
              List.copyOf(known),
              storeDirectories,
              stored,
              Optional.of(world == null ? SiteFiles.solveDirectories(site) : world.directories()),
              digests,
              cells,
              directory,
              true);
      taken.writeManifest(world);
      // A checkpoint can become the only copy of the site's earlier files as soon as the site
      // changes, so it is on disk before anything names it.
      forceTree(directory);
      DurableFiles.forceFolder(checkpoints);
      return taken;
    } catch (IOException | RuntimeException failed) {
      try {
        StoreFiles.deleteTree(directory);
      } catch (IOException leftover) {
        failed.addSuppressed(leftover);
      }
      throw failed;
    }
  }

  /// The data files to copy. A kit in `scope` or held before stays held however deep it lies,
  /// whether or not a design still names it.
  private List<String> snapshotData(SiteFiles.Data present, List<String> scope, List<String> before)
      throws IOException {
    var named = Set.copyOf(SiteFiles.namedData(site, SiteFiles.designFiles(site), present.files()));
    var data = new TreeSet<>(named);
    for (var path : present.files()) if (SiteFiles.kitPath(path)) data.add(path);
    // A reviewed edit can change a data file and remove its last reference in the same decision.
    var existing = Set.copyOf(present.files());
    for (var path : scope)
      if (SiteFiles.namedDataPath(path) && existing.contains(path)) data.add(path);
    var kept = new HashSet<>(named);
    kept.addAll(scope);
    kept.addAll(before);
    data.removeAll(SiteFiles.unheldKits(site, present, kept).keySet());
    return List.copyOf(data);
  }

  private static void checkReviewedDigests(Map<String, String> expected, Map<String, String> copied)
      throws StaleReview {
    if (expected.equals(copied)) return;
    var paths = new TreeSet<>(expected.keySet());
    paths.addAll(copied.keySet());
    for (var path : paths) {
      if (!Objects.equals(expected.get(path), copied.get(path)))
        throw new StaleReview("The comparison did not show the saved version of " + path + ".");
    }
  }

  /// Forces every file under `directory`, then every folder from the deepest up, so a folder is
  /// forced after the names in it.
  private static void forceTree(Path directory) throws IOException {
    List<Path> all;
    try (Stream<Path> walk = WorldFiles.walk(directory)) {
      all = walk.sorted(Comparator.reverseOrder()).toList();
    }
    for (var path : all)
      if (WorldFiles.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) DurableFiles.force(path);
    for (var path : all)
      if (WorldFiles.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) DurableFiles.forceFolder(path);
  }
}
