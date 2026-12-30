package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import org.jspecify.annotations.Nullable;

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

  public record Result<T>(@Nullable T metadata, @Nullable String refusal) {
    public boolean available() {
      return metadata != null;
    }
  }

  private MutationArtifactInspection() {}

  public static Result<Plan> plan(Path site, String id) {
    return plan(site, null, id);
  }

  public static Result<Plan> plan(WorldFormat world, String id) {
    return plan(world.root(), world, id);
  }

  private static Result<Plan> plan(Path site, @Nullable WorldFormat world, String id) {
    var inspected =
        world == null ? PlanInspection.inspect(site, id) : PlanInspection.inspect(world, id);
    if (inspected.manifest() != null && inspected.manifest().historical())
      return refused("This plan was imported. Create a new plan for this assembly.");
    if (inspected.status() != PlanInspection.Status.UNVERIFIED)
      return refused("Plan inspection failed");
    Path dir =
        site.toAbsolutePath()
            .normalize()
            .resolve(world == null ? ".ae/plans" : ".ae-world/plans")
            .resolve(id);
    try {
      var limits = PlanLimits.DEFAULT;
      var text = ArtifactJson.read(dir.resolve("manifest.json"), limits.documentBytes());
      Map<?, ?> manifest = object(ArtifactJson.parse(text));
      PlanManifestSchema.validate(manifest, world);
      if (!id.equals(manifest.get("plan_id"))) return refused("Plan identity changed");
      var plan = world == null ? null : WorldPlan.resolve(world, id);
      if (world != null && !matchesInspection(plan, text, inspected))
        return refused("Plan inspection changed");
      if (PlanDirectoryInspection.inspectContents(dir, manifest, null, limits, plan)
          instanceof PlanDirectoryInspection.Failure) return refused("Plan inspection changed");
      // PlanManifestSchema holds the manifest to the members read from here on.
      Map<?, ?> files = Objects.requireNonNull((Map<?, ?>) manifest.get("files"));
      List<Long> stages = List.of();
      if (files.containsKey("stages.json")) {
        byte[] bytes = readBytes(dir.resolve("stages.json"), limits.documentBytes());
        if (!fingerprint(bytes).equals(files.get("stages.json")))
          return refused("Plan stages changed");
        Object value = ArtifactJson.parse(ArtifactJson.decode(bytes, limits.documentBytes()));
        PlanCompanionSchema.stages(value);
        stages =
            ((List<?>) Objects.requireNonNull(object(value).get("stages")))
                .stream().map(Long.class::cast).toList();
      }
      // The order lists each written and cleared cell once, which the inspection checked.
      // A plan inspected without a change listener has its cells counted.
      var tally = Objects.requireNonNull(inspected.cells().tally());
      long writes = tally.writes(), clears = tally.clears();
      long cells = writes + clears;
      return new Result<>(
          new Plan(
              ReceiptSchema.required(manifest, "dimension"),
              cells,
              stages,
              (Boolean) Objects.requireNonNull(manifest.get("blocking")),
              files.containsKey("stages.json"),
              Objects.requireNonNull(inspected.manifest()).provenance().snapshot(),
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

  private static boolean matchesInspection(
      @Nullable WorldPlan plan, String text, PlanInspection.Result inspected) {
    return plan != null
        && !plan.historical()
        && fingerprint(text.getBytes(StandardCharsets.UTF_8)).equals(inspected.version());
  }

  public static Result<Receipt> receipt(Path site, String id) {
    return receipt(ArtifactScope.site(site), id);
  }

  public static Result<Receipt> receipt(WorldFormat world, String id) {
    return receipt(ArtifactScope.world(world), id);
  }

  private static Result<Receipt> receipt(ArtifactScope scope, String id) {
    var read = ReceiptInspection.read(scope, id, true, RecordLimits.DEFAULT);
    var inspected = read.result();
    if (inspected.status() != ReceiptInspection.Status.UNVERIFIED)
      return refused(inspected.reason());
    // An unverified receipt was read, header and all, and ReceiptSchema accepted it.
    var receipt = Objects.requireNonNull(read.header()).members();
    var request = read.request();
    // Full receipt inspection checked that there was no request file without a fingerprint.
    String dimension =
        request != null ? request.dimension() : ReceiptSchema.required(receipt, "dimension");
    var cells = OptionalLong.of(request != null ? request.cells() : 0);
    Path review = scope.receipts().resolve(id).resolve("review.json");
    if (Files.isSymbolicLink(review)) return refused("Symbolic link in receipt review");
    boolean present = Files.exists(review, LinkOption.NOFOLLOW_LINKS);
    OptionalLong stage =
        receipt.containsKey("stage")
            ? OptionalLong.of((Long) receipt.get("stage"))
            : OptionalLong.empty();
    var clears = Objects.requireNonNull(inspected.receipt()).clears();
    return new Result<>(
        new Receipt(
            ReceiptSchema.required(receipt, "kind"),
            ReceiptSchema.required(receipt, "state"),
            ReceiptSchema.required(receipt, "server"),
            ReceiptSchema.required(receipt, "plan_id"),
            dimension,
            cells,
            clears == null ? OptionalLong.empty() : OptionalLong.of(clears),
            stage,
            present),
        null);
  }

  private static Map<?, ?> object(@Nullable Object value) {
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
