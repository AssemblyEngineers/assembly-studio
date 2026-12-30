package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/// One checked selection across both namespaces. Only a declared historical plan can use local
/// names.
record WorldPlan(WorldFormat world, Path manifest, @Nullable String importedFingerprint) {
  boolean historical() {
    return importedFingerprint != null;
  }

  @Nullable WorldFormat currentFormat() {
    return historical() ? null : world;
  }

  static @Nullable WorldPlan resolve(WorldFormat world, String id) throws IOException {
    if (!id.matches("p-[0-9a-f]{16}")) throw new IllegalArgumentException("Invalid plan ID");
    var scope = ArtifactScope.world(world);
    scope.checkCurrent();
    Path current = scope.plans().resolve(id);
    Path historical = scope.historicalPlans().resolve(id);
    boolean hasCurrent = directory(scope.root(), current);
    boolean hasHistorical = directory(scope.root(), historical);
    var legacy = world.legacy();
    var declared = legacy == null ? null : legacy.plans().get(id);
    if (hasHistorical != (declared != null) || hasCurrent && hasHistorical)
      throw new IllegalArgumentException("Plan does not match the declared history");
    if (!hasCurrent && !hasHistorical) return null;
    return manifest(world, hasHistorical ? historical : current, declared);
  }

  private static @Nullable WorldPlan manifest(
      WorldFormat world, Path directory, @Nullable Optional<String> declared) throws IOException {
    Path file = directory.resolve("manifest.json");
    if (Files.isSymbolicLink(file)) throw new IllegalArgumentException("Linked plan manifest");
    if (declared != null && declared.isEmpty()) {
      if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS))
        throw new IllegalArgumentException("Unexpected manifest in historical plan");
      return null;
    }
    if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
      if (declared != null) throw new IllegalArgumentException("Missing historical manifest");
      return null;
    }
    return new WorldPlan(world, file, declared == null ? null : declared.orElseThrow());
  }

  private static boolean directory(Path root, Path path) throws IOException {
    Path current = root;
    for (Path part : root.relativize(path)) {
      current = current.resolve(part);
      if (Files.notExists(current, LinkOption.NOFOLLOW_LINKS)) return false;
      if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS))
        throw new IllegalArgumentException("Invalid plan path: " + current);
    }
    return true;
  }
}
