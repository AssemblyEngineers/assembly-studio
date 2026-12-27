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
import org.assemblyengine.studio.contracts.SitePath;

/// Studio's site lock serializes acceptances. A second editor can still change a design on disk.
/// Compare the site's inputs around the check and write, excluding Studio's own transaction.
record ReviewedDesigns(StoreDisk disk, Map<Path, String> files) {
  static ReviewedDesigns capture(StoreDisk disk) throws IOException {
    var files = new TreeMap<Path, String>();
    Files.walkFileTree(
        disk.site,
        new SimpleFileVisitor<>() {
          @Override
          public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
            if (dir.equals(disk.site)) return FileVisitResult.CONTINUE;
            var path = disk.site.relativize(dir);
            var name = dir.getFileName().toString();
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
            if (path.startsWith(".ae")
                && (path.getNameCount() == 2 || path.getFileName().toString().endsWith(".lock")))
              return FileVisitResult.CONTINUE;
            if (path.startsWith(".ae")
                || path.startsWith("data")
                || path.startsWith("index")
                || path.startsWith("receipts")
                || path.equals(Path.of("ae.lock"))
                || SolverOffer.designPath(path))
              files.put(path, disk.copy(path, null, Long.MAX_VALUE).digest());
            return FileVisitResult.CONTINUE;
          }
        });
    return new ReviewedDesigns(disk, Map.copyOf(files));
  }

  void verify(Map<Path, String> expected) throws IOException {
    var current = capture(disk).files();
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
