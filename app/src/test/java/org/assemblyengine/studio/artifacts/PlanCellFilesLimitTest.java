package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.artifacts.PlanCells.Content;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlanCellFilesLimitTest {
  private static final String AIR = "{\"block\":\"minecraft:air\",\"properties\":{}}";
  private static final String STONE = "{\"block\":\"minecraft:stone\",\"properties\":{}}";
  private static final String OWNER = "{\"element\":\"a\",\"role\":\"core:base\"}";
  private static final String CONFIRM =
      "{\"at\":[161,0,0],\"from\":%s,\"kind\":\"confirm\",\"owner\":%s}".formatted(AIR, OWNER);
  private static final String CONFLICT =
      "{\"at\":[32,0,0],\"elements\":[\"a\",\"b\"],\"kind\":\"conflict\"}";
  private static final String INVALID_CELL = "{\"at\":[0,0,0],\"kind\":\"melt\"}";

  @TempDir Path plan;

  @Test
  void keepsLexicalFileOrderAndCountsThroughTheFirstOmittedChange() throws IOException {
    file("c.3.0.json", INVALID_CELL);
    file("c.2.0.json", CONFLICT, write(2147483648L), CONFLICT);
    file("c.10.0.json", write(160), CONFIRM);

    var result = PlanCellFiles.read(plan, 1);

    assertEquals(PlanCellFiles.Status.AVAILABLE, result.status(), result.reason());
    assertEquals(
        List.of(
            new PlanCellFiles.Change(
                160,
                0,
                0,
                "a",
                new Content("minecraft:air", Map.of(), null),
                new Content("minecraft:stone", Map.of(), null))),
        result.cells());
    assertTrue(result.truncated());
    assertEquals(1, result.confirmed());
    assertEquals(1, result.conflicts());
  }

  @Test
  void validatesTheWholeCurrentFileBeforeProjectingItsCells() throws IOException {
    file("c.0.0.json", write(0), INVALID_CELL);

    var result = PlanCellFiles.read(plan, 0);

    assertEquals(PlanCellFiles.Status.UNAVAILABLE, result.status());
    assertTrue(result.cells().isEmpty());
  }

  private void file(String name, String... cells) throws IOException {
    Path folder = Files.createDirectories(plan.resolve("cells"));
    Files.writeString(folder.resolve(name), "[" + String.join(",", cells) + "]");
  }

  private static String write(long x) {
    return "{\"at\":[%d,0,0],\"from\":%s,\"kind\":\"write\",\"owner\":%s,\"to\":%s}"
        .formatted(x, AIR, OWNER, STONE);
  }
}
