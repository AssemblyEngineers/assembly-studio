package org.assemblyengine.studio.artifacts;

import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.studio.contracts.RollbackLeft;
import org.jspecify.annotations.Nullable;

/** Validation of receipt.json against the pinned engine receipt schema. */
final class ReceiptSchema {
  private static final String FP = "sha256:[0-9a-f]{64}";
  private static final String RECEIPT = "r-[0-9]{12}";
  // The schema's most of a rollback order.
  private static final int MAX_ORDER = 2_000_000;

  static final class Unsupported extends IllegalArgumentException {
    Unsupported() {
      super("Unknown receipt metadata member");
    }
  }

  /// The entries of a long array of a receipt, which were checked as they were read.
  record Listed(int count) {}

  /// Checks a long array's entries one at a time, and then the array as a whole.
  interface Entries {
    void entry(@Nullable Object value);

    default void end() {}
  }

  private ReceiptSchema() {}

  static Entries chunks() {
    var seen = new HashSet<@Nullable Object>();
    return value -> {
      position(value, 2, true);
      require(seen.add(value));
    };
  }

  /// A change can rest on a support for each cell, so the positions seen are kept packed.
  static Entries supports() {
    var seen = new PlanPositions();
    return new Entries() {
      @Override
      public void entry(@Nullable Object value) {
        var at = position(value, 3, false);
        seen.add((Long) at.get(0), (Long) at.get(1), (Long) at.get(2));
      }

      @Override
      public void end() {
        require(!seen.seal());
      }
    };
  }

  static Entries order() {
    var seen = new BitSet();
    return value -> {
      int index = (int) integer(value, 0, MAX_ORDER - 1);
      require(!seen.get(index));
      seen.set(index);
    };
  }

  static Entries skipped() {
    return value -> position(value, 3, false);
  }

  /// A transaction has at most two million cells. Bound the ordinal before growing the bit set.
  static Entries runningWater(BitSet marks) {
    return value -> {
      int ordinal = (int) integer(value, 0, MAX_ORDER - 1);
      require(ordinal >= marks.length());
      marks.set(ordinal);
    };
  }

  /// Checks the members of a receipt, whose long arrays are either whole or the [Listed] count of
  /// entries a [RecordReader] checked.
  static void validate(Map<?, ?> receipt) {
    validate(receipt, null);
  }

  /// Only the declared sequence boundary can authorize a local receipt inside a world.
  static void validate(Map<?, ?> receipt, @Nullable WorldFormat format) {
    var allowed =
        new HashSet<>(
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
                "running_water",
                "index"));
    require(receipt.containsKey("receipt_id"));
    validateIdentity(receipt);
    if (format != null && !format.importedReceipt(required(receipt, "receipt_id"))) {
      require(Long.valueOf(2).equals(receipt.get("format")));
      require(format.world().equals(receipt.get("world")));
      require(format.assembly().equals(receipt.get("assembly")));
      if (receipt.containsKey("ae_version")) require(!string(receipt.get("ae_version")).isBlank());
      allowed.addAll(Set.of("format", "world", "assembly", "ae_version"));
    }
    object(receipt, Set.of("kind", "plan_id", "receipt_id", "server", "state"), allowed);
    validateCoordinates(receipt);
    validateResultAndIndex(receipt);
    validateKind(receipt);
    validateOutcome(receipt);
  }

  /// A string member that a checked receipt, or a checked part of one, is known to hold.
  static String required(Map<?, ?> checked, String member) {
    return (String) Objects.requireNonNull(checked.get(member));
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
    if ("rollback".equals(receipt.get("kind"))) {
      present(receipt, "rolls_back");
      absent(receipt, "confirm_chunks", "release_chunks", "stage", "supports", "rollback_order");
      if (!(receipt.get("left") instanceof Listed)) left(receipt);
      return;
    }
    absent(receipt, "rolls_back", "left");
    if (receipt.containsKey("stage")) integer(receipt.get("stage"), 0, Integer.MAX_VALUE);
  }

  private static void left(Map<?, ?> receipt) {
    try {
      RollbackLeft.fromJson(receipt);
    } catch (RollbackLeft.UnsupportedMember e) {
      throw new Unsupported();
    }
  }

  private static void validateCoordinates(Map<?, ?> receipt) {
    for (String key : List.of("confirm_chunks", "release_chunks")) {
      if (receipt.containsKey(key)) require(listed(receipt.get(key), chunks()) > 0);
    }
    if (receipt.containsKey("supports")) require(listed(receipt.get("supports"), supports()) > 0);
    if (receipt.containsKey("rollback_order")) {
      require(listed(receipt.get("rollback_order"), order()) <= MAX_ORDER);
    }
    if (receipt.containsKey("running_water"))
      require(listed(receipt.get("running_water"), runningWater(new BitSet())) > 0);
  }

  private static int listed(@Nullable Object value, Entries check) {
    if (value instanceof Listed listed) return listed.count();
    var entries = list(value);
    entries.forEach(check::entry);
    check.end();
    return entries.size();
  }

  /// After shape validation, uniqueness, size and bounds together establish a permutation.
  ///
  /// @param order the recorded order, or null when there is none
  static boolean rollbackOrderMatchesUnits(int @Nullable [] order, int unitCount) {
    if (order == null) return true;
    if (order.length != unitCount) return false;
    for (int index : order) if (index >= unitCount) return false;
    return true;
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
      absent(receipt, "result", "stage", "supports", "rollback_order", "running_water");
      choice(state, "prepared", "done", "rolled_back");
    }
    if (state.equals("prepared")) absent(receipt, "result", "index");
    if (request && (state.equals("done") || state.equals("rolled_back"))) {
      present(receipt, "result");
      require("done".equals(map(receipt.get("result")).get("state")));
    }
    if (state.equals("failed")) {
      absent(receipt, "index");
      if (receipt.containsKey("result"))
        require("failed".equals(map(receipt.get("result")).get("state")));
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
    if (tx.containsKey("skipped")) listed(tx.get("skipped"), skipped());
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
    if ("restored".equals(cleanup.get("state"))) {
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

  private static List<?> positions(@Nullable Object value, int length, boolean chunk) {
    List<?> items = list(value);
    for (Object item : items) position(item, length, chunk);
    return items;
  }

  private static List<?> position(@Nullable Object value, int length, boolean chunk) {
    List<?> coordinates = list(value);
    require(coordinates.size() == length);
    for (Object coordinate : coordinates)
      integer(coordinate, chunk ? -1875000 : Long.MIN_VALUE, chunk ? 1875000 : Long.MAX_VALUE);
    return coordinates;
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

  private static void choice(@Nullable Object value, String... choices) {
    require(value != null && List.of(choices).contains(value));
  }

  private static String string(@Nullable Object value) {
    if (value instanceof String s) return s;
    throw invalid();
  }

  private static Map<?, ?> map(@Nullable Object value) {
    if (value instanceof Map<?, ?> m) return m;
    throw invalid();
  }

  private static List<?> list(@Nullable Object value) {
    if (value instanceof List<?> l) return l;
    throw invalid();
  }

  private static long integer(@Nullable Object value, long min, long max) {
    if (value instanceof Long number && number >= min && number <= max) return number;
    throw invalid();
  }

  private static void require(boolean condition) {
    if (!condition) throw invalid();
  }

  private static IllegalArgumentException invalid() {
    return new IllegalArgumentException("Invalid receipt metadata");
  }
}
