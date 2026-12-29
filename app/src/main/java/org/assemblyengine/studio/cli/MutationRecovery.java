package org.assemblyengine.studio.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.assemblyengine.studio.artifacts.RecordLimits;
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.jspecify.annotations.Nullable;

/// Historical claims for a stopped mutation whose result could not be established. The capture
/// status stays fixed even if Studio only confirmed exit later.
public record MutationRecovery(
    UUID invocationId,
    String siteKey,
    Instant observedAt,
    MutationReview.Mode mode,
    String server,
    String plan,
    @Nullable String reviewedReceipt,
    @Nullable String reportedReceipt,
    MutationOutcome.Status capturedStatus,
    List<Stage> stages) {
  // A captured event stream can contain at most this many validated stage lines. A stage holds a
  // number of cells the builder chose, so their count follows the cells.
  static final int MAX_STAGES = RecordLimits.DEFAULT.stages();

  public record Stage(long index, String receipt, @Nullable String reverses, long cells) {
    public Stage {
      if (index < 0
          || index > Integer.MAX_VALUE
          || cells < 0
          || !isReceipt(receipt)
          || (reverses != null && !isReceipt(reverses)))
        throw new IllegalArgumentException("Invalid saved stage");
    }
  }

  public MutationRecovery {
    Objects.requireNonNull(invocationId);
    observedAt = Instant.ofEpochMilli(observedAt.toEpochMilli());
    Objects.requireNonNull(mode);
    Objects.requireNonNull(capturedStatus);
    stages = List.copyOf(stages);
    if (!siteKey.matches("[0-9a-f]{64}")
        || !ServerConfiguration.validName(server)
        || !plan.matches("p-[0-9a-f]{16}"))
      throw new IllegalArgumentException("Invalid saved mutation identity");
    validateReport(mode, reviewedReceipt, reportedReceipt, capturedStatus, stages);
  }

  private static void validateReport(
      MutationReview.Mode mode,
      @Nullable String reviewedReceipt,
      @Nullable String reportedReceipt,
      MutationOutcome.Status status,
      List<Stage> stages) {
    boolean apply = mode == MutationReview.Mode.APPLY;
    if ((apply ? reviewedReceipt != null : !isReceipt(reviewedReceipt))
        || (reportedReceipt != null && (!isReceipt(reportedReceipt) || !stages.isEmpty()))
        || (mode == MutationReview.Mode.ROLLBACK && !stages.isEmpty())
        || stages.size() > MAX_STAGES
        || status == MutationOutcome.Status.REVIEW_REFUSED
        || status == MutationOutcome.Status.STARTUP_FAILURE
        || (status == MutationOutcome.Status.REPORTED_REFUSAL && stages.isEmpty()))
      throw new IllegalArgumentException("Invalid saved mutation report");
    validateStagePrefix(stages, apply);
  }

  private static void validateStagePrefix(List<Stage> stages, boolean apply) {
    var receipts = new HashSet<String>();
    var originals = new HashSet<String>();
    long previous = apply ? -1 : Long.MAX_VALUE;
    for (var stage : stages) {
      if ((apply ? stage.index() <= previous : stage.index() >= previous)
          || !receipts.add(stage.receipt())
          || (apply
              ? stage.reverses() != null
              : stage.reverses() == null || !originals.add(stage.reverses())))
        throw new IllegalArgumentException("Invalid saved stage order or identity");
      previous = stage.index();
    }
  }

  private static boolean isReceipt(@Nullable String id) {
    return id != null && id.matches("r-[0-9]{12}");
  }

  static boolean uncertain(MutationOutcome.Result outcome, MutationEvidence.Result evidence) {
    return switch (outcome.status()) {
      case REVIEW_REFUSED, STARTUP_FAILURE -> false;
      case REPORTED_SUCCESS -> evidence.status() != MutationEvidence.Status.CONSISTENT;
      // A refusal after a stage leaves the outcome of the whole operation uncertain.
      // The status comes from the events that reported the refusal.
      case REPORTED_REFUSAL ->
          !Objects.requireNonNull(outcome.reportedEvents()).reportedStages().isEmpty();
      default -> true;
    };
  }

  static MutationRecovery from(
      Path canonicalSite, MutationReview review, MutationOutcome.Result outcome) {
    boolean apply = review.mode() == MutationReview.Mode.APPLY;
    var events = outcome.reportedEvents();
    var stages =
        events == null
            ? List.<Stage>of()
            : events.reportedStages().stream()
                .map(stage ->
                    new Stage(stage.stage(), stage.receiptId(), stage.rollsBack(), stage.cells()))
                .toList();
    var terminal = events == null ? null : events.reportedTerminal();
    return new MutationRecovery(
        UUID.randomUUID(),
        siteKey(canonicalSite),
        Instant.now(),
        review.mode(),
        review.server().name(),
        apply ? review.artifact() : review.receiptMetadata().orElseThrow().planId(),
        apply ? null : review.artifact(),
        terminal == null ? null : terminal.receiptId(),
        outcome.status(),
        stages);
  }

  /// Use the same resolved location as command ownership without storing a local path.
  static String siteKey(Path canonicalSite) {
    try {
      var sha = MessageDigest.getInstance("SHA-256");
      return HexFormat.of()
          .formatHex(
              sha.digest(
                  canonicalSite.toUri().toASCIIString().getBytes(StandardCharsets.US_ASCII)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }
}
