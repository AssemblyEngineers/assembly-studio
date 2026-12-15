package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;

/// Recorded metadata only. Neither result establishes freshness or store eligibility.
public final class MutationArtifactInspection {
  public record Plan(
      String dimension,
      long cells,
      List<Long> stageUnits,
      boolean blocking,
      boolean staged,
      String snapshot,
      long writes,
      long clears) {
    public Plan {
      stageUnits = List.copyOf(stageUnits);
    }
  }

  public record Receipt(
      String kind,
      String state,
      String originalServer,
      String planId,
      String dimension,
      OptionalLong cells,
      OptionalLong clearedCells,
      OptionalLong stage,
      boolean liveReviewPresent) {
    public boolean rejectsIndividualRollback() {
      return !kind.equals("apply") || !state.equals("done") || liveReviewPresent;
    }

    public boolean rejectsStagedRollback() {
      return !kind.equals("apply") || stage.isEmpty() || liveReviewPresent;
    }
  }

  public record Result<T>(T metadata, String refusal) {
    public boolean available() {
      return metadata != null;
    }
  }

  private MutationArtifactInspection() {}

  public static Result<Plan> plan(Path site, String id) {
    var inspected = PlanInspection.inspect(site, id);
    if (inspected.status() != PlanInspection.Status.UNVERIFIED)
      return refused("Plan inspection failed");
    Path dir = site.toAbsolutePath().normalize().resolve(".ae/plans").resolve(id);
    try {
      Map<?, ?> manifest = object(read(dir.resolve("manifest.json")));
      PlanManifestSchema.validate(manifest);
      if (!id.equals(manifest.get("plan_id"))) return refused("Plan identity changed");
      if (PlanDirectoryInspection.inspect(dir, manifest) != null)
        return refused("Plan inspection changed");
      Map<?, ?> files = (Map<?, ?>) manifest.get("files");
      byte[] orderBytes = readBytes(dir.resolve("order.json"), 1_048_576);
      if (!fingerprint(orderBytes).equals(files.get("order.json")))
        return refused("Plan order changed");
      Object order = ArtifactJson.parse(ArtifactJson.decode(orderBytes));
      PlanCompanionSchema.order(order);
      long cells = 0;
      for (Object unit : (List<?>) object(order).get("units")) cells += ((List<?>) unit).size();
      List<Long> stages = List.of();
      if (files.containsKey("stages.json")) {
        byte[] bytes = readBytes(dir.resolve("stages.json"), 1_048_576);
        if (!fingerprint(bytes).equals(files.get("stages.json")))
          return refused("Plan stages changed");
        Object value = ArtifactJson.parse(ArtifactJson.decode(bytes));
        PlanCompanionSchema.stages(value);
        stages = ((List<?>) object(value).get("stages")).stream().map(Long.class::cast).toList();
      }
      long writes = -1, clears = -1;
      if (inspected.cells().status() == PlanCells.Status.AVAILABLE) {
        writes = 0;
        clears = 0;
        for (var cell : inspected.cells().cells()) {
          if (cell.kind() == PlanCells.Kind.WRITE) writes++;
          else if (cell.kind() == PlanCells.Kind.CLEAR) clears++;
        }
      }
      return new Result<>(
          new Plan(
              (String) manifest.get("dimension"),
              cells,
              stages,
              (Boolean) manifest.get("blocking"),
              files.containsKey("stages.json"),
              inspected.manifest().provenance().snapshot(),
              writes,
              clears),
          null);
    } catch (IOException
        | IllegalArgumentException
        | SecurityException
        | java.nio.file.DirectoryIteratorException e) {
      return refused("Cannot inspect plan metadata");
    }
  }

  public static Result<Receipt> receipt(Path site, String id) {
    var inspected = ReceiptInspection.inspect(site, id);
    if (inspected.status() != ReceiptInspection.Status.UNVERIFIED)
      return refused(inspected.reason());
    Path dir = site.toAbsolutePath().normalize().resolve("receipts").resolve(id);
    try {
      Map<?, ?> receipt = object(read(dir.resolve("receipt.json")));
      ReceiptSchema.validate(receipt);
      if (!id.equals(receipt.get("receipt_id"))) return refused("Receipt identity changed");
      String dimension;
      OptionalLong cells;
      if (receipt.containsKey("request")) {
        byte[] bytes = readBytes(dir.resolve("request.json"), 1_048_576);
        if (!fingerprint(bytes).equals(receipt.get("request")))
          return refused("Receipt request changed");
        Map<?, ?> request = object(ArtifactJson.parse(ArtifactJson.decode(bytes)));
        ReceiptRequestSchema.validate(request);
        if (!(receipt.get("plan_id") + ":" + id).equals(request.get("key")))
          return refused("Receipt request identity changed");
        dimension = (String) request.get("dimension");
        long count = 0;
        for (Object unit : (List<?>) request.get("units")) count += ((List<?>) unit).size();
        cells = OptionalLong.of(count);
      } else {
        // Full receipt inspection checked that there was no request file without a fingerprint.
        dimension = (String) receipt.get("dimension");
        cells = OptionalLong.of(0);
      }
      Path review = dir.resolve("review.json");
      if (Files.isSymbolicLink(review)) return refused("Symbolic link in receipt review");
      boolean present = Files.exists(review, LinkOption.NOFOLLOW_LINKS);
      OptionalLong stage =
          receipt.containsKey("stage")
              ? OptionalLong.of((Long) receipt.get("stage"))
              : OptionalLong.empty();
      return new Result<>(
          new Receipt(
              (String) receipt.get("kind"),
              (String) receipt.get("state"),
              (String) receipt.get("server"),
              (String) receipt.get("plan_id"),
              dimension,
              cells,
              inspected.receipt().clears() == null
                  ? OptionalLong.empty()
                  : OptionalLong.of(inspected.receipt().clears()),
              stage,
              present),
          null);
    } catch (IOException
        | IllegalArgumentException
        | SecurityException
        | java.nio.file.DirectoryIteratorException e) {
      return refused("Cannot inspect receipt metadata");
    }
  }

  private static Object read(Path path) throws IOException {
    return ArtifactJson.parse(ArtifactJson.read(path));
  }

  private static Map<?, ?> object(Object value) {
    if (value instanceof Map<?, ?> map) return map;
    throw new IllegalArgumentException();
  }

  private static byte[] readBytes(Path path, int limit) throws IOException {
    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException();
    try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
      byte[] bytes = input.readNBytes(limit + 1);
      if (bytes.length > limit) throw new IOException();
      return bytes;
    }
  }

  private static String fingerprint(byte[] bytes) {
    try {
      return "sha256:"
          + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static <T> Result<T> refused(String reason) {
    return new Result<>(null, reason);
  }
}
