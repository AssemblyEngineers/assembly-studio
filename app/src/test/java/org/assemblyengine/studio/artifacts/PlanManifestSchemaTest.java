package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PlanManifestSchemaTest {
  private static final String FP = "sha256:" + "a".repeat(64);

  private Map<String, Object> manifest() {
    Map<String, Object> result = new HashMap<>();
    result.put("blocking", false);
    result.put("dimension", "minecraft:overworld");
    result.put("elements", List.of("alpha", "beta"));
    result.put("files", Map.of("order.json", FP, "registry.json", FP));
    result.put("info", Map.of("engine", Map.of("build", FP), "snapshot", FP));
    result.put("model", FP);
    result.put("plan_id", "p-0123456789abcdef");
    result.put("roles", Map.of("wall:body", Map.of("class", "body", "scoped", true)));
    return result;
  }

  @Test
  void acceptsCompleteManifestAndLongSegmentedPath() {
    Map<String, Object> value = manifest();
    value.put("releases", List.of("gamma"));
    value.put("released_through", 999999999999L);
    value.put("rule_margin", 16L);
    value.put(
        "data_files",
        List.of(
            ".ae/libraries/" + "a".repeat(64) + "/data/a.x", "data/" + "a/".repeat(100000) + "z"));
    value.put(
        "files",
        Map.of(
            "order.json",
            FP,
            "registry.json",
            FP,
            "cells/c.-1.0.json",
            FP,
            "floating.json",
            FP,
            "reports/foo.bar.json",
            FP));
    assertDoesNotThrow(() -> PlanManifestSchema.validate(value));
  }

  @Test
  void rejectsMissingInvalidAndUnknownMembers() {
    Map<String, Object> value = manifest();
    value.remove("model");
    Map<String, Object> missing = value;
    assertThrows(IllegalArgumentException.class, () -> PlanManifestSchema.validate(missing));
    value = manifest();
    value.put("extra", true);
    Map<String, Object> unknown = value;
    assertThrows(PlanManifestSchema.Unsupported.class, () -> PlanManifestSchema.validate(unknown));
    value = manifest();
    value.put("info", Map.of("engine", Map.of("build", FP, "extra", true), "snapshot", FP));
    Map<String, Object> nested = value;
    assertThrows(PlanManifestSchema.Unsupported.class, () -> PlanManifestSchema.validate(nested));
  }

  @Test
  void rejectsProseOrderDisjointnessAndDependentProperties() {
    Map<String, Object> value = manifest();
    value.put("elements", List.of("beta", "alpha"));
    assertThrows(IllegalArgumentException.class, () -> PlanManifestSchema.validate(value));
    value.put("elements", List.of("alpha", "beta"));
    value.put("releases", List.of("beta"));
    value.put("released_through", 1L);
    assertThrows(IllegalArgumentException.class, () -> PlanManifestSchema.validate(value));
    value.remove("released_through");
    assertThrows(IllegalArgumentException.class, () -> PlanManifestSchema.validate(value));
    value.remove("releases");
    value.put("data_files", List.of("data/z", "data/a"));
    assertThrows(IllegalArgumentException.class, () -> PlanManifestSchema.validate(value));
  }

  @Test
  void refusesAManifestThatListsAGzFile() {
    Map<String, Object> value = manifest();
    value.put("files", Map.of("order.json.gz", FP, "registry.json", FP));
    var order =
        assertThrows(IllegalArgumentException.class, () -> PlanManifestSchema.validate(value));
    assertTrue(order.getMessage().contains("retired plan layout"), order.getMessage());
    value.put("files", Map.of("order.json", FP, "registry.json", FP, "cells/c.0.0.json.gz", FP));
    var cells =
        assertThrows(IllegalArgumentException.class, () -> PlanManifestSchema.validate(value));
    assertTrue(cells.getMessage().contains("cells/c.0.0.json.gz"), cells.getMessage());
  }

  @Test
  void rejectsMalformedPathsRolesAndNumbers() {
    Map<String, Object> value = manifest();
    value.put("data_files", List.of("data/a/../b"));
    assertThrows(IllegalArgumentException.class, () -> PlanManifestSchema.validate(value));
    value.remove("data_files");
    value.put("files", Map.of("order.json", FP, "registry.json", FP, "cells/c.-0.1.json", FP));
    assertThrows(IllegalArgumentException.class, () -> PlanManifestSchema.validate(value));
    value.put("files", Map.of("order.json", FP, "registry.json", FP));
    value.put("rule_margin", 1);
    assertThrows(IllegalArgumentException.class, () -> PlanManifestSchema.validate(value));
    value.put("rule_margin", 17L);
    assertThrows(IllegalArgumentException.class, () -> PlanManifestSchema.validate(value));
    value.remove("rule_margin");
    value.put("roles", Map.of("wall:body", Map.of("class", "other", "scoped", true)));
    assertThrows(IllegalArgumentException.class, () -> PlanManifestSchema.validate(value));
  }
}
