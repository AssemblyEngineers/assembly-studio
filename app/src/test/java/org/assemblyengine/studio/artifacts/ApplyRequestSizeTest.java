package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Each limit is set from the bytes of a whole request written as the engine writes one.
class ApplyRequestSizeTest {
  private static final String PLAN = "p-0123456789abcdef";
  private static final String DIMENSION = "minecraft:overworld";
  private static final Map<String, Object> AIR =
      Map.of("block", "minecraft:air", "properties", Map.of());
  private static final Map<String, Object> STONE =
      Map.of("block", "minecraft:stone", "properties", Map.of());
  private static final int MANY = ApplyRequestSize.MOST_CELLS;
  // Enough that the shortest other members of a request are under a 64th of it, as at full size.
  private static final int CELLS = 200;

  @TempDir Path plan;

  /// A unit of two cells written, then a unit for each cell after them, the last of which is
  /// cleared.
  @BeforeEach
  void write() throws IOException {
    var cells = new ArrayList<>();
    var units = new ArrayList<>();
    units.add(List.of(at(0), at(1)));
    for (int x = 0; x < CELLS; x++) {
      cells.add(
          x == CELLS - 1
              ? Map.of("at", at(x), "from", STONE, "kind", "clear")
              : Map.of("at", at(x), "from", AIR, "kind", "write", "to", STONE));
      if (x >= 2) units.add(List.of(at(x)));
    }
    Files.createDirectories(plan.resolve("cells"));
    Files.writeString(plan.resolve("cells/c.0.0.json"), CanonicalJson.encode(cells));
    Files.writeString(plan.resolve("order.json"), CanonicalJson.encode(Map.of("units", units)));
  }

  @Test
  void aRequestIsRefusedOnlyPastTheBytesTheEngineWouldSend() throws IOException {
    long sent = request(units(0, CELLS));

    assertEquals(ApplyRequestSize.Verdict.CLOSE_IN_BYTES, judge(List.of(), sent, MANY).verdict());
    assertEquals(ApplyRequestSize.Verdict.OVER_BYTES, judge(List.of(), sent - 1, MANY).verdict());
    assertEquals(ApplyRequestSize.Verdict.FITS, judge(List.of(), 2 * sent, MANY).verdict());
  }

  @Test
  void theLargestStageCounts() throws IOException {
    // The first stage holds the first 50 units, which are 51 cells, and the second the rest.
    long first = request(units(0, 51));
    long second = request(units(51, CELLS));
    var stages = List.of(50L, CELLS - 1L - 50);

    assertTrue(second > first);
    assertEquals(
        new ApplyRequestSize.Result(ApplyRequestSize.Verdict.CLOSE_IN_BYTES, 1),
        judge(stages, second, MANY));
    assertEquals(
        new ApplyRequestSize.Result(ApplyRequestSize.Verdict.OVER_BYTES, 1),
        judge(stages, second - 1, MANY));
    assertEquals(ApplyRequestSize.Verdict.FITS, judge(stages, 2 * second, MANY).verdict());
  }

  @Test
  void theCellsOfARequestAreCounted() throws IOException {
    assertEquals(ApplyRequestSize.Verdict.FITS, judge(List.of(), 1 << 20, CELLS).verdict());
    assertEquals(
        ApplyRequestSize.Verdict.OVER_CELLS, judge(List.of(), 1 << 20, CELLS - 1).verdict());
    var stages = List.of(50L, CELLS - 1L - 50);
    assertEquals(ApplyRequestSize.Verdict.FITS, judge(stages, 1 << 20, CELLS - 51).verdict());
    assertEquals(
        new ApplyRequestSize.Result(ApplyRequestSize.Verdict.OVER_CELLS, 1),
        judge(stages, 1 << 20, CELLS - 52));
  }

  /// The units of the cells from `from` to before `to`, as a request lists them.
  private static List<Object> units(int from, int to) {
    var units = new ArrayList<>();
    if (from == 0) units.add(List.of(sent(0), sent(1)));
    for (int x = Math.max(2, from); x < to; x++)
      units.add(List.of(x == CELLS - 1 ? cleared(x) : sent(x)));
    return units;
  }

  /// A plan that only releases ownership writes and clears nothing.
  @Test
  void aPlanWithNoFolderOfCellsFits() throws IOException {
    Files.delete(plan.resolve("cells/c.0.0.json"));
    Files.delete(plan.resolve("cells"));

    assertEquals(
        ApplyRequestSize.Result.FITS,
        ApplyRequestSize.of(plan, PLAN, DIMENSION, 0, List.of(), 1 << 20, MANY));
  }

  @Test
  void aFileOrALinkInPlaceOfTheFolderOfCellsFails() throws IOException {
    Path cells = plan.resolve("cells");
    Path moved = Files.move(cells, plan.resolve("moved"));
    Files.writeString(cells, "not a folder");
    assertThrows(IOException.class, () -> judge(List.of(), 1 << 20, MANY));

    Files.delete(cells);
    Files.createSymbolicLink(cells, moved);
    assertThrows(IOException.class, () -> judge(List.of(), 1 << 20, MANY));
  }

  private ApplyRequestSize.Result judge(List<Long> stages, long mostBytes, int mostCells)
      throws IOException {
    return ApplyRequestSize.of(plan, PLAN, DIMENSION, CELLS, stages, mostBytes, mostCells);
  }

  private static List<Object> at(int x) {
    return List.of((long) x, 0L, 0L);
  }

  private static Map<String, Object> sent(int x) {
    return Map.of("at", at(x), "expect", AIR, "write", STONE);
  }

  private static Map<String, Object> cleared(int x) {
    return Map.of("at", at(x), "expect", STONE, "write", AIR);
  }

  private static long request(List<?> units) {
    var request =
        Map.of(
            "dimension",
            DIMENSION,
            "key",
            PLAN + ":r-000000000001",
            "masks",
            Map.of(),
            "not_after_tick",
            0L,
            "units",
            units);
    return CanonicalJson.encode(request).getBytes(StandardCharsets.UTF_8).length;
  }
}
