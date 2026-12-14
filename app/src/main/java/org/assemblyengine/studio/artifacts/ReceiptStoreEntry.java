package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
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

/// A decoded receipt with its own request and transaction result bound to its identity. A null
/// request denotes an index-only receipt, whose dimension is on the receipt itself.
record ReceiptStoreEntry(Receipt receipt, Request request, Optional<String> indexAfter) {
  static ReceiptStoreEntry decode(String id, EntryFiles files, ReceiptStoreFiles store)
      throws IOException, Failure {
    Map<?, ?> receipt = canonicalObject(store.read(files.receipt()));
    if (ArtifactJson.hasNull(receipt)) throw malformed("Null receipt value");
    ReceiptSchema.validate(receipt);
    if (!id.equals(receipt.get("receipt_id"))) throw malformed("Receipt identity mismatch");
    Request request = decodeRequest(id, receipt, files.request(), store);
    Optional<String> indexAfter =
        receipt.get("index") instanceof Map<?, ?> index
            ? Optional.of((String) index.get("after"))
            : Optional.empty();
    return new ReceiptStoreEntry(
        summary(id, receipt, request, files.reviewPresent()), request, indexAfter);
  }

  private static Request decodeRequest(
      String id, Map<?, ?> receipt, Path file, ReceiptStoreFiles store)
      throws IOException, Failure {
    if (file == null) {
      if (receipt.containsKey("request"))
        throw new Failure(Status.PARTIAL, "Receipt request publication incomplete");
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
    Request request =
        new Request(
            (String) json.get("dimension"),
            (Map<?, ?>) json.get("masks"),
            (List<?>) json.get("units"));
    if (receipt.get("result") instanceof Map<?, ?> answer)
      checkResult(answer, key, request.cellCount(), (String) receipt.get("request"));
    return request;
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

  /// Schema validation guarantees that each unit is a list of cell objects.
  record Request(String dimension, Map<?, ?> masks, List<?> units) {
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

    boolean reverses(Request original) {
      if (!reversesMasks(original.masks()) || units.size() != original.units().size()) return false;
      // Engine reverses both the unit order and the order of cells within each unit.
      List<?> reversedUnits = units.reversed();
      for (int i = 0; i < units.size(); i++) {
        if (!reversesUnit((List<?>) original.units().get(i), (List<?>) reversedUnits.get(i)))
          return false;
      }
      return true;
    }

    private boolean reversesMasks(Map<?, ?> original) {
      if (!original.keySet().equals(masks.keySet())) return false;
      for (Object key : original.keySet()) {
        if (!reversesMask((Map<?, ?>) original.get(key), (Map<?, ?>) masks.get(key))) return false;
      }
      return true;
    }

    private static boolean reversesMask(Map<?, ?> original, Map<?, ?> rollback) {
      if (!original.get("fields").equals(rollback.get("fields"))
          || !original.get("transition").equals(rollback.get("transition"))) return false;
      List<?> properties = (List<?>) original.get("properties");
      List<?> reversed = (List<?>) rollback.get("properties");
      // Rollback may append one property to the apply mask.
      return reversed.equals(properties)
          || (reversed.size() == properties.size() + 1
              && reversed.subList(0, properties.size()).equals(properties));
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
