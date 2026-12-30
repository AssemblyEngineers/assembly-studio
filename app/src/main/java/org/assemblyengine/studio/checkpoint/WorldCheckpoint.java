package org.assemblyengine.studio.checkpoint;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration;
import org.assemblyengine.studio.contracts.SitePath;
import org.jspecify.annotations.Nullable;

/// The world's root is the transaction root. Only the inspected assembly's designs, data and one
/// binding table are in this checkpoint. An absent table is a version too.
record WorldCheckpoint(WorldFormat world) {
  void checkManifest(Map<String, @Nullable Object> json) throws IOException {
    if (!Long.valueOf(Checkpoint.WORLD_FORMAT).equals(json.get("format"))
        || !table().equals(json.get("bindings"))
        || !world.world().equals(json.get("world"))
        || !List.of().equals(json.get("store_paths"))
        || !List.of().equals(json.get("store")))
      throw new IOException("Checkpoint belongs to a different assembly.");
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
      try (var walk = Files.walk(root.resolve("data"))) {
        for (var entry : walk.toList()) {
          if (Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) continue;
          var path = prefix(SiteFiles.relative(root, entry));
          if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)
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

  void checkPlan(Restoration plan) throws IOException {
    assembly();
    for (var path : plan.filePaths()) {
      SiteFiles.inside(world.root(), path);
      if (!data(path) && !design(path)) throw new IOException("Outside the open assembly: " + path);
      if (path.startsWith(prefix("data/")))
        SitePath.requireWritable(assembly(), Path.of(path.substring(prefix("").length())));
    }
    for (var path : plan.createFolders())
      if (!directory(path)) throw new IOException("Outside the open assembly: " + path);
    for (var path : plan.removeFolders())
      if (!directory(path)) throw new IOException("Outside the open assembly: " + path);
  }
}
