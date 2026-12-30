package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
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

  Path directory() {
    return Objects.requireNonNull(manifest.getParent());
  }

  /// Manifest-only queries still require the same identity and historical byte checks as a full
  /// read.
  record Metadata(WorldPlan plan, String fingerprint, Map<?, ?> fields, Map<?, ?> files) {
    String companion(String name) throws IOException {
      var limits = PlanLimits.DEFAULT;
      Path file = plan.directory().resolve(name);
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
        throw new IOException("Missing or linked plan file: " + name);
      byte[] bytes = limits.document(file, name);
      if (!ArtifactSha256.fingerprint(bytes).equals(files.get(name)))
        throw new IOException("Plan file fingerprint mismatch: " + name);
      return ArtifactJson.decode(bytes, limits.documentBytes());
    }
  }

  static Metadata metadata(WorldFormat world, String id) throws IOException {
    world.checkCurrent();
    var metadata = catalogMetadata(world, id);
    world.checkCurrent();
    return metadata;
  }

  /// The catalog checks the declaration once around its whole scan.
  static Metadata catalogMetadata(WorldFormat world, String id) throws IOException {
    try {
      var plan = resolveInScope(world, id);
      if (plan == null || !Files.isRegularFile(plan.manifest(), LinkOption.NOFOLLOW_LINKS))
        throw new IOException("Missing plan manifest");
      var limits = PlanLimits.DEFAULT;
      byte[] bytes = limits.document(plan.manifest(), "manifest.json");
      String fingerprint = ArtifactSha256.fingerprint(bytes);
      if (plan.historical() && !fingerprint.equals(plan.importedFingerprint()))
        throw new IOException("The imported plan’s manifest has a different fingerprint");
      if (!(ArtifactJson.parse(ArtifactJson.decode(bytes, limits.documentBytes()))
              instanceof Map<?, ?> fields)
          || ArtifactJson.hasNull(fields)
          || !id.equals(fields.get("plan_id"))) throw new IOException("Invalid plan manifest");
      PlanManifestSchema.validate(fields, plan.currentFormat());
      var files = (Map<?, ?>) Objects.requireNonNull(fields.get("files"));
      if (files.size() > limits.files() || !PlanDirectoryInspection.matchesIdentity(fields))
        throw new IOException("Invalid plan identity or file count");
      return new Metadata(plan, fingerprint, fields, files);
    } catch (IllegalArgumentException invalid) {
      throw new IOException("Invalid plan manifest: " + invalid.getMessage(), invalid);
    }
  }

  static @Nullable WorldPlan resolve(WorldFormat world, String id) throws IOException {
    world.checkCurrent();
    return resolveInScope(world, id);
  }

  private static @Nullable WorldPlan resolveInScope(WorldFormat world, String id)
      throws IOException {
    Path directory = directoryInScope(world, id);
    if (directory == null) return null;
    var legacy = world.legacy();
    return manifest(world, directory, legacy == null ? null : legacy.plans().get(id));
  }

  /// Rollback can still use a recorded before image when the plan manifest is missing.
  static @Nullable Path selectedDirectory(WorldFormat world, String id) throws IOException {
    world.checkCurrent();
    return directoryInScope(world, id);
  }

  private static @Nullable Path directoryInScope(WorldFormat world, String id) throws IOException {
    if (!id.matches("p-[0-9a-f]{16}")) throw new IllegalArgumentException("Invalid plan ID");
    var scope = ArtifactScope.world(world);
    Path current = scope.plans().resolve(id);
    Path historical = scope.historicalPlans().resolve(id);
    boolean hasCurrent = directory(scope.root(), current);
    boolean hasHistorical = directory(scope.root(), historical);
    var legacy = world.legacy();
    var declared = legacy == null ? null : legacy.plans().get(id);
    if (hasHistorical != (declared != null) || hasCurrent && hasHistorical)
      throw new IllegalArgumentException("Plan does not match the declared history");
    if (!hasCurrent && !hasHistorical) return null;
    return hasHistorical ? historical : current;
  }

  private static @Nullable WorldPlan manifest(
      WorldFormat world, Path directory, @Nullable Optional<String> declared) throws IOException {
    Path file = directory.resolve("manifest.json");
    if (Files.isSymbolicLink(file)) throw new IllegalArgumentException("Linked plan manifest");
    if (declared != null && declared.isEmpty()) {
      if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS))
        throw new IllegalArgumentException("Unexpected manifest in imported plan");
      return null;
    }
    if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
      if (declared != null)
        throw new IllegalArgumentException("Missing manifest for imported plan");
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
