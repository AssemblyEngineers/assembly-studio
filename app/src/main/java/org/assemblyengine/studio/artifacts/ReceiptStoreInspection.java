package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/// Inspects recorded store relationships, not the index, server, or world.
public final class ReceiptStoreInspection {
  /// The most records of a site that Studio reads.
  public static final int MAX_RECORDS = 10_000;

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
      @Nullable String rollsBack,
      @Nullable String tooLarge,
      @Nullable String assembly,
      @Nullable String aeVersion) {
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
        @Nullable String rollsBack,
        @Nullable String tooLarge) {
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
          tooLarge,
          null,
          null);
    }

    /// A world rollback can reverse a completed apply without rewriting its saved record.
    Receipt reversed() {
      return new Receipt(
          id,
          kind,
          "rolled_back",
          planId,
          server,
          dimension,
          stage,
          liveReviewPresent,
          hasRequest,
          hasIndex,
          rollsBack,
          tooLarge,
          assembly,
          aeVersion);
    }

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
        @Nullable String rollsBack) {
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
    private final ArtifactScope scope;
    private final Map<String, IndexReceipt> receipts;

    private AcceptedReceipts(ArtifactScope scope, Map<String, IndexReceipt> receipts) {
      this.scope = scope;
      this.receipts = Map.copyOf(receipts);
    }

    public Path site() {
      return scope.root();
    }

    ArtifactScope scope() {
      return scope;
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
    private final @Nullable AcceptedReceipts acceptedReceipts;

    private Result(
        Status status,
        String reason,
        List<Receipt> receipts,
        boolean pendingIndex,
        @Nullable AcceptedReceipts acceptedReceipts) {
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
    public @Nullable String rollbackStoreProblem() {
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

    /// A world keeps the original apply bytes after rollback. Only validated history can say
    /// whether the selected record still represents a completed apply.
    public ReceiptInspection.@Nullable RecordedStatus effectiveStatus(String id) {
      for (var receipt : receipts)
        if (receipt.id().equals(id))
          return new ReceiptInspection.RecordedStatus(receipt.kind(), receipt.state());
      return null;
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

  private record Inspection(Result result, @Nullable ReceiptStoreRelationships relationships) {}

  private ReceiptStoreInspection() {}

  /// A known result without a receipt means no active apply changed the element.
  public record AppliedLookup(@Nullable Receipt receipt, boolean known) {}

  /// Background only. A plan can list an element without changing it, and a staged apply may have
  /// written only some of its cells. Join the verified request to the validated plan.
  public static AppliedLookup appliedReceipt(Path site, String element) {
    return appliedReceipt(ArtifactScope.site(site), element);
  }

  public static AppliedLookup appliedReceipt(WorldFormat world, String element) {
    String assembly = world.assembly();
    if (PlanManifestSchema.elementName(element, null)) element = assembly + "." + element;
    if (!PlanManifestSchema.elementName(element, assembly)) return new AppliedLookup(null, false);
    return appliedReceipt(ArtifactScope.world(world), element);
  }

  private static AppliedLookup appliedReceipt(ArtifactScope scope, String element) {
    var inspection = inspectStore(scope, RecordLimits.DEFAULT);
    if (inspection.relationships() == null || inspection.result().pendingIndex())
      return new AppliedLookup(null, false);
    try {
      var result = inspection.relationships().appliedReceipt(scope, element);
      scope.checkCurrent();
      return result;
    } catch (IOException | Failure | IllegalArgumentException | SecurityException changed) {
      return new AppliedLookup(null, false);
    }
  }

  public static Result inspect(@Nullable Path site) {
    return inspect(site, RecordLimits.DEFAULT);
  }

  public static Result inspect(WorldFormat world) {
    return inspect(world, RecordLimits.DEFAULT);
  }

  static Result inspect(WorldFormat world, RecordLimits limits) {
    return inspectStore(ArtifactScope.world(world), limits).result();
  }

  static Result inspect(@Nullable Path site, RecordLimits limits) {
    if (site == null) return failure(Status.REFUSED, "Invalid site").result();
    return inspectStore(ArtifactScope.site(site), limits).result();
  }

  private static Inspection inspectStore(ArtifactScope scope, RecordLimits limits) {
    Path dir = scope.receipts();
    try {
      scope.checkCurrent();
      ReceiptStoreFiles.checkStorePath(scope.root(), dir);
      boolean pending = ReceiptStoreFiles.pendingIndex(scope);
      if (Files.notExists(dir, LinkOption.NOFOLLOW_LINKS)) {
        if (scope.importedReceipts() > 0)
          throw new Failure(Status.MALFORMED, "Missing imported receipts");
        scope.checkCurrent();
        return absent(scope, pending);
      }
      var directories = ReceiptStoreFiles.receiptDirectories(dir);
      if (directories.size() < scope.importedReceipts())
        throw new Failure(Status.MALFORMED, "Missing imported receipts");
      var entries = decodeEntries(directories, limits, scope.format());
      scope.checkCurrent();
      return recorded(scope, pending, ReceiptStoreRelationships.validate(entries));
    } catch (Failure e) {
      // A Failure is always raised with its reason.
      return failure(e.status, Objects.requireNonNull(e.getMessage()));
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
      List<Path> directories, RecordLimits limits, @Nullable WorldFormat format)
      throws IOException, Failure {
    var entries = new TreeMap<String, ReceiptStoreEntry>();
    // Cells of rolled back Applies, for the rollback that comes after each of them.
    var held = new HeldCells(limits);
    int sequence = 0;
    // Check publication and identity in sequence so a later gap cannot hide an earlier fault.
    try (var reads = new ReadAhead(directories, limits, format)) {
      for (Path directory : directories) {
        String id = directory.getFileName().toString();
        if (!id.equals(ReceiptStoreFiles.sequenceId(++sequence)))
          throw new Failure(Status.MALFORMED, "Receipt sequence has a gap");
        var decoded = reads.next();
        var entry = decoded.entry();
        if (entry.receipt().kind().equals("rollback")) {
          // The receipt schema requires rolls_back of a rollback.
          String target = Objects.requireNonNull(entry.receipt().rollsBack());
          ReceiptStoreRelationships.checkRollback(
              entry, decoded.cells(), entries.get(target), held.remove(target));
        } else if (decoded.cells() != null) held.keep(id, decoded.cells());
        entries.put(id, entry);
      }
    }
    return entries;
  }

  /// The cells of Applies that wait for their rollbacks, up to a fixed number of cells and about
  /// that much memory in all, since Applies rolled back newest first are all waiting at once. An
  /// Apply that doesn't fit is read again when its rollback comes.
  static final class HeldCells {
    private final Map<String, RecordedCells> held = new HashMap<>();
    private final RecordLimits limits;
    private long cells;
    private long bytes;

    HeldCells(RecordLimits limits) {
      this.limits = limits;
    }

    void keep(String id, RecordedCells record) {
      if (cells + record.size() > limits.cells() || bytes + record.bytes() > limits.heldBytes())
        return;
      held.put(id, record);
      cells += record.size();
      bytes += record.bytes();
    }

    /// The cells held for this record, which are then let go, or null when they are not held.
    @Nullable RecordedCells remove(String id) {
      var record = held.remove(id);
      if (record != null) {
        cells -= record.size();
        bytes -= record.bytes();
      }
      return record;
    }
  }

  private record Decoded(ReceiptStoreEntry entry, @Nullable RecordedCells cells) {}

  /// Starts the name of each thread that reads records.
  static final String READER = "studio-receipt-reader-";

  /// Decodes a few records at once, since each holds every cell of its change and a store holds
  /// every change. It reads no further ahead than that, so few records' cells are held.
  private static final class ReadAhead implements AutoCloseable {
    private static final int THREADS =
        Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 1, 4);

    private final Iterator<Path> remaining;
    private final @Nullable WorldFormat format;
    private final RecordLimits limits;
    private final Deque<Future<Decoded>> reading = new ArrayDeque<>();
    private final ExecutorService readers =
        Executors.newFixedThreadPool(
            THREADS, Thread.ofPlatform().name(READER, 0).daemon().factory());

    ReadAhead(List<Path> directories, RecordLimits limits, @Nullable WorldFormat format) {
      this.format = format;
      remaining = directories.iterator();
      this.limits = limits;
    }

    /// The next record in sequence, or what reading it failed with.
    Decoded next() throws IOException, Failure {
      while (reading.size() < THREADS && remaining.hasNext()) {
        Path directory = remaining.next();
        reading.add(readers.submit(() -> decode(directory)));
      }
      try {
        return reading.remove().get();
      } catch (InterruptedException stopped) {
        Thread.currentThread().interrupt();
        throw new InterruptedIOException("Reading the receipts was stopped");
      } catch (ExecutionException failed) {
        // A task that failed always has its cause.
        switch (Objects.requireNonNull(failed.getCause())) {
          case IOException cause -> throw cause;
          case Failure cause -> throw cause;
          case RuntimeException cause -> throw cause;
          case Error cause -> throw cause;
          default -> throw new IllegalStateException(failed);
        }
      }
    }

    private Decoded decode(Path directory) throws IOException, Failure {
      var kept = new ReceiptStoreEntry.Kept();
      var entry =
          ReceiptStoreEntry.decode(
              directory.getFileName().toString(),
              ReceiptStoreFiles.entryFiles(directory),
              limits,
              kept,
              format);
      return new Decoded(entry, kept.cells);
    }

    @Override
    public void close() {
      // Interrupting a reader stops its read.
      readers.shutdownNow();
    }
  }

  private static Inspection recorded(
      ArtifactScope scope, boolean pending, ReceiptStoreRelationships relationships) {
    var summaries = new ArrayList<Receipt>();
    var indexReceipts = new TreeMap<String, IndexReceipt>();
    for (var entry : relationships.entries()) {
      var receipt = relationships.effectiveReceipt(entry.receipt());
      summaries.add(receipt);
      indexReceipts.put(receipt.id(), entry.indexReceipt());
    }
    return new Inspection(
        new Result(
            Status.RECORDED,
            "Receipt links checked. This does not confirm the ownership index or what changed in the world.",
            summaries,
            pending,
            new AcceptedReceipts(scope, indexReceipts)),
        relationships);
  }

  private static Inspection absent(ArtifactScope scope, boolean pending) {
    return new Inspection(
        new Result(
            Status.ABSENT,
            "Receipts folder absent",
            List.of(),
            pending,
            new AcceptedReceipts(scope, Map.of())),
        null);
  }

  private static Inspection failure(Status status, String reason) {
    return new Inspection(new Result(status, reason, List.of(), false, null), null);
  }
}
