package org.assemblyengine.studio.cli;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.studio.artifacts.MutationArtifactInspection;
import org.assemblyengine.studio.artifacts.OwnershipIndexInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;

/** A frozen local observation, not proof of provenance, server identity, or world state. */
public final class MutationEvidence {
  private static final int MAX_ENTRIES = 10000, MAX_EVENTS = 256;
  private static final long MAX_BYTES = 128L * 1024 * 1024;

  public enum Status {
    CONSISTENT,
    MISMATCH,
    UNKNOWN
  }

  public record Match(String receiptId, Status status, String reason) {}

  public record Result(
      Instant observedAt,
      Status status,
      String reason,
      ReceiptStoreInspection.Result store,
      OwnershipIndexInspection.Result index,
      List<Match> events,
      List<String> newReceipts,
      List<String> changedReceipts) {
    public Result {
      events = List.copyOf(events);
      newReceipts = List.copyOf(newReceipts);
      changedReceipts = List.copyOf(changedReceipts);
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
      var before = inventory(review.site());
      var store = ReceiptStoreInspection.inspect(review.site());
      var accepted = store.acceptedReceipts().orElse(null);
      OwnershipIndexInspection.Result index =
          accepted == null ? null : OwnershipIndexInspection.inspect(review.site(), accepted);
      var baseline = byId(review.receiptStore().receipts());
      var current = byId(store.receipts());
      var baselineFiles = receiptFiles(review.receiptFileFingerprints());
      var currentFiles = receiptFiles(before);
      var added = new ArrayList<String>();
      var changed = new ArrayList<String>();
      for (String id : currentFiles.keySet()) if (!baselineFiles.containsKey(id)) added.add(id);
      for (var entry : baselineFiles.entrySet())
        if (!entry.getValue().equals(currentFiles.get(entry.getKey()))) changed.add(entry.getKey());
      var matches = new ArrayList<Match>();
      MutationEvents.Evidence events = outcome.reportedEvents();
      boolean usable =
          accepted != null
              && !store.pendingIndex()
              && store.reconciliation().isEmpty()
              && index != null
              && index.status() == OwnershipIndexInspection.Status.RECORDED;
      if (events != null) {
        if (events.reportedStages().size() > MAX_EVENTS)
          return unknown(observed, "Event inspection limit");
        for (var stage : events.reportedStages())
          matches.add(
              match(
                  review,
                  baseline,
                  current,
                  usable,
                  stage.receiptId(),
                  stage.rollsBack(),
                  stage.stage(),
                  stage.cells()));
        var terminal = events.reportedTerminal();
        if (terminal != null && terminal.receiptId() != null)
          matches.add(
              match(
                  review,
                  baseline,
                  current,
                  usable,
                  terminal.receiptId(),
                  terminal.rollsBack(),
                  null,
                  terminal.cells()));
      }
      hook.run();
      if (!before.equals(inventory(review.site())))
        return unknown(observed, "Saved files changed while being read");
      Status status = Status.UNKNOWN;
      if (matches.stream().anyMatch(m -> m.status() == Status.MISMATCH)) status = Status.MISMATCH;
      else if (usable
          && outcome.status() == MutationOutcome.Status.REPORTED_SUCCESS
          && events != null
          && events.status() == MutationEvents.Status.COMPLETE_SUCCESS
          && !matches.isEmpty()
          && matches.stream().allMatch(m -> m.status() == Status.CONSISTENT)) {
        status = matchesScope(review, events) ? Status.CONSISTENT : Status.MISMATCH;
      }
      String reason =
          switch (status) {
            case CONSISTENT ->
                "The engine reported completion and its report matches the saved files. This does not prove the current world state or who created the files.";
            case MISMATCH ->
                "The engine report differs from the saved files. This does not prove the current world state or who created the files.";
            case UNKNOWN ->
                "Some saved results could not be read. They cannot prove the current world state or who created the files.";
          };
      return new Result(observed, status, reason, store, index, matches, added, changed);
    } catch (IOException | SecurityException | DirectoryIteratorException e) {
      return unknown(observed, "Could not read saved results within the file limits");
    }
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
                  .equals(
                      java.util.stream.LongStream.range(staged.pending(), staged.stages())
                          .boxed()
                          .toList());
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

  private static Match match(
      MutationReview review,
      Map<String, ReceiptStoreInspection.Receipt> baseline,
      Map<String, ReceiptStoreInspection.Receipt> current,
      boolean usable,
      String id,
      String original,
      Long stage,
      Long cells) {
    if (!usable) return new Match(id, Status.UNKNOWN, "Store or index unavailable");
    var receipt = current.get(id);
    if (baseline.containsKey(id))
      return new Match(id, Status.MISMATCH, "Receipt existed before the run");
    if (receipt == null) return new Match(id, Status.MISMATCH, "Reported receipt is absent");
    boolean apply = review.mode() == MutationReview.Mode.APPLY;
    String plan = apply ? review.artifact() : review.receiptMetadata().orElseThrow().planId();
    String dimension =
        apply
            ? review.planMetadata().orElseThrow().dimension()
            : review.receiptMetadata().orElseThrow().dimension();
    if (!receipt.kind().equals(apply ? "apply" : "rollback")
        || !receipt.state().equals("done")
        || !receipt.hasIndex()
        || !receipt.planId().equals(plan)
        || !receipt.server().equals(review.server().name())
        || !receipt.dimension().equals(dimension)
        || (!apply && !java.util.Objects.equals(original, receipt.rollsBack())))
      return new Match(id, Status.MISMATCH, "Receipt metadata differs from the event or review");
    if (stage != null) {
      var staged = apply ? receipt : current.get(original);
      if (staged == null || staged.stage().isEmpty() || staged.stage().getAsLong() != stage)
        return new Match(id, Status.MISMATCH, "Stage differs from the recorded apply");
    }
    if (!apply) {
      var target = current.get(original);
      if (target == null || !target.state().equals("rolled_back") || !target.hasIndex())
        return new Match(
            id, Status.MISMATCH, "Original apply is not recorded as rolled back and indexed");
    }
    var metadata = MutationArtifactInspection.receipt(review.site(), id);
    if (!metadata.available())
      return new Match(id, Status.UNKNOWN, "Request cell count unavailable");
    if (metadata.metadata().cells().isEmpty()) {
      if (!receipt.hasRequest() && cells != null && cells == 0)
        return new Match(id, Status.CONSISTENT, "Index-only receipt reports zero request cells");
      if (!receipt.hasRequest() && cells != null)
        return new Match(id, Status.MISMATCH, "Index-only receipt reports nonzero request cells");
      return new Match(id, Status.UNKNOWN, "Request cell count unavailable");
    }
    if (cells == null || metadata.metadata().cells().getAsLong() != cells)
      return new Match(id, Status.MISMATCH, "Request cell count differs from the event");
    return new Match(id, Status.CONSISTENT, "Event and local records agree");
  }

  private static Map<String, ReceiptStoreInspection.Receipt> byId(
      List<ReceiptStoreInspection.Receipt> receipts) {
    var result = new TreeMap<String, ReceiptStoreInspection.Receipt>();
    for (var receipt : receipts) result.put(receipt.id(), receipt);
    return result;
  }

  private static Map<String, Map<String, String>> receiptFiles(Map<String, String> inventory) {
    var result = new TreeMap<String, Map<String, String>>();
    for (var entry : inventory.entrySet()) {
      Path path = Path.of(entry.getKey());
      if (path.getNameCount() < 2 || !path.getName(0).toString().equals("receipts")) continue;
      String id = path.getName(1).toString();
      if (!id.matches("r-[0-9]{12}")) continue;
      result.computeIfAbsent(id, ignored -> new TreeMap<>()).put(entry.getKey(), entry.getValue());
    }
    return result;
  }

  private static Result unknown(Instant observed, String reason) {
    return new Result(
        observed, Status.UNKNOWN, reason, null, null, List.of(), List.of(), List.of());
  }

  private static Map<String, String> inventory(Path site) throws IOException {
    for (Path p = site; p != null; p = p.getParent())
      if (Files.isSymbolicLink(p)) throw new IOException();
    var result = new TreeMap<String, String>();
    long[] total = {0};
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
      Files.readAttributes(
          path, java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    } catch (java.nio.file.NoSuchFileException e) {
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
        byte[] buffer = new byte[8192];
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
