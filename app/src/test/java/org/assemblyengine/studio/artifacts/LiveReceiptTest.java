package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LiveReceiptTest {
  private static final String PLAN = "p-1ff8f4e3e445f169";
  @TempDir Path site;

  private String receipt() throws Exception {
    try (var input = getClass().getResourceAsStream("/contracts/receipt/live-gate4/receipt.json")) {
      assertNotNull(input);
      return new String(input.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  @Test
  void realEngineRollbackOrderIsValidReceiptMetadataAndMarksItsPlanApplied() throws Exception {
    var directory = Files.createDirectories(site.resolve("receipts/r-000000000001"));
    Files.writeString(directory.resolve("receipt.json"), receipt());
    try (var input = getClass().getResourceAsStream("/contracts/receipt/live-gate4/request.json")) {
      assertNotNull(input);
      Files.copy(input, directory.resolve("request.json"));
    }
    var plan = Files.createDirectories(site.resolve(".ae/plans/" + PLAN));
    Files.writeString(plan.resolve("manifest.json"), "{}");

    var inspected = ReceiptInspection.inspect(site, "r-000000000001");
    assertNotNull(inspected.receipt(), inspected.reason());
    assertEquals("done", inspected.receipt().state());
    assertEquals(PLAN, inspected.receipt().planId());
    var catalog = SiteArtifacts.read(site);
    assertEquals("done", catalog.receipts().getFirst().state());
    assertTrue(catalog.plans().getFirst().applied());
  }

  @Test
  void rollbackOrderCannotContainDuplicatesOrNegativeOrOversizedIndexes() throws Exception {
    var parsed = Json.object(Json.parse(receipt()));
    for (var order : List.of(List.of(1L, 1L), List.of(-1L), List.of(2000000L))) {
      var invalid = new LinkedHashMap<String, Object>(parsed);
      invalid.put("rollback_order", order);
      assertThrows(IllegalArgumentException.class, () -> ReceiptSchema.validate(invalid));
    }
  }
}
