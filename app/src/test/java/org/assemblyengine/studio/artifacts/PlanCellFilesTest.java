package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlanCellFilesTest {
  @TempDir Path plan;

  private static final String AIR = "{\"block\":\"minecraft:air\",\"properties\":{}}";
  private static final String STONE = "{\"block\":\"minecraft:stone\",\"properties\":{}}";
  private static final String OWNER = "{\"element\":\"a\",\"role\":\"core:base\"}";

  private static String write(int x, int y, int z) {
    return "{\"at\":[%d,%d,%d],\"from\":%s,\"kind\":\"write\",\"owner\":%s,\"to\":%s}"
        .formatted(x, y, z, AIR, OWNER, STONE);
  }

  private static String clear(int x, int y, int z) {
    return "{\"at\":[%d,%d,%d],\"from\":%s,\"kind\":\"clear\",\"owner\":%s}"
        .formatted(x, y, z, STONE, OWNER);
  }

  private static String confirm(int x, int y, int z) {
    return "{\"at\":[%d,%d,%d],\"from\":%s,\"kind\":\"confirm\",\"owner\":%s}"
        .formatted(x, y, z, AIR, OWNER);
  }

  private static String conflict(int x, int y, int z) {
    return "{\"at\":[%d,%d,%d],\"elements\":[\"a\",\"b\"],\"kind\":\"conflict\"}"
        .formatted(x, y, z);
  }

  private void file(String name, List<String> cells) throws IOException {
    Files.createDirectories(plan.resolve("cells"));
    Files.writeString(plan.resolve("cells").resolve(name), "[" + String.join(",", cells) + "]");
  }

  @Test
  void readsMoreCellsThanTheSchematicsCapOf4096() throws IOException {
    // Three files of 2,000 cells each, 6,000 together, which the schematic refuses.
    for (int f = 0; f < 3; f++) {
      var cells = new ArrayList<String>();
      for (int i = 0; i < 2000; i++) cells.add(f == 2 ? clear(i, 64, f) : write(i, 64, f));
      file("c." + f + ".0.json", cells);
    }

    var result = PlanCellFiles.read(plan);

    assertEquals(PlanCellFiles.Status.AVAILABLE, result.status());
    assertEquals(6000, result.cells().size());
    assertEquals(4000, result.written());
    assertEquals(2000, result.cleared());
    assertFalse(result.truncated());
    assertTrue(result.cells().size() > PlanDirectoryInspection.MAX_CELLS);
  }

  @Test
  void aCellFileOfTheRetiredGzipLayoutMakesThePlanUnavailable() throws IOException {
    file("c.0.0.json", List.of(write(1, 2, 3)));
    Files.write(plan.resolve("cells/c.1.0.json.gz"), new byte[] {0x1f, (byte) 0x8b});

    var result = PlanCellFiles.read(plan);

    assertEquals(PlanCellFiles.Status.UNAVAILABLE, result.status());
    assertTrue(result.reason().contains("cells/c.1.0.json.gz"), result.reason());
    assertTrue(result.cells().isEmpty());
  }

  /// The agent's runtime makes an empty `.claude/.cc-writes` folder in the folder its shell is in.
  /// The engine reads only files, so the plan's cells are read past it; a file there is refused.
  @Test
  void aToolFolderWithNoFileInTheCellsIsPassedOver() throws IOException {
    file("c.0.0.json", List.of(write(1, 2, 3)));
    Files.createDirectories(plan.resolve("cells/.claude/.cc-writes"));

    var result = PlanCellFiles.read(plan);
    assertEquals(PlanCellFiles.Status.AVAILABLE, result.status(), result.reason());
    assertEquals(1, result.cells().size());

    Files.writeString(plan.resolve("cells/.claude/.cc-writes/x"), "");
    assertEquals(PlanCellFiles.Status.UNAVAILABLE, PlanCellFiles.read(plan).status());
  }

  @Test
  void writtenAndClearedCellsKeepTheirKindAndPosition() throws IOException {
    file("c.0.0.json", List.of(write(1, 2, 3), clear(-4, 5, -6)));

    var cells = PlanCellFiles.read(plan).cells();

    assertEquals(new PlanCellFiles.Change(1, 2, 3, PlanCellFiles.Kind.WRITE), cells.get(0));
    assertEquals(new PlanCellFiles.Change(-4, 5, -6, PlanCellFiles.Kind.CLEAR), cells.get(1));
  }

  @Test
  void confirmedAndConflictingCellsAreCountedNotDrawn() throws IOException {
    file("c.0.0.json", List.of(confirm(0, 0, 0), write(1, 0, 0), conflict(2, 0, 0)));

    var result = PlanCellFiles.read(plan);

    assertEquals(1, result.cells().size());
    assertEquals(1, result.confirmed());
    assertEquals(1, result.conflicts());
  }

  @Test
  void pastTheLimitItKeepsTheCellsReadAndSaysItStopped() throws IOException {
    var cells = new ArrayList<String>();
    for (int i = 0; i < 50; i++) cells.add(write(i, 0, 0));
    file("c.0.0.json", cells);
    file("c.1.0.json", List.of(write(100, 0, 0)));

    var result = PlanCellFiles.read(plan, 20);

    assertEquals(PlanCellFiles.Status.AVAILABLE, result.status());
    assertEquals(20, result.cells().size());
    assertTrue(result.truncated());
    // The cells kept are the first in file order, not a sample.
    assertEquals(19, result.cells().getLast().x());
  }

  @Test
  void aPlanAtExactlyTheLimitIsNotTruncated() throws IOException {
    var cells = new ArrayList<String>();
    for (int i = 0; i < 20; i++) cells.add(write(i, 0, 0));
    file("c.0.0.json", cells);

    var result = PlanCellFiles.read(plan, 20);

    assertEquals(20, result.cells().size());
    assertFalse(result.truncated());
  }

  @Test
  void aPlanWithNoCellFilesIsUnavailableWithAReason() {
    var result = PlanCellFiles.read(plan);

    assertEquals(PlanCellFiles.Status.UNAVAILABLE, result.status());
    assertTrue(result.cells().isEmpty());
    assertFalse(result.reason().isEmpty());
  }

  @Test
  void aFileThatFailsTheSchemaFailsTheWholeRead() throws IOException {
    file("c.0.0.json", List.of(write(0, 0, 0)));
    file("c.1.0.json", List.of("{\"at\":[0,0,0],\"kind\":\"melt\"}"));

    var result = PlanCellFiles.read(plan);

    assertEquals(PlanCellFiles.Status.UNAVAILABLE, result.status());
    assertTrue(result.cells().isEmpty(), "no partial cells are offered as the plan’s");
  }

  @Test
  void aCoordinateBeyondIntRangeIsRefused() throws IOException {
    file("c.0.0.json", List.of(write(0, 0, 0).replace("[0,0,0]", "[9999999999,0,0]")));

    assertEquals(PlanCellFiles.Status.UNAVAILABLE, PlanCellFiles.read(plan).status());
  }

  @Test
  void readsTheRecordedDemoPlanWithItsDocumentedCounts() {
    var demo =
        Path.of("..", "demo", "sites", "neotrains-east", ".ae", "plans", "p-6078b9ce6df0ac89")
            .toAbsolutePath();

    var result = PlanCellFiles.read(demo);

    // The demo plan records 453 written, 140 cleared, 72 confirmed and 35 in conflict.
    assertEquals(PlanCellFiles.Status.AVAILABLE, result.status(), result.reason());
    assertEquals(453, result.written());
    assertEquals(140, result.cleared());
    assertEquals(72, result.confirmed());
    assertEquals(35, result.conflicts());
  }
}
