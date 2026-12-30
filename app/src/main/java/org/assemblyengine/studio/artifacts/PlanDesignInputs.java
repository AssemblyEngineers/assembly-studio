package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import org.assemblyengine.studio.contracts.SitePath;
import org.jspecify.annotations.Nullable;

/// The manifest identifies a generation of a plan and names the data that generation read. Its
/// model hash describes the compiled model. It is a separate piece of evidence.
public record PlanDesignInputs(String manifestFingerprint, List<String> dataFiles) {
  public PlanDesignInputs {
    dataFiles = List.copyOf(dataFiles);
  }

  /// A cold start on a filesystem without change time can prepare from one existing manifest. The
  /// plan directory has a discovery limit, and only the selected manifest is read.
  public static @Nullable String newestPlan(Path site) {
    return PlanInspection.discover(site).planIds().stream()
        .max(
            Comparator.<String, Instant>comparing(id -> SiteArtifacts.planModified(site, id))
                .thenComparing(Comparator.reverseOrder()))
        .orElse(null);
  }

  /// A historical plan is evidence for replay, never a candidate for the current design.
  public static @Nullable String newestPlan(WorldFormat world) {
    return newestPlan(world, WorldPlan::metadata);
  }

  @FunctionalInterface
  interface ManifestReader {
    WorldPlan.Metadata read(WorldFormat world, String id) throws IOException;
  }

  static @Nullable String newestPlan(WorldFormat world, ManifestReader reader) {
    var discovery = PlanInspection.discover(world);
    if (discovery.status() != PlanInspection.DiscoveryStatus.AVAILABLE) return null;
    String newest = null;
    Instant latest = Instant.MIN;
    var legacy = world.legacy();
    Path plans = ArtifactScope.world(world).plans();
    try {
      for (String id : discovery.planIds()) {
        if (legacy != null && legacy.plans().containsKey(id)) continue;
        // Discovery checked both namespaces. Only the selected plan needs a manifest read.
        Path file = plans.resolve(id).resolve("manifest.json");
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) continue;
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
        Instant modified = Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toInstant();
        // Discovery lists IDs in ascending order, so the first wins a tie.
        if (modified.isAfter(latest)) {
          latest = modified;
          newest = id;
        }
      }
      if (newest != null) {
        var selected = reader.read(world, newest).plan();
        if (selected.historical()
            || !latest.equals(
                Files.getLastModifiedTime(selected.manifest(), LinkOption.NOFOLLOW_LINKS)
                    .toInstant())) return null;
      }
      world.checkCurrent();
      return newest;
    } catch (IOException | IllegalArgumentException | SecurityException changed) {
      return null;
    }
  }

  /// Reads only the manifest. A successful command does not make its output immune to a disk change
  /// before Studio reads it.
  public static PlanDesignInputs read(Path site, String planId) throws IOException {
    return readManifest(manifestFile(site, planId), planId);
  }

  /// Historical inputs retain the original site-relative paths that their model hash covers.
  public static PlanDesignInputs read(WorldFormat world, String planId) throws IOException {
    var metadata = WorldPlan.metadata(world, planId);
    return inputs(metadata.fingerprint(), metadata.fields());
  }

  /// Rechecks the selected plan folder and manifest when loading a saved render.
  public static PlanDesignInputs readManifest(SitePath.@Nullable Observation file, String planId)
      throws IOException {
    return readManifest(file, planId, PlanDesignInputs::fromManifest);
  }

  public record Observation(PlanDesignInputs inputs, boolean coversElements, boolean historical) {
    public Observation(PlanDesignInputs inputs, boolean coversElements) {
      this(inputs, coversElements, false);
    }
  }

  /// Checks coverage against the validated manifest in the same read that identifies its inputs.
  public static Observation observe(Path site, String planId, Set<String> names)
      throws IOException {
    return readManifest(
        manifestFile(site, planId),
        planId,
        (text, map) ->
            new Observation(
                fromManifest(text, map),
                !names.isEmpty() && names.equals(Set.copyOf((List<?>) map.get("elements")))));
  }

  public static Observation observe(WorldFormat world, String planId, Set<String> names)
      throws IOException {
    var metadata = WorldPlan.metadata(world, planId);
    var elements = (List<?>) Objects.requireNonNull(metadata.fields().get("elements"));
    String prefix = metadata.plan().historical() ? world.assembly() + "." : "";
    boolean covers =
        !names.isEmpty()
            && names.size() == elements.size()
            && elements.stream().allMatch(name -> names.contains(prefix + name));
    return new Observation(
        inputs(metadata.fingerprint(), metadata.fields()), covers, metadata.plan().historical());
  }

  private static SitePath.@Nullable Observation manifestFile(Path site, String planId)
      throws IOException {
    if (!planId.matches("p-[0-9a-f]{16}")) throw new IOException("Invalid plan ID.");
    var path = Path.of(".ae", "plans", planId, "manifest.json");
    return SitePath.observe(site, path);
  }

  private static <T> T readManifest(
      SitePath.@Nullable Observation file, String planId, BiFunction<String, Map<?, ?>, T> decode)
      throws IOException {
    if (file == null) throw new IOException("The plan manifest is missing.");
    return file.read(input -> {
      var text = ArtifactJson.read(input, PlanInspection.MAX_MANIFEST_BYTES);
      if (!(ArtifactJson.parse(text) instanceof Map<?, ?> map)
          || !planId.equals(map.get("plan_id")))
        throw new IOException("The plan manifest does not identify the saved plan.");
      return decode.apply(text, map);
    });
  }

  static PlanDesignInputs fromManifest(String text, Map<?, ?> map) {
    PlanManifestSchema.validate(map);
    return inputs(fingerprint(text), map);
  }

  static PlanDesignInputs inputs(String fingerprint, Map<?, ?> map) {
    List<String> data =
        map.get("data_files") instanceof List<?> paths
            ? paths.stream().map(String.class::cast).toList()
            : List.of();
    return new PlanDesignInputs(fingerprint, data);
  }

  private static String fingerprint(String text) {
    return ArtifactSha256.fingerprint(text.getBytes(StandardCharsets.UTF_8));
  }
}
