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
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.contracts.SitePath;

/// Studio's site lock serializes acceptances. A second editor can still change a design on disk.
/// Compare the complete design listing and bytes, including new paths, around the check and write.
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
            if (name.startsWith(".")
                || path.startsWith("data/solved")
                || path.startsWith("data/stores")) return FileVisitResult.SKIP_SUBTREE;
            return FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
              throws IOException {
            var path = disk.site.relativize(file);
            if (SolverOffer.designPath(path) || DesignFiles.isKit(disk.site, path))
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
