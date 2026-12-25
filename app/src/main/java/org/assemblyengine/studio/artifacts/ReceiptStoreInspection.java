package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/// Inspects recorded store relationships, not the index, server, or world.
public final class ReceiptStoreInspection {
  public enum Status {
    ABSENT,
    RECORDED,
    PARTIAL,
    MALFORMED,
    UNSUPPORTED,
    REFUSED,
    UNREADABLE
  }

  public record Receipt(
      String id,
      String kind,
      String state,
      String planId,
      String server,
      String dimension,
      OptionalLong stage,
      boolean liveReviewPresent,
      boolean hasRequest,
      boolean hasIndex,
      String rollsBack,
      String tooLarge) {
    /// A record that was read whole.
    public Receipt(
        String id,
        String kind,
        String state,
        String planId,
        String server,
        String dimension,
        OptionalLong stage,
        boolean liveReviewPresent,
        boolean hasRequest,
        boolean hasIndex,
        String rollsBack) {
      this(
          id,
          kind,
          state,
          planId,
          server,
          dimension,
          stage,
          liveReviewPresent,
          hasRequest,
          hasIndex,
          rollsBack,
          null);
    }

    public boolean needsReconciliation() {
      return !hasIndex && (state.equals("prepared") || state.equals("done"));
    }
  }

  public record IndexReceipt(String id, String kind, String state, Optional<String> indexAfter) {}

  /// Evidence from a complete bounded inspection, not an assertion about the index or freshness.
  public static final class AcceptedReceipts {
    private final Path site;
    private final Map<String, IndexReceipt> receipts;

    private AcceptedReceipts(Path site, Map<String, IndexReceipt> receipts) {
      this.site = site;
      this.receipts = Map.copyOf(receipts);
    }

    public Path site() {
      return site;
    }

    public Map<String, IndexReceipt> receipts() {
      return receipts;
    }
  }

  public static final class Result {
    private final Status status;
    private final String reason;
    private final List<Receipt> receipts;
    private final boolean pendingIndex;
    private final AcceptedReceipts acceptedReceipts;

    private Result(
        Status status,
        String reason,
        List<Receipt> receipts,
        boolean pendingIndex,
        AcceptedReceipts acceptedReceipts) {
      this.status = status;
      this.reason = reason;
      this.receipts = List.copyOf(receipts);
      this.pendingIndex = pendingIndex;
      this.acceptedReceipts = acceptedReceipts;
    }

    public Status status() {
      return status;
    }

    public String reason() {
      return reason;
    }

    /// Why the store cannot support rollback, or null for a recorded store. This says nothing about
    /// the selected receipt, pending work, or the scope of a particular command.
    public String rollbackStoreProblem() {
      return switch (status) {
        case RECORDED -> null;
        case ABSENT -> "The receipts folder is missing.";
        // The engine writes a receipt's files one at a time, so a missing one may still be on its
        // way. Studio can't tell a running command from one that stopped.
        case PARTIAL ->
            "Roll back is unavailable. "
                + reason
                + ". A command may still be writing it. Wait for it to finish, or choose Inspect"
                + " saved command results if it stopped.";
        default -> "Roll back is unavailable. " + reason + ".";
      };
    }

    public List<Receipt> receipts() {
      return receipts;
    }

    public boolean pendingIndex() {
      return pendingIndex;
    }

    public Optional<AcceptedReceipts> acceptedReceipts() {
      return Optional.ofNullable(acceptedReceipts);
    }

    public List<Receipt> reconciliation() {
      return receipts.stream().filter(Receipt::needsReconciliation).toList();
    }

    public List<Receipt> completedApplies() {
      return receipts.stream()
          .filter(receipt -> receipt.kind().equals("apply") && receipt.state().equals("done"))
          .toList();
    }

    /// A prepared rollback already claims its Apply. The final review also checks the operation's
    /// scope, pending work and ownership index.
    public Set<String> rollbackCandidates() {
      var claimed =
          receipts.stream()
              .filter(receipt -> receipt.rollsBack() != null && !receipt.state().equals("failed"))
              .map(Receipt::rollsBack)
              .collect(Collectors.toSet());
      return completedApplies().stream()
          // Studio can't show what such a rollback would do.
          .filter(receipt -> receipt.tooLarge() == null)
          .map(Receipt::id)
          .filter(id -> !claimed.contains(id))
          .collect(Collectors.toUnmodifiableSet());
    }

    /// Recorded candidates may change during Engine reconciliation and subsequent stages.
    public List<Receipt> stagedCandidates(String planId) {
      return receipts.stream()
          .filter(r ->
              r.kind().equals("apply")
                  && r.state().equals("done")
                  && r.planId().equals(planId)
                  && r.stage().isPresent())
          .sorted(Comparator.comparingLong((Receipt r) -> r.stage().orElseThrow()).reversed())
          .toList();
    }
  }

  static final class Failure extends Exception {
    private final Status status;

    Failure(Status status, String reason) {
      super(reason);
      this.status = status;
    }
  }

  private record Inspection(Result result, ReceiptStoreRelationships relationships) {}

  private ReceiptStoreInspection() {}

  /// A known result without a receipt means no active apply changed the element.
  public record AppliedLookup(Receipt receipt, boolean known) {}

  /// Background only. A plan can list an element without changing it, and a staged apply may have
  /// written only some of its cells. Join the verified request to the validated plan.
  public static AppliedLookup appliedReceipt(Path site, String element) {
    var inspection = inspectStore(site, RecordLimits.DEFAULT);
    if (inspection.relationships() == null || inspection.result().pendingIndex())
      return new AppliedLookup(null, false);
    try {
      return inspection.relationships().appliedReceipt(site, element);
    } catch (IOException | Failure | IllegalArgumentException | SecurityException changed) {
      return new AppliedLookup(null, false);
    }
  }

  public static Result inspect(Path site) {
    return inspect(site, RecordLimits.DEFAULT);
  }

  static Result inspect(Path site, RecordLimits limits) {
    return inspectStore(site, limits).result();
  }

  private static Inspection inspectStore(Path site, RecordLimits limits) {
    if (site == null) return failure(Status.REFUSED, "Invalid site");
    Path root = site.toAbsolutePath().normalize();
    Path dir = root.resolve("receipts");
    try {
      ReceiptStoreFiles.checkStorePath(root, dir);
      boolean pending = ReceiptStoreFiles.pendingIndex(root);
      if (Files.notExists(dir, LinkOption.NOFOLLOW_LINKS)) return absent(root, pending);
      var entries = decodeEntries(ReceiptStoreFiles.receiptDirectories(dir), limits);
      return recorded(root, pending, ReceiptStoreRelationships.validate(entries));
    } catch (Failure e) {
      return failure(e.status, e.getMessage());
    } catch (ReceiptSchema.Unsupported | ReceiptRequestSchema.Unsupported e) {
      return failure(Status.UNSUPPORTED, "Unsupported receipt data");
    } catch (ArtifactJson.LimitException e) {
      return failure(Status.REFUSED, "Receipts folder exceeds inspection limit");
    } catch (IllegalArgumentException | CharacterCodingException | PlanJsonStream.Mismatch e) {
      return failure(Status.MALFORMED, "Malformed receipts folder");
    } catch (IOException | SecurityException | DirectoryIteratorException e) {
      return failure(Status.UNREADABLE, "Cannot read the receipts folder");
    }
  }

  private static NavigableMap<String, ReceiptStoreEntry> decodeEntries(
      List<Path> directories, RecordLimits limits) throws IOException, Failure {
    var entries = new TreeMap<String, ReceiptStoreEntry>();
    // Cells of rolled back Applies, until the rollback after them has been checked against them.
    var held = new HashMap<String, RecordedCells>();
    var contents = RecordedCells.contents();
    int sequence = 0;
    // Check publication and identity in sequence so a later gap cannot hide an earlier fault.
    for (Path directory : directories) {
      if (Thread.currentThread().isInterrupted())
        throw new InterruptedIOException("Reading the receipts was stopped");
      String id = directory.getFileName().toString();
      if (!id.equals(String.format(Locale.ROOT, "r-%012d", ++sequence)))
        throw new Failure(Status.MALFORMED, "Receipt sequence has a gap");
      var kept = new ReceiptStoreEntry.Kept();
      var entry =
          ReceiptStoreEntry.decode(
              id, ReceiptStoreFiles.entryFiles(directory), limits, contents, kept);
      if (entry.receipt().kind().equals("rollback")) {
        String target = entry.receipt().rollsBack();
        ReceiptStoreRelationships.checkRollback(
            entry, kept.cells, entries.get(target), held.remove(target), contents);
      } else if (kept.cells != null) held.put(id, kept.cells);
      // Contents are only compared between cells that are held together.
      if (held.isEmpty()) contents.clear();
      entries.put(id, entry);
    }
    return entries;
  }

  private static Inspection recorded(
      Path root, boolean pending, ReceiptStoreRelationships relationships) {
    var summaries = new ArrayList<Receipt>();
    var indexReceipts = new TreeMap<String, IndexReceipt>();
    for (var entry : relationships.entries()) {
      var receipt = entry.receipt();
      summaries.add(receipt);
      indexReceipts.put(receipt.id(), entry.indexReceipt());
    }
    return new Inspection(
        new Result(
            Status.RECORDED,
            "Receipt links checked. This does not confirm the ownership index or what changed in the world.",
            summaries,
            pending,
            new AcceptedReceipts(root, indexReceipts)),
        relationships);
  }

  private static Inspection absent(Path root, boolean pending) {
    return new Inspection(
        new Result(
            Status.ABSENT,
            "Receipts folder absent",
            List.of(),
            pending,
            new AcceptedReceipts(root, Map.of())),
        null);
  }

  private static Inspection failure(Status status, String reason) {
    return new Inspection(new Result(status, reason, List.of(), false, null), null);
  }
}
