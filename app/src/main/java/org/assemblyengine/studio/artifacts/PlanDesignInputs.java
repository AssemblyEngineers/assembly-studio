package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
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

  /// Reads only the manifest. A successful command does not make its output immune to a disk change
  /// before Studio reads it.
  public static PlanDesignInputs read(Path site, String planId) throws IOException {
    return readManifest(manifestFile(site, planId), planId);
  }

  /// Rechecks the selected plan folder and manifest when loading a saved render.
  public static PlanDesignInputs readManifest(SitePath.@Nullable Observation file, String planId)
      throws IOException {
    return readManifest(file, planId, PlanDesignInputs::fromManifest);
  }

  public record Observation(PlanDesignInputs inputs, boolean coversElements) {}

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
    List<String> data =
        map.get("data_files") instanceof List<?> paths
            ? paths.stream().map(String.class::cast).toList()
            : List.of();
    return new PlanDesignInputs(fingerprint(text), data);
  }

  private static String fingerprint(String text) {
    return ArtifactSha256.fingerprint(text.getBytes(StandardCharsets.UTF_8));
  }
}
