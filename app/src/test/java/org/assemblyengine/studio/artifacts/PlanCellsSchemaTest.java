package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PlanCellsSchemaTest {
  private static final Map<String, Object> STONE =
      Map.of("block", "minecraft:stone", "properties", Map.of());
  private static final Map<String, Object> AIR =
      Map.of("block", "minecraft:air", "properties", Map.of());
  private static final Map<String, Object> OWNER = Map.of("element", "wall", "role", "core:base");

  private Map<String, Object> cell(String kind) {
    Map<String, Object> cell = new HashMap<>();
    cell.put("at", List.of(-1L, 0L, 1L));
    cell.put("kind", kind);
    if (kind.equals("conflict")) {
      cell.put("elements", List.of("wall", "roof"));
    } else {
      cell.put("from", STONE);
      cell.put("owner", OWNER);
      if (kind.equals("write")) cell.put("to", STONE);
    }
    return cell;
  }

  private void validate(Object cell) {
    PlanCellsSchema.validate(List.of(cell));
  }

  @Test
  void acceptsFourKindsAndNullableOwners() {
    for (String kind : List.of("write", "clear", "confirm", "conflict")) {
      assertDoesNotThrow(() -> validate(cell(kind)));
    }
    for (String kind : List.of("write", "clear")) {
      Map<String, Object> value = cell(kind);
      value.put("owner", null);
      assertDoesNotThrow(() -> validate(value));
    }
    Map<String, Object> value = cell("confirm");
    value.put("owner", null);
    assertThrows(IllegalArgumentException.class, () -> validate(value));
  }

  @Test
  void checksCoownersAndExactAir() {
    Map<String, Object> value = cell("write");
    value.put("co_owners", List.of("roof", "wall"));
    assertDoesNotThrow(() -> validate(value));
    value.put("owner", null);
    assertThrows(IllegalArgumentException.class, () -> validate(value));
    value.put("owner", OWNER);
    value.put("co_owners", List.of("roof", "roof"));
    assertThrows(IllegalArgumentException.class, () -> validate(value));
    value.remove("co_owners");
    value.put("to", AIR);
    assertThrows(IllegalArgumentException.class, () -> validate(value));
    value.put("to", Map.of("block", "minecraft:air", "properties", Map.of("a", "b")));
    assertDoesNotThrow(() -> validate(value));
    value.put("to", Map.of("block", "minecraft:air", "properties", Map.of(), "payload", "AAAA"));
    assertDoesNotThrow(() -> validate(value));
  }

  @Test
  void checksPositionsContentsAndBase64() {
    Map<String, Object> value = cell("write");
    value.put("at", List.of(0L, 1L));
    assertThrows(IllegalArgumentException.class, () -> validate(value));
    value.put("at", List.of(0L, 1L, 2));
    assertThrows(IllegalArgumentException.class, () -> validate(value));
    value.put("at", List.of(0L, 1L, 2L));
    for (String payload : List.of("", "A===", "AA=A", "AAA", "AA-_")) {
      value.put(
          "from", Map.of("block", "minecraft:stone", "properties", Map.of(), "payload", payload));
      assertThrows(IllegalArgumentException.class, () -> validate(value));
    }
    value.put(
        "from",
        Map.of(
            "block", "minecraft:stone", "properties", Map.of(), "payload", "AAAA".repeat(100000)));
    assertDoesNotThrow(() -> validate(value));
    value.put("from", Map.of("block", "bad", "properties", Map.of()));
    assertThrows(IllegalArgumentException.class, () -> validate(value));
    value.put(
        "from", Map.of("block", "minecraft:stone", "properties", Map.of("bad-name", "value")));
    assertThrows(IllegalArgumentException.class, () -> validate(value));
  }

  @Test
  void rejectsUnknownNestedPropertiesAndInvalidLists() {
    Map<String, Object> value = cell("write");
    value.put("from", Map.of("block", "minecraft:stone", "properties", Map.of(), "extra", true));
    assertThrows(PlanCellsSchema.Unsupported.class, () -> validate(value));
    value.put("from", STONE);
    value.put("owner", Map.of("element", "wall", "role", "core:base", "extra", true));
    assertThrows(PlanCellsSchema.Unsupported.class, () -> validate(value));
    Map<String, Object> duplicate = cell("conflict");
    duplicate.put("elements", List.of("wall", "wall"));
    assertThrows(IllegalArgumentException.class, () -> validate(duplicate));
    assertThrows(IllegalArgumentException.class, () -> PlanCellsSchema.validate(List.of()));
  }
}
