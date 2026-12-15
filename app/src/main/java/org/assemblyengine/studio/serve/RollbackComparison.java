package org.assemblyengine.studio.serve;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/// An engine comparison of the original block states sent for a completed rollback with one saved
/// snapshot. The result covers only the positions in the rollback transactions.
public sealed interface RollbackComparison
    permits RollbackComparison.Compared, RollbackComparison.Unavailable {

  /// A rollback receipt and the receipt it reverses. The fingerprint is from the rollback's
  /// request.json. It is absent only for an index-only reversal without a transaction.
  public record Receipt(String id, String rollsBack, Optional<String> request) {
    private static final Pattern ID = Pattern.compile("r-[0-9]{12}");
    private static final Pattern FINGERPRINT = Pattern.compile("sha256:[0-9a-f]{64}");

    public Receipt {
      requireMatch(ID, id, "Rollback receipt ID");
      requireMatch(ID, rollsBack, "Original receipt ID");
      if (id.equals(rollsBack)) {
        throw new IllegalArgumentException("A receipt cannot reverse itself");
      }
      Objects.requireNonNull(request, "request")
          .ifPresent(value -> requireMatch(FINGERPRINT, value, "Request fingerprint"));
    }
  }

  /// The identity of the comparison. The caller supplies the full, unprefixed snapshot digest from
  /// a fresh fetch on the reviewed rollback server. A saved snapshot carries no source server, and
  /// a resumed tiled fetch can reuse tiles from another server. Receipts are in reversal execution
  /// order, with each ID appearing once across both sides.
  public record Query(String planId, String server, String snapshot, List<Receipt> receipts) {
    private static final Pattern PLAN = Pattern.compile("p-[0-9a-f]{16}");
    private static final Pattern SERVER = Pattern.compile("[a-z][a-z0-9_-]{0,63}");
    private static final Pattern SNAPSHOT = Pattern.compile("[0-9a-f]{64}");

    public Query {
      requireMatch(PLAN, planId, "Plan ID");
      requireMatch(SERVER, server, "Server");
      requireMatch(SNAPSHOT, snapshot, "Snapshot digest");
      receipts = List.copyOf(receipts);
      if (receipts.isEmpty() || receipts.size() > 4096) {
        throw new IllegalArgumentException("Expected 1 to 4096 rollback receipts");
      }
      var ids = new HashSet<String>();
      for (Receipt receipt : receipts) {
        if (!ids.add(receipt.id()) || !ids.add(receipt.rollsBack())) {
          throw new IllegalArgumentException("Receipt IDs must be distinct across both sides");
        }
      }
    }
  }

  /// A cell coordinate in the snapshot's dimension.
  public record At(int x, int y, int z) {}

  /// The engine's comparison of saved block samples. A zero difference count applies only to the
  /// compared positions. Any positions left alone remain outside that result. The combined count of
  /// compared and left positions fits in a signed Java int.
  ///
  /// @param tick the earliest read tick among the saved samples, which can span multiple ticks
  /// @param compared unique positions compared, including differences
  /// @param different positions whose saved block state differed from the original
  /// @param left positions intentionally left alone, outside the comparison
  /// @param examples the engine's ordered sample of distinct differing positions
  public record Compared(
      String dimension, long tick, long compared, long different, long left, List<At> examples)
      implements RollbackComparison {
    static final int MAX_EXAMPLES = 8;
    private static final int MAX_DIMENSION_LENGTH = 256;
    private static final Pattern DIMENSION = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    public Compared {
      Objects.requireNonNull(dimension, "dimension");
      if (dimension.length() > MAX_DIMENSION_LENGTH || !DIMENSION.matcher(dimension).matches()) {
        throw new IllegalArgumentException(
            "Expected a dimension resource location of at most "
                + MAX_DIMENSION_LENGTH
                + " characters");
      }
      examples = List.copyOf(examples);
      if (tick < 0 || compared < 0 || different < 0 || left < 0 || different > compared) {
        throw new IllegalArgumentException("Invalid comparison tick or counts");
      }
      // Subtraction keeps the check safe for untrusted long values whose sum might overflow.
      if (compared > Integer.MAX_VALUE - left) {
        throw new IllegalArgumentException("Combined comparison count exceeds the Java int range");
      }
      if (examples.size() > MAX_EXAMPLES
          || examples.size() > different
          || (different > 0 && examples.isEmpty())) {
        throw new IllegalArgumentException("Invalid number of differing examples");
      }
      if (new HashSet<>(examples).size() != examples.size()) {
        throw new IllegalArgumentException("Differing examples must be distinct");
      }
    }
  }

  /// The engine could not compare the saved evidence, or does not implement the method.
  public record Unavailable(Reason reason) implements RollbackComparison {
    public Unavailable {
      Objects.requireNonNull(reason, "reason");
    }
  }

  /// Why no comparison was made. Unsupported is derived from JSON-RPC method-not-found.
  public enum Reason {
    RECEIPTS,
    SNAPSHOT,
    DIMENSION,
    EARLY,
    COVERAGE,
    OVERLAP,
    LIMIT,
    UNREADABLE,
    UNSUPPORTED
  }

  private static void requireMatch(Pattern pattern, String value, String member) {
    if (!pattern.matcher(Objects.requireNonNull(value, member)).matches()) {
      throw new IllegalArgumentException(member + " has an invalid format");
    }
  }
}
