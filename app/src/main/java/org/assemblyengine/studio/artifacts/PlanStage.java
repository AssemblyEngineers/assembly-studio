package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Failure;

/// A staged apply must name exactly the consecutive units of its stage. Recheck the original
/// fingerprints when streaming the order a second time, since stages.json follows order.json.
final class PlanStage {
  private record Range(int first, int count) {}

  private PlanStage() {}

  static boolean matches(WorldPlan plan, PlanInspection.Result result, ReceiptStoreEntry entry)
      throws IOException, Failure {
    var manifest = Objects.requireNonNull(result.manifest());
    var stage = entry.receipt().stage();
    if (stage.isEmpty()) return manifest.staging().isEmpty();
    if (manifest.staging().isEmpty()
        || stage.getAsLong() >= manifest.staging().orElseThrow().stageCount()) return false;
    var request = entry.request();
    if (request == null) return false;
    var limits = PlanLimits.DEFAULT;
    var bytes = limits.document(plan.manifest(), "manifest.json");
    if (!ArtifactSha256.fingerprint(bytes).equals(result.version())) return false;
    // The preceding full inspection validated the schema and stage counts for these exact bytes.
    var fields =
        (Map<?, ?>)
            Objects.requireNonNull(
                ArtifactJson.parse(ArtifactJson.decode(bytes, limits.documentBytes())));
    var files = (Map<?, ?>) Objects.requireNonNull(fields.get("files"));
    Path directory = Objects.requireNonNull(plan.manifest().getParent());
    var stages = limits.document(directory.resolve("stages.json"), "stages.json");
    if (!ArtifactSha256.fingerprint(stages).equals(files.get("stages.json"))) return false;
    var range = range(stages, (int) stage.getAsLong());
    if (range.count() != request.units()) return false;
    return matchesOrder(
        directory.resolve("order.json"),
        ReceiptSchema.required(files, "order.json"),
        range,
        request.recordedCells());
  }

  private static Range range(byte[] bytes, int stage) throws IOException {
    var fields =
        (Map<?, ?>)
            Objects.requireNonNull(
                ArtifactJson.parse(ArtifactJson.decode(bytes, PlanLimits.DEFAULT.documentBytes())));
    var counts = (List<?>) Objects.requireNonNull(fields.get("stages"));
    int first = 0;
    for (int i = 0; i < stage; i++) first += ((Long) counts.get(i)).intValue();
    return new Range(first, ((Long) counts.get(stage)).intValue());
  }

  private static boolean matchesOrder(
      Path file, String fingerprint, Range range, RecordedCells cells) throws IOException {
    var limits = PlanLimits.DEFAULT;
    var digest = ArtifactSha256.newDigest();
    int[] unit = {0};
    try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      var stream =
          new PlanJsonStream(
              input, digest, "order.json", limits.planBytes(), limits.documentBytes());
      stream.expect("{\"units\":");
      stream.array(() -> {
        int relative = unit[0]++ - range.first();
        var positions = PlanCompanionSchema.unit(stream.value());
        if (relative >= 0 && relative < range.count() && !cells.matchesUnit(relative, positions))
          throw new IllegalArgumentException("Request does not match the staged order");
      });
      stream.expect("}");
      stream.end();
    }
    return unit[0] >= range.first() + range.count()
        && fingerprint.equals(ArtifactSha256.finishFingerprint(digest));
  }
}
