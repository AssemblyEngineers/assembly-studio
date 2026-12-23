package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import org.assemblyengine.studio.artifacts.ReceiptStoreFiles.EntryFiles;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Failure;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.IndexReceipt;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Receipt;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Status;
import org.assemblyengine.studio.contracts.RollbackLeft;

/// A decoded receipt with its own request and transaction result bound to its identity. A null
/// request denotes an index-only receipt, whose dimension is on the receipt itself.
record ReceiptStoreEntry(
    Receipt receipt, Request request, Optional<String> indexAfter, RollbackLeft left) {
  static ReceiptStoreEntry decode(String id, EntryFiles files, ReceiptStoreFiles store)
      throws IOException, Failure {
    Map<?, ?> receipt = canonicalObject(store.read(files.receipt()));
    if (ArtifactJson.hasNull(receipt)) throw malformed("Null receipt value");
    RollbackLeft left = ReceiptSchema.validate(receipt);
    if (!id.equals(receipt.get("receipt_id"))) throw malformed("Receipt identity mismatch");
    Request request = decodeRequest(id, receipt, files.request(), store);
    Optional<String> indexAfter =
        receipt.get("index") instanceof Map<?, ?> index
            ? Optional.of((String) index.get("after"))
            : Optional.empty();
    return new ReceiptStoreEntry(
        summary(id, receipt, request, files.reviewPresent()), request, indexAfter, left);
  }

  private static Request decodeRequest(
      String id, Map<?, ?> receipt, Path file, ReceiptStoreFiles store)
      throws IOException, Failure {
    if (file == null) {
      if (receipt.containsKey("request"))
        throw new Failure(Status.PARTIAL, "Receipt " + id + " has no request file");
      return null;
    }
    if (!receipt.containsKey("request")) throw malformed("Unexpected receipt request");
    byte[] bytes = store.read(file);
    if (!ArtifactSha256.fingerprint(bytes).equals(receipt.get("request")))
      throw malformed("Request fingerprint mismatch");
    Map<?, ?> json = canonicalObject(bytes);
    if (ArtifactJson.hasNull(json)) throw malformed("Null request value");
    ReceiptRequestSchema.validate(json);
    String key = receipt.get("plan_id") + ":" + id;
    if (!key.equals(json.get("key"))) throw malformed("Request identity mismatch");
    var units = (List<?>) json.get("units");
    if (!ReceiptSchema.rollbackOrderMatchesUnits(receipt, units.size()))
      throw malformed("Invalid rollback order");
    Request request =
        new Request(
            (String) json.get("dimension"),
            (Map<?, ?>) json.get("masks"),
            units,
            rollbackOrder(receipt));
    if (receipt.get("result") instanceof Map<?, ?> answer)
      checkResult(answer, key, request.cellCount(), (String) receipt.get("request"));
    return request;
  }

  private static List<Integer> rollbackOrder(Map<?, ?> receipt) {
    if (!(receipt.get("rollback_order") instanceof List<?> order)) return List.of();
    return order.stream().map(Long.class::cast).map(Long::intValue).toList();
  }

  private static void checkResult(Map<?, ?> result, String key, long cellCount, String fingerprint)
      throws Failure {
    if (!key.equals(result.get("key"))
        || !("tx-" + ArtifactSha256.hexDigest(key.getBytes(StandardCharsets.UTF_8)))
            .equals(result.get("id"))
        || !Long.valueOf(cellCount).equals(result.get("cells"))
        || (result.containsKey("request") && !fingerprint.equals(result.get("request"))))
      throw malformed("Receipt result mismatch");
  }

  private static Receipt summary(String id, Map<?, ?> receipt, Request request, boolean hasReview) {
    return new Receipt(
        id,
        (String) receipt.get("kind"),
        (String) receipt.get("state"),
        (String) receipt.get("plan_id"),
        (String) receipt.get("server"),
        request == null ? (String) receipt.get("dimension") : request.dimension(),
        receipt.get("stage") instanceof Long stage ? OptionalLong.of(stage) : OptionalLong.empty(),
        hasReview,
        request != null,
        receipt.containsKey("index"),
        (String) receipt.get("rolls_back"));
  }

  IndexReceipt indexReceipt() {
    return new IndexReceipt(receipt.id(), receipt.kind(), receipt.state(), indexAfter);
  }

  private static Map<?, ?> canonicalObject(byte[] bytes) throws IOException {
    if (ArtifactJson.parse(ArtifactJson.decode(bytes)) instanceof Map<?, ?> map) return map;
    throw new IllegalArgumentException();
  }

  private static Failure malformed(String reason) {
    return new Failure(Status.MALFORMED, reason);
  }

  /// Each unit is a nonempty list of cells. An Apply without a recorded order uses reverse order.
  record Request(String dimension, Map<?, ?> masks, List<?> units, List<Integer> rollbackOrder) {
    private long cellCount() {
      long count = 0;
      for (Object unit : units) count += ((List<?>) unit).size();
      return count;
    }

    boolean changesElement(Set<List<?>> positions) {
      if (positions.isEmpty()) return false;
      for (Object unit : units) {
        for (Object entry : (List<?>) unit) {
          var cell = (Map<?, ?>) entry;
          if (positions.contains(cell.get("at")) && !cell.get("expect").equals(cell.get("write")))
            return true;
        }
      }
      return false;
    }

    /// Every recorded left cell belongs to the Apply and every affected unit is left whole.
    BitSet unitsLeft(RollbackLeft left) throws Failure {
      var omitted = new BitSet();
      if (left.isEmpty()) return omitted;
      var matched = new HashMap<PlanCellPosition, Boolean>();
      for (var cell : left.cells())
        matched.put(new PlanCellPosition(cell.x(), cell.y(), cell.z()), false);
      for (int i = 0; i < units.size(); i++) {
        var unit = unit(i);
        int count = matchLeftCells(unit, matched);
        if (count == 0) continue;
        if (count != unit.size()) throw malformed("Rollback leaves part of an apply unit");
        omitted.set(i);
      }
      if (matched.containsValue(false)) throw malformed("Rollback leaves an unknown apply cell");
      return omitted;
    }

    private static int matchLeftCells(List<?> unit, Map<PlanCellPosition, Boolean> matched)
        throws Failure {
      int count = 0;
      for (Object cell : unit) {
        var position = PlanCellPosition.fromValidatedCell((Map<?, ?>) cell);
        Boolean seen = matched.replace(position, true);
        // Counting repeated positions could hide a recorded left position absent from the Apply.
        if (Boolean.TRUE.equals(seen)) throw malformed("Rollback leaves a repeated apply cell");
        if (seen != null) count++;
      }
      return count;
    }

    boolean reverses(Request original, BitSet unitsLeft) {
      if (!reversesMasks(original)
          || units.size() != original.units().size() - unitsLeft.cardinality()) return false;
      int next = 0;
      for (int i = 0; i < original.units().size(); i++) {
        int index = original.rollbackUnitIndex(i);
        if (unitsLeft.get(index)) continue;
        if (!reversesUnit(original.unit(index), unit(next++))) return false;
      }
      return true;
    }

    private List<?> unit(int index) {
      return (List<?>) units.get(index);
    }

    private int rollbackUnitIndex(int position) {
      return rollbackOrder.isEmpty() ? units.size() - 1 - position : rollbackOrder.get(position);
    }

    private boolean reversesMasks(Request original) {
      var masks = original.masks();
      if (!masks.keySet().equals(masks().keySet())) return false;
      var appliedOver = original.overThemselves();
      var sentOver = overThemselves();
      for (Object block : masks.keySet()) {
        boolean over = appliedOver.contains(block);
        if (!reversesMask(
            (Map<?, ?>) masks.get(block),
            (Map<?, ?>) masks().get(block),
            over,
            over && !sentOver.contains(block))) return false;
      }
      return true;
    }

    /// The blocks that a cell writes over the same block.
    private Set<Object> overThemselves() {
      var blocks = new HashSet<>();
      for (Object unit : units) {
        for (Object entry : (List<?>) unit) {
          var cell = (Map<?, ?>) entry;
          Object written = ((Map<?, ?>) cell.get("write")).get("block");
          if (written.equals(((Map<?, ?>) cell.get("expect")).get("block"))) blocks.add(written);
        }
      }
      return blocks;
    }

    /// A rollback's mask may add the post and corner properties of the site's block pack data to
    /// the apply's. A receipt keeps no pack data, so this holds only how many there may be, and
    /// where, to the Engine's rule.
    ///
    /// @param over whether the apply writes this block over itself
    /// @param reopened whether it does and the rollback does not
    private static boolean reversesMask(
        Map<?, ?> apply, Map<?, ?> rollback, boolean over, boolean reopened) {
      if (!apply.get("fields").equals(rollback.get("fields"))
          || !apply.get("transition").equals(rollback.get("transition"))) return false;
      List<?> owned = (List<?>) apply.get("properties");
      List<?> sent = (List<?>) rollback.get("properties");
      List<?> predicted = predicted(apply);
      List<?> sentPredicted = predicted(rollback);
      // A server that takes no predicted properties has them back among the owned ones, unless a
      // write of the block over itself already gives them.
      if (sentPredicted.isEmpty()) {
        var first = new ArrayList<Object>(owned);
        if (!over) first.addAll(predicted);
        return appended(sent, first, reopened ? 2 : 1);
      }
      return appended(sentPredicted, predicted, 2)
          && sent.equals(owned.stream().filter(name -> !sentPredicted.contains(name)).toList());
    }

    private static List<?> predicted(Map<?, ?> mask) {
      return mask.get("predicted") instanceof List<?> names ? names : List.of();
    }

    /// Whether `sent` is `first` with at most `most` names after it.
    private static boolean appended(List<?> sent, List<?> first, int most) {
      int added = sent.size() - first.size();
      return added >= 0 && added <= most && sent.subList(0, first.size()).equals(first);
    }

    private static boolean reversesUnit(List<?> original, List<?> rollback) {
      if (original.size() != rollback.size()) return false;
      List<?> reversed = rollback.reversed();
      for (int i = 0; i < original.size(); i++) {
        var from = (Map<?, ?>) original.get(i);
        var to = (Map<?, ?>) reversed.get(i);
        if (!from.get("at").equals(to.get("at"))
            || !from.get("expect").equals(to.get("write"))
            || !from.get("write").equals(to.get("expect"))) return false;
      }
      return true;
    }
  }
}
