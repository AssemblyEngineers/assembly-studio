package org.assemblyengine.studio.proposal;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.contracts.SitePath;
import org.jspecify.annotations.Nullable;

/// Studio's site lock serializes acceptances. A second editor can still change a design on disk.
/// Compare the site's inputs around the check and write, excluding Studio's own transaction.
record ReviewedDesigns(StoreDisk disk, Map<Path, String> files, @Nullable WorldFormat world) {
  static ReviewedDesigns capture(StoreDisk disk, @Nullable WorldFormat world) throws IOException {
    if (world != null) world.checkCurrent();
    var files = new TreeMap<Path, String>();
    Files.walkFileTree(
        disk.site,
        new SimpleFileVisitor<>() {
          @Override
          public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
            if (dir.equals(disk.site)) return FileVisitResult.CONTINUE;
            var path = disk.site.relativize(dir);
            var name = dir.getFileName().toString();
            if (world != null && path.startsWith(".ae-world"))
              return worldDirectory(path) ? FileVisitResult.CONTINUE : FileVisitResult.SKIP_SUBTREE;
            if (path.equals(Path.of(".ae"))) return FileVisitResult.CONTINUE;
            if (path.startsWith(".ae")) {
              var folder = path.getName(1).toString();
              if (!java.util.Set.of("jobs", "snapshots", "registry", "components", "libraries")
                  .contains(folder)) return FileVisitResult.SKIP_SUBTREE;
            } else if (name.startsWith(".")) return FileVisitResult.SKIP_SUBTREE;
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
              throws IOException {
            var path = disk.site.relativize(file);
            if (world != null ? worldInput(path, world) : siteInput(path))
              files.put(path, disk.copy(path, null, Long.MAX_VALUE).digest());
            return FileVisitResult.CONTINUE;
          }

          private boolean worldDirectory(Path path) {
            return path.getNameCount() == 1
                || java.util.Set.of(
                        "jobs",
                        "history",
                        "ownership",
                        "bindings",
                        "components",
                        "libraries",
                        "registry",
                        "snapshots",
                        "manifests")
                    .contains(path.getName(1).toString());
          }

          private boolean worldInput(Path path, WorldFormat world) {
            return path.equals(Path.of("world.ae"))
                || path.equals(Path.of("world.lock"))
                || path.startsWith(".ae-world") && path.getNameCount() > 2 && worldDirectory(path)
                || path.startsWith(Path.of(world.assembly(), "data"))
                || path.startsWith(world.assembly()) && SolverOffer.designPath(path);
          }

          private boolean siteInput(Path path) {
            if (path.startsWith(".ae")
                && (path.getNameCount() == 2 || path.getFileName().toString().endsWith(".lock")))
              return false;
            return path.startsWith(".ae")
                || path.startsWith("data")
                || path.startsWith("index")
                || path.startsWith("receipts")
                || path.equals(Path.of("ae.lock"))
                || SolverOffer.designPath(path);
          }
        });
    if (world != null) world.checkCurrent();
    return new ReviewedDesigns(disk, Map.copyOf(files), world);
  }

  void verify(Map<Path, String> expected) throws IOException {
    var current = capture(disk, world).files();
    if (expected.equals(current)) return;
    var paths = new TreeSet<>(expected.keySet());
    paths.addAll(current.keySet());
    for (var path : paths) {
      if (!java.util.Objects.equals(expected.get(path), current.get(path)))
        throw new SolverAcceptance.Refusal(
            SolverAcceptance.Check.CONFLICT,
            new SolverAcceptance.Told(
                SitePath.slashed(path)
                    + " changed while Studio was checking the solve. Solve again."));
    }
  }
}
