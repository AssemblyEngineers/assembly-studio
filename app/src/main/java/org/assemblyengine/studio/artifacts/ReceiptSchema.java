package org.assemblyengine.studio.artifacts;

import java.util.BitSet;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Validation of receipt.json against the pinned engine receipt schema. */
final class ReceiptSchema {
  private static final String FP = "sha256:[0-9a-f]{64}";
  private static final String RECEIPT = "r-[0-9]{12}";
  private static final Comparator<PlanCellPosition> LEFT_ORDER =
      Comparator.comparingLong(PlanCellPosition::y)
          .thenComparingLong(PlanCellPosition::z)
          .thenComparingLong(PlanCellPosition::x);

  static final class Unsupported extends IllegalArgumentException {
    Unsupported() {
      super("Unknown receipt metadata member");
    }
  }

  private ReceiptSchema() {}

  static void validate(Map<?, ?> receipt) {
    object(
        receipt,
        Set.of("kind", "plan_id", "receipt_id", "server", "state"),
        Set.of(
            "dimension",
            "receipt_id",
            "kind",
            "plan_id",
            "rolls_back",
            "request",
            "server",
            "state",
            "result",
            "confirm_chunks",
            "release_chunks",
            "stage",
            "supports",
            "left",
            "rollback_order",
            "index"));
    validateIdentity(receipt);
    validateCoordinatesAndOrder(receipt);
    validateResultAndIndex(receipt);
    validateKind(receipt);
    validateOutcome(receipt);
  }

  private static void validateIdentity(Map<?, ?> receipt) {
    pattern(receipt, "receipt_id", RECEIPT);
    pattern(receipt, "plan_id", "p-[0-9a-f]{16}");
    pattern(receipt, "server", "[a-z][a-z0-9_-]{0,63}");
    pattern(receipt, "rolls_back", RECEIPT);
    pattern(receipt, "request", FP);
    if (receipt.containsKey("dimension")) {
      String dimension = string(receipt.get("dimension"));
      require(dimension.length() <= 256 && dimension.matches("[a-z0-9_.-]+:[a-z0-9_./-]+"));
    }
    choice(receipt.get("kind"), "apply", "rollback");
    choice(receipt.get("state"), "prepared", "done", "failed", "rolled_back");
  }

  private static void validateKind(Map<?, ?> receipt) {
    if (receipt.get("kind").equals("rollback")) {
      present(receipt, "rolls_back");
      absent(receipt, "confirm_chunks", "release_chunks", "stage", "supports", "rollback_order");
      if (receipt.containsKey("left")) validateLeft(receipt.get("left"));
    } else {
      absent(receipt, "rolls_back", "left");
      if (receipt.containsKey("stage")) integer(receipt.get("stage"), 0, Integer.MAX_VALUE);
    }
  }

  private static void validateLeft(Object value) {
    var cells = list(value);
    require(!cells.isEmpty());
    PlanCellPosition previous = null;
    for (Object entry : cells) {
      var cell = map(entry);
      object(cell, Set.of("at", "cause"), Set.of("at", "cause"));
      position(cell.get("at"), 3, false);
      choice(cell.get("cause"), "changed", "support", "unit");
      var at = PlanCellPosition.fromValidatedCell(cell);
      // Strict coordinate order also rules out a position repeated with a different cause.
      require(previous == null || LEFT_ORDER.compare(previous, at) < 0);
      previous = at;
    }
  }

  private static void validateCoordinatesAndOrder(Map<?, ?> receipt) {
    for (String key : List.of("confirm_chunks", "release_chunks")) {
      if (receipt.containsKey(key)) uniquePositions(receipt.get(key), 2, true);
    }
    if (receipt.containsKey("supports")) uniquePositions(receipt.get("supports"), 3, false);
    if (receipt.containsKey("rollback_order")) {
      var order = list(receipt.get("rollback_order"));
      require(order.size() <= 2000000);
      var seen = new BitSet();
      for (var value : order) {
        integer(value, 0, 1999999);
        int index = ((Long) value).intValue();
        require(!seen.get(index));
        seen.set(index);
      }
    }
  }

  /// After shape validation, uniqueness, size and bounds together establish a permutation.
  static boolean rollbackOrderMatchesUnits(Map<?, ?> receipt, int unitCount) {
    if (!(receipt.get("rollback_order") instanceof List<?> order)) return true;
    return order.size() == unitCount && order.stream().allMatch(index -> (Long) index < unitCount);
  }

  private static void validateResultAndIndex(Map<?, ?> receipt) {
    if (receipt.containsKey("index")) {
      Map<?, ?> index = map(receipt.get("index"));
      object(index, Set.of("after"), Set.of("after"));
      pattern(index, "after", FP);
    }
    if (receipt.containsKey("result")) transaction(map(receipt.get("result")));
  }

  /// Request-backed and index-only receipts record different evidence.
  private static void validateOutcome(Map<?, ?> receipt) {
    boolean request = receipt.containsKey("request");
    String state = string(receipt.get("state"));
    if (request) absent(receipt, "dimension");
    else {
      present(receipt, "dimension");
      absent(receipt, "result", "stage", "supports", "rollback_order");
      choice(state, "prepared", "done", "rolled_back");
    }
    if (state.equals("prepared")) absent(receipt, "result", "index");
    if (request && (state.equals("done") || state.equals("rolled_back"))) {
      present(receipt, "result");
      require(map(receipt.get("result")).get("state").equals("done"));
    }
    if (state.equals("failed")) {
      absent(receipt, "index");
      if (receipt.containsKey("result"))
        require(map(receipt.get("result")).get("state").equals("failed"));
    }
  }

  private static void transaction(Map<?, ?> tx) {
    object(
        tx,
        Set.of("cells", "id", "key", "state", "written"),
        Set.of(
            "id",
            "key",
            "request",
            "state",
            "cells",
            "written",
            "finished_tick",
            "failure",
            "skipped",
            "purpose",
            "cleanup"));
    pattern(tx, "id", "tx-[0-9a-f]{64}");
    pattern(tx, "key", "[A-Za-z0-9._:-]{1,128}");
    pattern(tx, "request", FP);
    integer(tx.get("cells"), 1, 2000000);
    integer(tx.get("written"), 0, 2000000);
    if (tx.containsKey("finished_tick")) integer(tx.get("finished_tick"), 0, Long.MAX_VALUE);
    if (tx.containsKey("failure")) failure(map(tx.get("failure")));
    if (tx.containsKey("skipped")) positions(tx.get("skipped"), 3, false);
    if (tx.containsKey("purpose")) choice(tx.get("purpose"), "fidelity");
    String state = string(tx.get("state"));
    choice(state, "queued", "running", "restoring", "done", "failed");
    if (tx.containsKey("purpose") && state.equals("done")) present(tx, "cleanup");
    else absent(tx, "cleanup");
    if (tx.containsKey("cleanup")) cleanup(map(tx.get("cleanup")));
    switch (state) {
      case "queued", "running" -> absent(tx, "finished_tick", "failure", "skipped");
      case "restoring" -> {
        present(tx, "failure");
        absent(tx, "finished_tick", "skipped");
      }
      case "done" -> {
        present(tx, "finished_tick");
        absent(tx, "failure", "skipped");
      }
      case "failed" -> present(tx, "failure", "finished_tick", "skipped");
      default -> throw invalid();
    }
  }

  private static void cleanup(Map<?, ?> cleanup) {
    object(cleanup, Set.of("state"), Set.of("state", "differing"));
    choice(cleanup.get("state"), "awaiting", "restoring", "restored");
    if (cleanup.get("state").equals("restored")) {
      present(cleanup, "differing");
      positions(cleanup.get("differing"), 3, false);
    } else absent(cleanup, "differing");
  }

  private static void failure(Map<?, ?> failure) {
    object(
        failure,
        Set.of("code", "message", "places", "unlisted"),
        Set.of("code", "message", "places", "unlisted"));
    choice(
        failure.get("code"),
        "expectation_failed",
        "no_safe_position",
        "chunk_unavailable",
        "neighbor_unavailable",
        "support_removed",
        "durability_stalled",
        "stopped",
        "fault");
    require(!string(failure.get("message")).isEmpty());
    integer(failure.get("unlisted"), 0, Long.MAX_VALUE);
    List<?> places = list(failure.get("places"));
    require(places.size() <= 64);
    for (Object item : places) {
      Map<?, ?> place = map(item);
      require(place.size() == 1);
      if (place.containsKey("cell")) position(place.get("cell"), 3, false);
      else if (place.containsKey("chunk")) position(place.get("chunk"), 2, true);
      else if (place.containsKey("member")) string(place.get("member"));
      else if (place.containsKey("parameter")) require(!string(place.get("parameter")).isEmpty());
      else throw invalid();
    }
  }

  private static void uniquePositions(Object value, int length, boolean chunk) {
    List<?> items = positions(value, length, chunk);
    require(!items.isEmpty() && items.stream().distinct().count() == items.size());
  }

  private static List<?> positions(Object value, int length, boolean chunk) {
    List<?> items = list(value);
    for (Object item : items) position(item, length, chunk);
    return items;
  }

  private static void position(Object value, int length, boolean chunk) {
    List<?> coordinates = list(value);
    require(coordinates.size() == length);
    for (Object coordinate : coordinates)
      integer(coordinate, chunk ? -1875000 : Long.MIN_VALUE, chunk ? 1875000 : Long.MAX_VALUE);
  }

  private static void object(Map<?, ?> value, Set<String> required, Set<String> allowed) {
    require(value.keySet().containsAll(required));
    if (!allowed.containsAll(value.keySet())) throw new Unsupported();
  }

  private static void present(Map<?, ?> value, String... keys) {
    for (String key : keys) require(value.containsKey(key));
  }

  private static void absent(Map<?, ?> value, String... keys) {
    for (String key : keys) require(!value.containsKey(key));
  }

  private static void pattern(Map<?, ?> value, String key, String regex) {
    if (value.containsKey(key)) require(string(value.get(key)).matches(regex));
  }

  private static void choice(Object value, String... choices) {
    require(List.of(choices).contains(value));
  }

  private static String string(Object value) {
    if (value instanceof String s) return s;
    throw invalid();
  }

  private static Map<?, ?> map(Object value) {
    if (value instanceof Map<?, ?> m) return m;
    throw invalid();
  }

  private static List<?> list(Object value) {
    if (value instanceof List<?> l) return l;
    throw invalid();
  }

  private static void integer(Object value, long min, long max) {
    require(value instanceof Long && (Long) value >= min && (Long) value <= max);
  }

  private static void require(boolean condition) {
    if (!condition) throw invalid();
  }

  private static IllegalArgumentException invalid() {
    return new IllegalArgumentException("Invalid receipt metadata");
  }
}
