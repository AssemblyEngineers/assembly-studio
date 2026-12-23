package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ReceiptRequestSchemaTest {
  private static Map<String, Object> content() {
    return new HashMap<>(Map.of("block", "minecraft:stone", "properties", Map.of()));
  }

  private static Map<String, Object> cell() {
    return new HashMap<>(
        Map.of(
            "at",
            List.of(0L, Long.MIN_VALUE, Long.MAX_VALUE),
            "expect",
            content(),
            "write",
            content()));
  }

  private static Map<String, Object> request() {
    return new HashMap<>(
        Map.of(
            "dimension",
            "minecraft:overworld",
            "key",
            "key:1",
            "not_after_tick",
            0L,
            "masks",
            Map.of(),
            "units",
            List.of(List.of(cell()))));
  }

  private static Map<String, Object> mask() {
    return new HashMap<>(
        Map.of(
            "fields",
            List.of(List.of("foo", "id")),
            "properties",
            List.of("foo"),
            "transition",
            List.of("minecraft:dirt")));
  }

  private static void bad(Map<String, Object> request) {
    assertThrows(IllegalArgumentException.class, () -> ReceiptRequestSchema.validate(request));
  }

  @Test
  void acceptsBoundariesAndOptionalValues() {
    var r = request();
    r.put("key", "a".repeat(128));
    r.put("dimension", "a:" + "b".repeat(254));
    r.put("not_after_tick", Long.MAX_VALUE);
    r.put("purpose", "fidelity");
    r.put("masks", Map.of("a:b", mask()));
    var c = content();
    c.put("properties", Map.of("a".repeat(64), "b".repeat(64)));
    c.put("payload", "AA==");
    var cell = cell();
    cell.put("expect", c);
    r.put("units", List.of(java.util.Collections.nCopies(4096, cell)));
    assertDoesNotThrow(() -> ReceiptRequestSchema.validate(r));
  }

  @Test
  void rejectsRootConstraints() {
    for (String key : List.of("dimension", "key", "masks", "not_after_tick", "units")) {
      var r = request();
      r.remove(key);
      bad(r);
    }
    for (Object key : List.of("", "a".repeat(129), "bad/key")) {
      var r = request();
      r.put("key", key);
      bad(r);
    }
    for (Object dimension : List.of("a", "A:b", "a:" + "b".repeat(255))) {
      var r = request();
      r.put("dimension", dimension);
      bad(r);
    }
    for (Object tick : List.of(-1L, 1, "1")) {
      var r = request();
      r.put("not_after_tick", tick);
      bad(r);
    }
    var r = request();
    r.put("purpose", "apply");
    bad(r);
    r = request();
    r.put("extra", true);
    bad(r);
    r = request();
    r.put("units", List.of());
    bad(r);
    r = request();
    r.put("units", List.of(List.of()));
    bad(r);
    r = request();
    r.put("units", List.of(java.util.Collections.nCopies(4097, cell())));
    bad(r);
    r = request();
    r.put("masks", Map.of("bad", mask()));
    bad(r);
  }

  @Test
  void rejectsCellAndContentConstraints() {
    for (Object at : List.of(List.of(0L, 1L), List.of(0L, 1L, 2L, 3L), List.of(0L, 1L, 2))) {
      var c = cell();
      c.put("at", at);
      var r = request();
      r.put("units", List.of(List.of(c)));
      bad(r);
    }
    for (String missing : List.of("at", "expect", "write")) {
      var c = cell();
      c.remove(missing);
      var r = request();
      r.put("units", List.of(List.of(c)));
      bad(r);
    }
    var invalidContents = new ArrayList<Map<String, Object>>();
    var c = content();
    c.remove("block");
    invalidContents.add(c);
    c = content();
    c.remove("properties");
    invalidContents.add(c);
    c = content();
    c.put("extra", 1L);
    invalidContents.add(c);
    c = content();
    c.put("block", "Bad:block");
    invalidContents.add(c);
    c = content();
    c.put("properties", Map.of("Bad", "x"));
    invalidContents.add(c);
    c = content();
    c.put("properties", Map.of("x", "a".repeat(65)));
    invalidContents.add(c);
    for (String payload : List.of("", "a", "abc=foo", "====")) {
      c = content();
      c.put("payload", payload);
      invalidContents.add(c);
    }
    for (var invalid : invalidContents) {
      var ce = cell();
      ce.put("write", invalid);
      var r = request();
      r.put("units", List.of(List.of(ce)));
      bad(r);
    }
  }

  @Test
  void rejectsMaskConstraints() {
    var masks = new ArrayList<Map<String, Object>>();
    for (String missing : List.of("fields", "properties", "transition")) {
      var m = mask();
      m.remove(missing);
      masks.add(m);
    }
    var m = mask();
    m.put("extra", true);
    masks.add(m);
    m = mask();
    m.put("properties", List.of("a", "a"));
    masks.add(m);
    m = mask();
    m.put("properties", List.of("bad-name"));
    masks.add(m);
    m = mask();
    m.put("transition", List.of("a:b", "a:b"));
    masks.add(m);
    m = mask();
    m.put("transition", List.of("bad"));
    masks.add(m);
    m = mask();
    m.put("fields", List.of(List.of("a"), List.of("a")));
    masks.add(m);
    m = mask();
    m.put("fields", List.of(List.of()));
    masks.add(m);
    m = mask();
    m.put("fields", List.of(List.of("x")));
    masks.add(m);
    m = mask();
    m.put("fields", List.of(List.of("a", "")));
    masks.add(m);
    for (var invalid : masks) {
      var r = request();
      r.put("masks", Map.of("a:b", invalid));
      bad(r);
    }
  }

  // Plant: leaving `predicted` out of the allowed members refuses every receipt a protocol 0.3.0
  // apply writes.
  @Test
  void acceptsPredictedPropertiesAndHoldsThemApartFromTheOwnedOnes() {
    var request = request();
    var predicting = mask();
    predicting.put("predicted", List.of("shape"));
    request.put("masks", Map.of("a:b", predicting));
    assertDoesNotThrow(() -> ReceiptRequestSchema.validate(request));

    for (var names :
        List.of(List.of(), List.of("foo"), List.of("a", "a"), List.of("bad-name"), "shape")) {
      var m = mask();
      m.put("predicted", names);
      request.put("masks", Map.of("a:b", m));
      bad(request);
    }
  }

  @Test
  void validatesLargePayloadsWithoutRecursiveMatching() {
    var value = content();
    value.put("payload", "AAAA".repeat(100_000));
    var cell = cell();
    cell.put("write", value);
    var request = request();
    request.put("units", List.of(List.of(cell)));
    assertDoesNotThrow(() -> ReceiptRequestSchema.validate(request));
    value.put("payload", "AAAA".repeat(99_999) + "A===");
    bad(request);
  }
}
