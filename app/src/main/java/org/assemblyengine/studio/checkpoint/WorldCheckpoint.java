package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.contracts.WorldFiles;
import org.jspecify.annotations.Nullable;

/// The world's root is the transaction root. Only the inspected assembly's designs, data, declared
/// private stores and one binding table are in this checkpoint. An absent table is a version too.
record WorldCheckpoint(WorldFormat world) {
  void checkManifest(Map<String, @Nullable Object> json) throws IOException {
    if (!Long.valueOf(Checkpoint.WORLD_FORMAT).equals(json.get("format"))
        || !table().equals(json.get("bindings"))
        || !world.world().equals(json.get("world")))
      throw new IOException("Checkpoint belongs to a different assembly.");
  }

  /// Module registrations also name solver stores, already covered by assembly data. Only private
  /// stores go in the manifest's store section, which must stand on its own during recovery.
  List<String> registrations(List<String> directories) {
    var privateStores = new TreeSet<String>();
    for (var directory : directories) {
      if (directory.startsWith(prefix("data/stores/"))) {
        SiteFiles.checkpointStorePath(directory.substring(prefix("").length()));
      } else {
        privateStores.add(privateDirectory(directory));
      }
    }
    return List.copyOf(privateStores);
  }

  String privateDirectory(String directory) {
    var base = ".ae-world/studio/" + prefix("");
    if (!directory.startsWith(base))
      throw new IllegalArgumentException("Outside the open assembly’s stores: " + directory);
    var local = directory.substring(base.length());
    var component = local.split("/", 2)[0];
    if (List.of("jobs", "stores", "scene", "studio").contains(component))
      throw new IllegalArgumentException("Reserved module store: " + directory);
    SiteFiles.checkpointStorePath("data/stores/" + component);
    SiteFiles.checkpointStorePath(".ae/" + local);
    return directory;
  }

  String table() {
    return ".ae-world/bindings/" + world.assembly() + ".json";
  }

  private Path assembly() throws IOException {
    world.checkCurrent();
    var path = Path.of(world.assembly());
    var observed = SitePath.observe(world.root(), path);
    if (observed == null || !observed.attributes().isDirectory())
      throw new IOException("Missing open assembly: " + path);
    return world.root().resolve(path);
  }

  private String prefix(String path) {
    return world.assembly() + "/" + path;
  }

  boolean design(String path) {
    return path.startsWith(prefix(""))
        && !path.equals(prefix("assembly.ae"))
        && SiteFiles.designPath(path.substring(prefix("").length()));
  }

  boolean data(String path) {
    if (path.equals(table())) return true;
    if (!path.startsWith(prefix("data/"))) return false;
    return !SitePath.caseVariant(Path.of(path.substring(prefix("").length())));
  }

  boolean surveyData(String path) {
    return path.startsWith(prefix("data/"))
        && SiteFiles.rawDataPath(path.substring(prefix("").length()));
  }

  boolean kit(String path) {
    return path.startsWith(prefix("")) && SiteFiles.kitPath(path.substring(prefix("").length()));
  }

  boolean solve(String path) {
    return path.equals(table())
        || path.startsWith(prefix("")) && SiteFiles.solveData(path.substring(prefix("").length()));
  }

  boolean directory(String path) {
    return path.startsWith(prefix(""))
        && SiteFiles.solveDirectory(path.substring(prefix("").length()));
  }

  List<String> designs() throws IOException {
    return SiteFiles.designFiles(assembly()).stream()
        .map(this::prefix)
        .filter(this::design)
        .toList();
  }

  List<String> directories() throws IOException {
    return SiteFiles.solveDirectories(assembly()).stream().map(this::prefix).toList();
  }

  List<String> files() throws IOException {
    var root = assembly();
    var files = new TreeSet<String>();
    if (SiteFiles.directoryExists(root, "data")) {
      try (var walk = WorldFiles.walk(root.resolve("data"))) {
        for (var entry : walk.toList()) {
          if (WorldFiles.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) continue;
          var path = prefix(SiteFiles.relative(root, entry));
          if (!WorldFiles.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)
              || !data(path)
              || path.indexOf('\\') >= 0)
            throw new IOException("Studio can’t include " + path + " in the checkpoint.");
          files.add(path);
        }
      }
    }
    if (SiteFiles.regularFile(world.root(), world.root().resolve(table()))) files.add(table());
    SiteFiles.requireKitRoom(files.stream().filter(this::kit).count());
    return List.copyOf(files);
  }

  boolean covers(Checkpoint from, String path, @Nullable Checkpoint leaving) {
    return data(path)
        || design(path)
        || SiteFiles.coveringStore(from.storePaths(), path) != null
        || leaving != null && leaving.storeFiles().contains(path);
  }

  void checkPlan(Checkpoint from, Restoration plan, @Nullable Checkpoint leaving)
      throws IOException {
    assembly();
    for (var store : from.storePaths()) checkStore(store);
    if (leaving != null) for (var store : leaving.storePaths()) checkStore(store);
    for (var path : plan.filePaths()) {
      SiteFiles.inside(world.root(), path);
      if (!covers(from, path, leaving)) throw new IOException("Outside the open assembly: " + path);
      checkBoundary(path);
    }
    for (var path : plan.createFolders())
      if (!directory(path)) throw new IOException("Outside the open assembly: " + path);
    for (var path : plan.removeFolders())
      if (!directory(path)) throw new IOException("Outside the open assembly: " + path);
  }

  void checkBoundary(String path) throws IOException {
    if (design(path) || surveyData(path)) world.checkAssemblyFile(Path.of(path));
    else if (path.startsWith(prefix("data/")))
      SitePath.requireWritable(assembly(), Path.of(path.substring(prefix("").length())));
  }

  // A case-insensitive lookup must never let a restore rename an ancestor of the declared store.
  void checkStore(String directory) throws IOException {
    var root = world.root();
    var path = Path.of(directory);
    for (int count = 1; count <= path.getNameCount(); count++) {
      var part = path.subpath(0, count);
      if (SitePath.observe(root, part) == null) return;
      if (!SiteFiles.spelled(root, SitePath.slashed(part)))
        throw new IOException("Wrong spelling of checkpoint store: " + part);
    }
  }
}
