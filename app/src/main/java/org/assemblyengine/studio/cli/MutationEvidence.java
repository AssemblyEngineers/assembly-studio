package org.assemblyengine.studio.cli;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.LongStream;
import org.assemblyengine.studio.artifacts.OwnershipIndexInspection;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.assemblyengine.studio.artifacts.RecordLimits;
import org.assemblyengine.studio.contracts.RollbackLeft;
import org.assemblyengine.studio.serve.RollbackComparison.Receipt;
import org.jspecify.annotations.Nullable;

/** A frozen local observation, not proof of provenance, server identity, or world state. */
public final class MutationEvidence {
  // Each record is a folder of up to three files, and the index a file for each chunk.
  private static final int MAX_ENTRIES = 2 * RecordLimits.DEFAULT.indexFiles();
  private static final int MAX_EVENTS = RecordLimits.DEFAULT.stages();
  private static final long MAX_BYTES = RecordLimits.DEFAULT.siteBytes();

  public enum Status {
    CONSISTENT,
    MISMATCH,
    UNKNOWN
  }

  public record Match(String receiptId, Status status, String reason) {}

  /// Reversal bindings are all-or-nothing and retain the order of the completed report.
  public record Result(
      Instant observedAt,
      Status status,
      String reason,
      ReceiptStoreInspection.@Nullable Result store,
      OwnershipIndexInspection.@Nullable Result index,
      List<Match> events,
      List<String> newReceipts,
      List<String> changedReceipts,
      List<Receipt> reversals,
      Optional<ReceiptInspection.Blocked> blocked) {
    public Result(
        Instant observedAt,
        Status status,
        String reason,
        ReceiptStoreInspection.@Nullable Result store,
        OwnershipIndexInspection.@Nullable Result index,
        List<Match> events,
        List<String> newReceipts,
        List<String> changedReceipts) {
      this(
          observedAt,
          status,
          reason,
          store,
          index,
          events,
          newReceipts,
          changedReceipts,
          List.of());
    }

    public Result(
        Instant observedAt,
        Status status,
        String reason,
        ReceiptStoreInspection.@Nullable Result store,
        OwnershipIndexInspection.@Nullable Result index,
        List<Match> events,
        List<String> newReceipts,
        List<String> changedReceipts,
        List<Receipt> reversals) {
      this(
          observedAt,
          status,
          reason,
          store,
          index,
          events,
          newReceipts,
          changedReceipts,
          reversals,
          Optional.empty());
    }

    public Result {
      events = List.copyOf(events);
      newReceipts = List.copyOf(newReceipts);
      changedReceipts = List.copyOf(changedReceipts);
      reversals = List.copyOf(reversals);
      Objects.requireNonNull(blocked);
    }
  }

  private MutationEvidence() {}

  public static Result inspect(MutationReview review, MutationOutcome.Result outcome) {
    return inspect(review, outcome, () -> {});
  }

  public static Result unavailable() {
    return unknown(Instant.now(), "Local inspection failed");
  }

  // The hook makes an observed concurrent change reproducible in tests.
  static Result inspect(MutationReview review, MutationOutcome.Result outcome, Runnable hook) {
    Instant observed = Instant.now();
    if (review == null || outcome == null) return unknown(observed, "Command result is missing");
    try {
      var before = inventory(review);
      var saved = SavedReceipts.read(review);
      var reviewedFiles = review.receiptFileFingerprints();
      var changes = ReceiptChanges.between(reviewedFiles, before, review.recordFolder());
      var events = outcome.reportedEvents();
      if (events != null && events.reportedStages().size() > MAX_EVENTS)
        return unknown(observed, "Event inspection limit");
      var matches = matchEvents(review, saved, events, before);
      var blocked = blocked(review, events, changes);

      // Use both fingerprints to reject an observation assembled across a concurrent disk change.
      hook.run();
      if (!before.equals(inventory(review)))
        return unknown(observed, "Saved files changed while being read");

      var status = classify(review, outcome, saved.usable(), matches);
      var reversals =
          status == Status.CONSISTENT && review.mode() != MutationReview.Mode.APPLY
              ? reversalBindings(review, saved.store(), matches, changes, reviewedFiles, before)
              : List.<Receipt>of();
      return new Result(
          observed,
          status,
          reason(status),
          saved.store(),
          saved.index(),
          matches,
          changes.added(),
          changes.changed(),
          reversals,
          blocked);
    } catch (IOException | SecurityException | DirectoryIteratorException e) {
      return unknown(observed, "Could not read saved results within the file limits");
    }
  }

  // Only a record that this command wrote: it can also report on an earlier change.
  private static Optional<ReceiptInspection.Blocked> blocked(
      MutationReview review, MutationEvents.@Nullable Evidence events, ReceiptChanges changes) {
    if (review.mode() != MutationReview.Mode.APPLY
        || events == null
        || events.reportedTerminal() == null) return Optional.empty();
    for (var finding : events.reportedTerminal().findings()) {
      if (!"AE6007".equals(finding.code())
          || !"expectation_failed".equals(finding.cause())
          || finding.path() == null) continue;
      var id = finding.path().replaceFirst("^" + review.recordFolder() + "/", "");
      if (changes.added().contains(id) || changes.changed().contains(id))
        return review.format() == null
            ? ReceiptInspection.blocked(review.site(), id)
            : ReceiptInspection.blocked(Objects.requireNonNull(review.format()), id);
    }
    return Optional.empty();
  }

  private static List<Receipt> reversalBindings(
      MutationReview review,
      ReceiptStoreInspection.Result store,
      List<Match> matches,
      ReceiptChanges changes,
      Map<String, String> reviewedFiles,
      Map<String, String> inventory) {
    var candidates = newReversals(review, store, changes);
    if (candidates.size() != matches.size()) return List.of();
    var bindings = new ArrayList<Receipt>();
    for (var match : matches) {
      var reversal = candidates.remove(match.receiptId());
      if (reversal == null) return List.of();
      // The receipt schema requires rolls_back of a rollback.
      String original = Objects.requireNonNull(reversal.rollsBack());
      String originalRequest = requestPath(review, original);
      // The original receipt changes state on completion. Its request must keep the reviewed bytes.
      if (!Objects.equals(reviewedFiles.get(originalRequest), inventory.get(originalRequest)))
        return List.of();
      String fingerprint = inventory.get(requestPath(review, reversal.id()));
      if (reversal.hasRequest() != (fingerprint != null)) return List.of();
      bindings.add(
          new Receipt(
              reversal.id(),
              original,
              Optional.ofNullable(fingerprint).map(hash -> "sha256:" + hash)));
    }
    return List.copyOf(bindings);
  }

  private static Map<String, ReceiptStoreInspection.Receipt> newReversals(
      MutationReview review, ReceiptStoreInspection.Result store, ReceiptChanges changes) {
    var original = review.receiptMetadata().orElseThrow();
    var added = Set.copyOf(changes.added());
    // An extra reversal in the same scope would leave it unclear which receipts this run produced.
    return byId(
        store.receipts().stream()
            .filter(receipt -> added.contains(receipt.id()))
            .filter(receipt -> receipt.kind().equals("rollback"))
            .filter(receipt -> receipt.planId().equals(original.planId()))
            .filter(receipt -> receipt.server().equals(review.server().name()))
            .filter(receipt -> receipt.dimension().equals(original.dimension()))
            .toList());
  }

  private static String requestPath(MutationReview review, String receipt) {
    return Path.of(review.recordFolder(), receipt, "request.json").toString();
  }

  private record SavedReceipts(
      ReceiptStoreInspection.Result store, OwnershipIndexInspection.@Nullable Result index) {
    static SavedReceipts read(MutationReview review) {
      var site = review.site();
      var world = review.format();
      var store =
          world == null
              ? ReceiptStoreInspection.inspect(site)
              : ReceiptStoreInspection.inspect(world);
      var index =
          store
              .acceptedReceipts()
              .map(accepted -> OwnershipIndexInspection.inspect(site, accepted));
      return new SavedReceipts(store, index.orElse(null));
    }

    boolean usable() {
      return !store.pendingIndex()
          && store.reconciliation().isEmpty()
          && index != null
          && index.status() == OwnershipIndexInspection.Status.RECORDED;
    }
  }

  private record ReceiptChanges(List<String> added, List<String> changed) {
    static ReceiptChanges between(
        Map<String, String> before, Map<String, String> after, String records) {
      var baseline = receiptFiles(before, records);
      var current = receiptFiles(after, records);
      var added = current.keySet().stream().filter(id -> !baseline.containsKey(id)).toList();
      // A deleted receipt has changed too. Fingerprints still work when metadata is unreadable.
      var changed =
          baseline.entrySet().stream()
              .filter(entry -> !entry.getValue().equals(current.get(entry.getKey())))
              .map(Map.Entry::getKey)
              .toList();
      return new ReceiptChanges(added, changed);
    }
  }

  private static List<Match> matchEvents(
      MutationReview review,
      SavedReceipts saved,
      MutationEvents.@Nullable Evidence events,
      Map<String, String> files) {
    if (events == null) return List.of();
    var matcher =
        new ReceiptMatcher(
            review,
            byId(review.receiptStore().receipts()),
            byId(saved.store().receipts()),
            saved.usable(),
            files);
    var matches = new ArrayList<Match>();
    for (var stage : events.reportedStages())
      matches.add(
          matcher.match(
              new ReceiptEvent(
                  stage.receiptId(),
                  stage.rollsBack(),
                  stage.stage(),
                  stage.cells(),
                  stage.left().listed())));
    var terminal = events.reportedTerminal();
    if (terminal != null && terminal.receiptId() != null)
      matches.add(
          matcher.match(
              new ReceiptEvent(
                  terminal.receiptId(),
                  terminal.rollsBack(),
                  null,
                  terminal.cells(),
                  terminal.left().listed())));
    return matches;
  }

  private static Status classify(
      MutationReview review, MutationOutcome.Result outcome, boolean usable, List<Match> matches) {
    if (matches.stream().anyMatch(match -> match.status() == Status.MISMATCH))
      return Status.MISMATCH;
    var events = outcome.reportedEvents();
    if (usable
        && outcome.status() == MutationOutcome.Status.REPORTED_SUCCESS
        && events != null
        && events.status() == MutationEvents.Status.COMPLETE_SUCCESS
        && !matches.isEmpty()
        && matches.stream().allMatch(match -> match.status() == Status.CONSISTENT))
      return matchesScope(review, events) ? Status.CONSISTENT : Status.MISMATCH;
    return Status.UNKNOWN;
  }

  private static String reason(Status status) {
    return switch (status) {
      case CONSISTENT ->
          "The engine reported completion and its report matches the saved files. This does not prove the current world state or who created the files.";
      case MISMATCH ->
          "The engine report differs from the saved files. This does not prove the current world state or who created the files.";
      case UNKNOWN ->
          "Some saved results could not be read. They cannot prove the current world state or who created the files.";
    };
  }

  private static boolean matchesScope(MutationReview review, MutationEvents.Evidence events) {
    var stages = events.reportedStages();
    return switch (review.mode()) {
      case APPLY -> {
        var plan = review.planMetadata().orElseThrow();
        var scope =
            DryRunScope.of(plan, review.artifact(), review.server().name(), review.receiptStore());
        yield switch (scope) {
          case DryRunScope.Unstaged ignored -> stages.isEmpty();
          case DryRunScope.Staged staged ->
              stages.stream()
                  .map(MutationEvents.Stage::stage)
                  .toList()
                  .equals(LongStream.range(staged.pending(), staged.stages()).boxed().toList());
          case DryRunScope.Unknown ignored -> false;
        };
      }
      case ROLLBACK -> stages.isEmpty();
      case ROLLBACK_STAGED -> {
        var scope = review.rollbackScope().orElseThrow();
        yield scope.complete()
            && stages.stream()
                .map(MutationEvents.Stage::rollsBack)
                .toList()
                .equals(scope.stages().stream().map(RollbackScope.Stage::receipt).toList());
      }
    };
  }

  private record ReceiptEvent(
      String id,
      @Nullable String original,
      @Nullable Long stage,
      @Nullable Long cells,
      RollbackLeft left) {
    boolean agreesWithStage(ReceiptStoreInspection.@Nullable Receipt stagedApply) {
      return stage == null
          || (stagedApply != null
              && stagedApply.stage().isPresent()
              && stagedApply.stage().getAsLong() == stage);
    }
  }

  private record ReceiptExpectation(boolean apply, String plan, String server, String dimension) {
    static ReceiptExpectation of(MutationReview review) {
      if (review.mode() == MutationReview.Mode.APPLY)
        return new ReceiptExpectation(
            true,
            review.artifact(),
            review.server().name(),
            review.planMetadata().orElseThrow().dimension());
      var receipt = review.receiptMetadata().orElseThrow();
      return new ReceiptExpectation(
          false, receipt.planId(), review.server().name(), receipt.dimension());
    }

    boolean agreesWith(ReceiptStoreInspection.Receipt receipt, @Nullable String original) {
      return receipt.kind().equals(apply ? "apply" : "rollback")
          && receipt.state().equals("done")
          && receipt.hasIndex()
          && receipt.planId().equals(plan)
          && receipt.server().equals(server)
          && receipt.dimension().equals(dimension)
          && (apply || Objects.equals(original, receipt.rollsBack()));
    }
  }

  private record ReceiptMatcher(
      MutationReview review,
      Map<String, ReceiptStoreInspection.Receipt> baseline,
      Map<String, ReceiptStoreInspection.Receipt> current,
      boolean usable,
      Map<String, String> files) {
    Match match(ReceiptEvent event) {
      String id = event.id();
      if (!usable) return new Match(id, Status.UNKNOWN, "Store or index unavailable");
      var receipt = current.get(id);
      if (baseline.containsKey(id))
        return new Match(id, Status.MISMATCH, "Record existed before the run");
      if (receipt == null) return new Match(id, Status.MISMATCH, "Reported record is absent");
      var expected = ReceiptExpectation.of(review);
      if (!expected.agreesWith(receipt, event.original()))
        return new Match(id, Status.MISMATCH, "Record differs from the event or review");
      if (!review.matchesApproval(files, id))
        return new Match(
            id, Status.MISMATCH, "The saved inspection differs from the reviewed approval.");
      // A rollback record names what it reverses, and the event has just agreed with it.
      var original =
          expected.apply() ? null : current.get(Objects.requireNonNull(event.original()));
      if (!event.agreesWithStage(expected.apply() ? receipt : original))
        return new Match(id, Status.MISMATCH, "Stage differs from the recorded apply");
      if (!expected.apply() && !isReversed(original))
        return new Match(
            id, Status.MISMATCH, "Original apply is not recorded as rolled back and indexed");
      var world = review.format();
      if (world != null && !world.assembly().equals(receipt.assembly()))
        return new Match(id, Status.MISMATCH, "Record belongs to another assembly");
      var inspected =
          world == null
              ? ReceiptInspection.inspect(review.site(), id)
              : ReceiptInspection.inspect(world, id);
      if (inspected.receipt() == null)
        return new Match(
            id, Status.UNKNOWN, "Studio couldn’t read the request saved with this record.");
      return matchCellEvidence(event, receipt, inspected.receipt());
    }

    private static boolean isReversed(ReceiptStoreInspection.@Nullable Receipt original) {
      return original != null && original.state().equals("rolled_back") && original.hasIndex();
    }
  }

  private static Match matchCellEvidence(
      ReceiptEvent event,
      ReceiptStoreInspection.Receipt receipt,
      ReceiptInspection.Receipt inspected) {
    String id = event.id();
    if (!event.left().equals(inspected.left()))
      return new Match(id, Status.MISMATCH, "Left cells differ from the event");
    // An index-only receipt can still record left cells. Compare them before the zero count.
    if (!receipt.hasRequest())
      return Long.valueOf(0).equals(event.cells())
          ? new Match(id, Status.CONSISTENT, "Index-only record reports zero request cells")
          : new Match(id, Status.MISMATCH, "Index-only record reports nonzero request cells");
    // Inspection has bound the recorded result's count to the request bytes.
    Long requested = inspected.cells();
    if (requested == null) return new Match(id, Status.UNKNOWN, "Request cell count unavailable");
    if (!requested.equals(event.cells()))
      return new Match(id, Status.MISMATCH, "Request cell count differs from the event");
    return new Match(id, Status.CONSISTENT, "Event and local records agree");
  }

  private static Map<String, ReceiptStoreInspection.Receipt> byId(
      List<ReceiptStoreInspection.Receipt> receipts) {
    var result = new TreeMap<String, ReceiptStoreInspection.Receipt>();
    for (var receipt : receipts) result.put(receipt.id(), receipt);
    return result;
  }

  private static Map<String, Map<String, String>> receiptFiles(
      Map<String, String> inventory, String records) {
    var result = new TreeMap<String, Map<String, String>>();
    for (var entry : inventory.entrySet()) {
      Path path = Path.of(entry.getKey());
      if (!path.startsWith(records)) continue;
      path = Path.of(records).relativize(path);
      if (path.toString().isEmpty()) continue;
      String id = path.getName(0).toString();
      if (!id.matches("r-[0-9]{12}")) continue;
      result.computeIfAbsent(id, ignored -> new TreeMap<>()).put(entry.getKey(), entry.getValue());
    }
    return result;
  }

  private static Result unknown(Instant observed, String reason) {
    return new Result(
        observed, Status.UNKNOWN, reason, null, null, List.of(), List.of(), List.of(), List.of());
  }

  private static Map<String, String> inventory(MutationReview review) throws IOException {
    var site = review.site();
    var world = review.world();
    if (world != null) world.checkCurrent();
    for (Path p = site; p != null; p = p.getParent())
      if (Files.isSymbolicLink(p)) throw new IOException();
    var result = new TreeMap<String, String>();
    long[] total = {0};
    if (world != null) {
      var store = site.resolve(".ae-world");
      var history = store.resolve("history");
      if (Files.isSymbolicLink(store) || Files.isSymbolicLink(history)) throw new IOException();
      scan(site, site.resolve(review.recordFolder()), result, total, 0);
      scan(site, store.resolve("ownership"), result, total, 0);
      world.checkCurrent();
      return result;
    }
    scan(site, site.resolve("receipts"), result, total, 0);
    scan(site, site.resolve("index"), result, total, 0);
    Path ae = site.resolve(".ae"), index = ae.resolve("index");
    if (Files.isSymbolicLink(ae) || Files.isSymbolicLink(index)) throw new IOException();
    scan(site, index.resolve("pending.json"), result, total, 0);
    return result;
  }

  private static void scan(Path root, Path path, Map<String, String> out, long[] total, int depth)
      throws IOException {
    if (depth > 64 || out.size() >= MAX_ENTRIES || Files.isSymbolicLink(path))
      throw new IOException();
    try {
      Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    } catch (NoSuchFileException e) {
      return;
    }
    String key = root.relativize(path).toString();
    if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
      out.put(key, "directory");
      try (var children = Files.newDirectoryStream(path)) {
        for (Path child : children) scan(root, child, out, total, depth + 1);
      }
    } else {
      if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException();
      MessageDigest digest;
      try {
        digest = MessageDigest.getInstance("SHA-256");
      } catch (NoSuchAlgorithmException e) {
        throw new AssertionError(e);
      }
      try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
        byte[] buffer = new byte[64 * 1024];
        int n;
        while ((n = input.read(buffer)) != -1) {
          total[0] += n;
          if (total[0] > MAX_BYTES) throw new IOException();
          digest.update(buffer, 0, n);
        }
      }
      out.put(key, HexFormat.of().formatHex(digest.digest()));
    }
  }
}
