package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ReceiptSchemaTest {
  private static final String FP = "sha256:" + "a".repeat(64);

  // These cases follow receipt.schema.json's allOf and TransactionState definitions.
  @Test
  void acceptsReceiptFormsAndNestedResults() {
    var receipt = base();
    receipt.put("dimension", "minecraft:overworld");
    receipt.put("confirm_chunks", List.of(List.of(1875000L, -1875000L)));
    assertDoesNotThrow(() -> ReceiptSchema.validate(receipt));
    receipt.remove("dimension");
    receipt.put("request", FP);
    receipt.put("state", "done");
    var result = result("done");
    result.put("finished_tick", 0L);
    result.put("purpose", "fidelity");
    result.put("cleanup", Map.of("state", "restored", "differing", List.of(List.of(1L, 2L, 3L))));
    receipt.put("result", result);
    assertDoesNotThrow(() -> ReceiptSchema.validate(receipt));
    receipt.put("state", "failed");
    result = result("failed");
    result.put("finished_tick", 0L);
    result.put("failure", failure());
    result.put("skipped", List.of());
    receipt.put("result", result);
    assertDoesNotThrow(() -> ReceiptSchema.validate(receipt));
  }

  @Test
  void rejectsConditionalAndUnknownMembers() {
    var receipt = base();
    receipt.put("dimension", "minecraft:overworld");
    receipt.put("request", FP);
    reject(receipt);
    receipt.remove("dimension");
    receipt.put("kind", "rollback");
    reject(receipt);
    receipt.put("rolls_back", "r-000000000001");
    receipt.put("supports", List.of(List.of(0L, 0L, 0L)));
    reject(receipt);
    receipt.remove("supports");
    receipt.put("state", "done");
    reject(receipt);
    var result = result("done");
    result.put("finished_tick", 1L);
    result.put("unexpected", true);
    receipt.put("result", result);
    reject(receipt);
    result.remove("unexpected");
    result.put("purpose", "fidelity");
    reject(receipt);
    result.put("cleanup", Map.of("state", "restored"));
    reject(receipt);
    result.put("cleanup", Map.of("state", "awaiting", "differing", List.of()));
    reject(receipt);
  }

  @Test
  void allowsOrderAndStageOnlyOnRequestBackedApply() {
    var receipt = base();
    receipt.put("dimension", "minecraft:overworld");
    receipt.put("rollback_order", List.of(0L));
    reject(receipt);
    receipt.remove("dimension");
    receipt.put("request", FP);
    receipt.put("stage", (long) Integer.MAX_VALUE);
    assertDoesNotThrow(() -> ReceiptSchema.validate(receipt));
    receipt.put("stage", Integer.MAX_VALUE + 1L);
    reject(receipt);
    receipt.remove("stage");
    receipt.put("kind", "rollback");
    receipt.put("rolls_back", "r-000000000001");
    reject(receipt);
  }

  @Test
  void validatesLeftShapeAndStrictPositionOrder() {
    var receipt = base();
    var first = Map.of("at", List.of(5L, -1L, 2L), "cause", "support");
    var second = Map.of("at", List.of(4L, 0L, -2L), "cause", "changed");
    receipt.put("dimension", "minecraft:overworld");
    receipt.put("left", List.of(first, second));
    reject(receipt);
    receipt.put("kind", "rollback");
    receipt.put("rolls_back", "r-000000000001");
    assertDoesNotThrow(() -> ReceiptSchema.validate(receipt));
    receipt.put("left", List.of());
    reject(receipt);
    receipt.put("left", List.of(second, first));
    reject(receipt);
    receipt.put("left", List.of(first, Map.of("at", first.get("at"), "cause", "unit")));
    reject(receipt);
    receipt.put("left", List.of(Map.of("at", first.get("at"), "cause", "unrecorded")));
    reject(receipt);
    receipt.put("left", List.of(Map.of("at", List.of(1L, 2L), "cause", "unit")));
    reject(receipt);
    receipt.put("left", List.of(Map.of("at", first.get("at"))));
    reject(receipt);
    receipt.put("left", List.of(Map.of("at", first.get("at"), "cause", "unit", "extra", 1L)));
    assertThrows(ReceiptSchema.Unsupported.class, () -> ReceiptSchema.validate(receipt));
  }

  @Test
  void rejectsBoundsDuplicatesAndMalformedPlaces() {
    var receipt = base();
    receipt.put("dimension", "minecraft:overworld");
    receipt.put("confirm_chunks", List.of(List.of(1875001L, 0L)));
    reject(receipt);
    receipt.put("confirm_chunks", List.of(List.of(0L, 0L), List.of(0L, 0L)));
    reject(receipt);
    receipt.remove("confirm_chunks");
    receipt.remove("dimension");
    receipt.put("request", FP);
    receipt.put("state", "failed");
    var result = result("failed");
    result.put("finished_tick", 0L);
    result.put("skipped", List.of());
    var failure = failure();
    failure.put("places", List.of(Map.of("cell", List.of(0L, 0L, 0L), "member", "")));
    result.put("failure", failure);
    receipt.put("result", result);
    reject(receipt);
    failure.put("places", new ArrayList<>(java.util.Collections.nCopies(65, Map.of("member", ""))));
    reject(receipt);
    failure.put("places", List.of(Map.of("parameter", "")));
    reject(receipt);
    failure.put(
        "places",
        List.of(
            Map.of("member", ""),
            Map.of("parameter", "x"),
            Map.of("chunk", List.of(0L, 0L)),
            Map.of("cell", List.of(0L, 0L, 0L))));
    assertDoesNotThrow(() -> ReceiptSchema.validate(receipt));
    result.put("cells", 2000001L);
    reject(receipt);
  }

  private static Map<String, Object> base() {
    var receipt = new HashMap<String, Object>();
    receipt.put("kind", "apply");
    receipt.put("plan_id", "p-0123456789abcdef");
    receipt.put("receipt_id", "r-000000000001");
    receipt.put("server", "test");
    receipt.put("state", "prepared");
    return receipt;
  }

  private static Map<String, Object> result(String state) {
    var result = new HashMap<String, Object>();
    result.put("id", "tx-" + "a".repeat(64));
    result.put("key", "key");
    result.put("state", state);
    result.put("cells", 1L);
    result.put("written", 0L);
    return result;
  }

  private static Map<String, Object> failure() {
    var failure = new HashMap<String, Object>();
    failure.put("code", "fault");
    failure.put("message", "failed");
    failure.put("places", List.of());
    failure.put("unlisted", 0L);
    return failure;
  }

  private static void reject(Map<String, Object> receipt) {
    assertThrows(IllegalArgumentException.class, () -> ReceiptSchema.validate(receipt));
  }
}
