package org.assemblyengine.studio.proposal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.contracts.WorldFiles;
import org.jspecify.annotations.Nullable;

/// Studio's site lock serializes acceptances. A second editor can still change a design on disk.
/// Compare the site's inputs around the check and write, excluding Studio's own transaction.
record ReviewedDesigns(
    StoreDisk disk, Map<Path, String> files, @Nullable WorldFormat world, Set<Path> surveyPaths) {
  /// A survey's original capture is evidence, not a requirement to retain the current snapshot.
  /// Only the touched files, the layout and this job's retained bytes need to stay fixed.
  static ReviewedDesigns survey(StoreDisk disk, WorldFormat world, SolverOffer offer)
      throws IOException {
    var paths = new TreeSet<>(offer.destinations());
    paths.add(Path.of("world.ae"));
    paths.add(Path.of(world.assembly(), "assembly.ae"));
    paths.add(Path.of(".ae-world/jobs", offer.job(), "survey.json"));
    for (var artifact : offer.data()) paths.add(artifact.from());
    return surveyInputs(disk, world, paths);
  }

  private static ReviewedDesigns surveyInputs(StoreDisk disk, WorldFormat world, Set<Path> paths)
      throws IOException {
    world.checkCurrent();
    var files = new TreeMap<Path, String>();
    for (var path : paths) {
      if (path.startsWith(world.assembly())) world.checkAssemblyFile(path);
      if (disk.stat(path) != null) {
        SitePath.requireSingleLink(disk.site.resolve(path), path);
        files.put(path, disk.copy(path, null, Long.MAX_VALUE).digest());
      }
    }
    world.checkCurrent();
    return new ReviewedDesigns(disk, Map.copyOf(files), world, Set.copyOf(paths));
  }

  static ReviewedDesigns capture(StoreDisk disk, @Nullable WorldFormat world) throws IOException {
    if (world != null) world.checkCurrent();
    var files = new TreeMap<Path, String>();
    WorldFiles.walkFileTree(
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
            var assembly = Path.of(world.assembly());
            if (!path.startsWith(assembly))
              return path.equals(Path.of("world.ae"))
                  || path.equals(Path.of("world.lock"))
                  || path.startsWith(".ae-world")
                      && path.getNameCount() > 2
                      && worldDirectory(path);
            var local = assembly.relativize(path);
            return local.startsWith("data") || SolverOffer.designPath(local);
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
    return new ReviewedDesigns(disk, Map.copyOf(files), world, Set.of());
  }

  /// Keep the whole buffer list for the Engine, but only touched designs and headers can invalidate
  /// a survey once the Engine has checked it.
  Map<String, SolverAcceptance.Buffer> checkedBuffers(
      Map<String, SolverAcceptance.Buffer> open, List<SolverOffer> offers) {
    if (surveyPaths.isEmpty()) return open;
    var paths = new TreeSet<>(offers.getFirst().destinations());
    paths.add(Path.of("world.ae"));
    paths.add(Path.of(java.util.Objects.requireNonNull(world).assembly(), "assembly.ae"));
    return open.entrySet().stream()
        .filter(entry -> paths.contains(Path.of(entry.getKey())))
        .collect(
            java.util.stream.Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
  }

  /// Whether the open `text` of the file at `path` is what the disk held when these were read.
  boolean saved(String path, String text) {
    return StoreDisk.hash(text.getBytes(StandardCharsets.UTF_8)).equals(files.get(Path.of(path)));
  }

  void verify(Map<Path, String> expected) throws IOException {
    var current =
        !surveyPaths.isEmpty()
            ? surveyInputs(disk, java.util.Objects.requireNonNull(world), surveyPaths).files()
            : capture(disk, world).files();
    if (expected.equals(current)) return;
    var paths = new TreeSet<>(expected.keySet());
    paths.addAll(current.keySet());
    for (var path : paths) {
      if (!java.util.Objects.equals(expected.get(path), current.get(path)))
        throw new SolverAcceptance.Refusal(
            SolverAcceptance.Check.CONFLICT,
            new SolverAcceptance.Told(
                SitePath.slashed(path)
                    + (!surveyPaths.isEmpty()
                        ? " changed while Studio was checking the survey."
                        : " changed while Studio was checking the solve. Solve again.")));
    }
  }
}
