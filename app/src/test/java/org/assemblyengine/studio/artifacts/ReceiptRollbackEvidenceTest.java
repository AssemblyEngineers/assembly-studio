package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Status;
import org.assemblyengine.studio.contracts.RollbackLeft.Cause;
import org.assemblyengine.studio.contracts.RollbackLeft.Cell;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReceiptRollbackEvidenceTest {
  private static final String APPLY = "r-000000000001";
  private static final String ROLLBACK = "r-000000000002";
  private static final String PLAN = "p-0d8de32b011a9134";
  private static final String DIMENSION = "minecraft:overworld";
  private static final String INDEX_AFTER = "sha256:" + "a".repeat(64);
  private static final List<Long> ORDER = List.of(1L, 0L, 2L);
  private static final List<Long> SLAB = List.of(0L, 1L, 0L);
  private static final List<Long> LANTERN = List.of(1L, 1L, 0L);
  private static final List<Long> BANK = List.of(-8L, 0L, 1L);
  private static final List<Long> SAND = List.of(7L, 0L, 0L);
  private static final List<Long> WATER = List.of(5L, 2L, 0L);
  private static final Map<String, Object> AIR = content("air", Map.of());
  private static final Map<String, Object> SLAB_BLOCK =
      content("oak_slab", Map.of("type", "top", "waterlogged", "true"));
  private static final Map<String, Object> LANTERN_BLOCK =
      content("lantern", Map.of("hanging", "false"));
  private static final Map<String, Object> BANK_BLOCK = content("stone", Map.of());
  private static final Map<String, Object> SAND_BLOCK = content("sand", Map.of());
  private static final Map<String, Object> WATER_BLOCK = content("water", Map.of("level", "0"));
  private static final List<List<Map<String, Object>>> APPLY_UNITS =
      List.of(
          List.of(cell(SLAB, SLAB_BLOCK, AIR), cell(LANTERN, LANTERN_BLOCK, AIR)),
          List.of(cell(BANK, BANK_BLOCK, AIR), cell(SAND, SAND_BLOCK, AIR)),
          List.of(cell(WATER, WATER_BLOCK, AIR)));
  private static final List<Map<String, Object>> RESTORE_STRUCTURE =
      List.of(cell(LANTERN, AIR, LANTERN_BLOCK), cell(SLAB, AIR, SLAB_BLOCK));
  private static final List<Map<String, Object>> RESTORE_BANK =
      List.of(cell(SAND, AIR, SAND_BLOCK), cell(BANK, AIR, BANK_BLOCK));
  private static final List<Map<String, Object>> RESTORE_WATER =
      List.of(cell(WATER, AIR, WATER_BLOCK));
  private static final List<Map<String, Object>> LEFT_BANK =
      List.of(left(SAND, "unit"), left(BANK, "support"));
  private static final List<Map<String, Object>> LEFT_ALL =
      List.of(
          left(SAND, "unit"),
          left(BANK, "support"),
          left(SLAB, "changed"),
          left(LANTERN, "unit"),
          left(WATER, "changed"));

  private static final Map<String, Object> STAIRS =
      content("oak_stairs", Map.of("shape", "straight"));
  private static final Map<String, Object> TURNED =
      content("oak_stairs", Map.of("shape", "outer_left"));

  @TempDir Path temp;
  private final Map<String, Object> masks = new HashMap<>();

  @Test
  void readsInverseAirAndFlowingWaterAlongsideOrdinaryCells() throws IOException {
    var flowing = content("water", Map.of("level", "15"));
    save(
        APPLY,
        "apply",
        Map.of("state", "rolled_back", "running_water", List.of(0L)),
        List.of(
            List.of(
                cell(BANK, BANK_BLOCK, AIR),
                cell(SAND, SAND_BLOCK, flowing),
                cell(WATER, AIR, WATER_BLOCK))));
    saveRollback(
        Map.of("running_water", List.of(0L)),
        List.of(
            List.of(
                cell(WATER, WATER_BLOCK, AIR),
                inverse(SAND, flowing, SAND_BLOCK),
                inverse(BANK, AIR, BANK_BLOCK))));
    assertEquals(
        ReceiptInspection.Status.UNVERIFIED, ReceiptInspection.inspect(site(), ROLLBACK).status());
    assertRecorded();
    var outcome = MutationArtifactInspection.receipt(site(), ROLLBACK);
    assertTrue(outcome.available(), outcome.refusal());
    assertEquals(3, outcome.metadata().cells().orElseThrow());
    assertEquals(1, outcome.metadata().clearedCells().orElseThrow());
  }

  @Test
  void checksRunningWaterOrdinalsAcrossUnitsAndWithinThem() throws IOException {
    saveApply(Map.of("running_water", List.of(0L, 2L, 4L)));
    assertRecorded();
    for (Object invalid :
        List.of(
            List.of(),
            List.of(-1L),
            List.of(0L, 0L),
            List.of(2L, 1L),
            List.of(5L),
            List.of(Long.MAX_VALUE),
            List.of("1"),
            "0")) {
      saveApply(Map.of("running_water", invalid));
      assertMalformedRequest(APPLY);
    }
    save(APPLY, "apply", Map.of("running_water", List.of(0L)), List.of());
    assertMalformedRequest(APPLY);
    save(
        APPLY,
        "apply",
        Map.of("running_water", List.of(1L)),
        List.of(List.of(cell(BANK, BANK_BLOCK, AIR)), List.of(cell(SAND, AIR, SAND_BLOCK))));
    assertMalformedRequest(APPLY);
    saveApply(Map.of());
    saveRollback(
        Map.of("running_water", List.of(0L)),
        List.of(RESTORE_WATER, RESTORE_BANK, RESTORE_STRUCTURE));
    assertMalformedRequest(ROLLBACK);
  }

  @Test
  void onlyLegacyRollbacksCanSubstituteFlowingWaterAtMarkedWrites() throws IOException {
    var units = List.of(List.of(cell(BANK, BANK_BLOCK, AIR), cell(SAND, SAND_BLOCK, AIR)));
    var water = cell(SAND, content("water", Map.of("level", "1")), SAND_BLOCK);
    var cells = List.of(List.of(water, cell(BANK, AIR, BANK_BLOCK)));
    save(APPLY, "apply", Map.of("running_water", List.of(1L)), units);
    saveRollback(Map.of(), cells);
    assertRecorded();

    saveRollback(Map.of(), List.of(List.of(water, inverse(BANK, AIR, BANK_BLOCK))));
    assertMalformed("Invalid rollback request");
    saveRollback(Map.of(), cells);
    save(APPLY, "apply", Map.of("running_water", List.of(0L)), units);
    assertMalformed("Invalid rollback request");
  }

  @Test
  void takesGrassMyceliumAndDirtForOneAnotherWhereTheApplyWroteOneOfThem() throws IOException {
    var grass = content("grass_block", Map.of("snowy", "false"));
    var dirt = content("dirt", Map.of());
    var turned =
        List.of(
            dirt,
            content("mycelium", Map.of("snowy", "false")),
            content("grass_block", Map.of("snowy", "true")));
    for (var written : List.of(grass, dirt)) {
      save(APPLY, "apply", Map.of(), List.of(List.of(cell(BANK, BANK_BLOCK, written))));
      for (var found : turned) {
        saveRollback(Map.of(), List.of(List.of(cell(BANK, found, BANK_BLOCK))));
        assertRecorded();
      }
    }
  }

  @Test
  void refusesEveryOtherExpectationAroundTurnedSoil() throws IOException {
    var grass = content("grass_block", Map.of("snowy", "false"));
    var dirt = content("dirt", Map.of());
    var payload = Map.of("block", "minecraft:dirt", "properties", Map.of(), "payload", "AAAA");
    for (var found :
        List.of(
            content("coarse_dirt", Map.of()),
            content("podzol", Map.of("snowy", "false")),
            content("stone", Map.of()),
            AIR,
            content("water", Map.of("level", "1")),
            content("dirt", Map.of("moisture", "0")),
            payload)) {
      assertRefused(grass, found);
    }
    // What the apply wrote is held to the same limits as what the cell holds now.
    assertRefused(BANK_BLOCK, dirt);
    assertRefused(content("coarse_dirt", Map.of()), dirt);
    assertRefused(content("grass_block", Map.of("moisture", "0")), dirt);
    assertRefused(payload, grass);
  }

  private void assertRefused(Map<String, Object> written, Map<String, Object> found)
      throws IOException {
    save(APPLY, "apply", Map.of(), List.of(List.of(cell(BANK, BANK_BLOCK, written))));
    saveRollback(Map.of(), List.of(List.of(cell(BANK, found, BANK_BLOCK))));
    assertMalformed("Invalid rollback request");
  }

  @Test
  void readsAHistoryThatGoesOnAfterARollbackOfTurnedSoil() throws IOException {
    var grass = content("grass_block", Map.of("snowy", "false"));
    var dirt = content("dirt", Map.of());
    var apply = List.of(List.of(cell(BANK, BANK_BLOCK, grass)));
    var rollback = List.of(List.of(cell(BANK, dirt, BANK_BLOCK)));
    save(APPLY, "apply", Map.of("state", "rolled_back"), apply);
    saveRollback(Map.of(), rollback);
    save("r-000000000003", "apply", Map.of("state", "rolled_back"), apply);
    save("r-000000000004", "rollback", Map.of("rolls_back", "r-000000000003"), rollback);
    save("r-000000000005", "apply", Map.of(), apply);
    assertRecorded();
  }

  @Test
  void readsRunningWaterAndTurnedSoilInOneRollback() throws IOException {
    var grass = content("grass_block", Map.of("snowy", "false"));
    var dirt = content("dirt", Map.of());
    var flowing = content("water", Map.of("level", "1"));
    var units =
        List.of(List.of(cell(BANK, BANK_BLOCK, grass)), List.of(cell(SAND, SAND_BLOCK, AIR)));
    save(APPLY, "apply", Map.of("running_water", List.of(1L)), units);
    var water = cell(SAND, flowing, SAND_BLOCK);
    saveRollback(Map.of(), List.of(List.of(water), List.of(cell(BANK, dirt, BANK_BLOCK))));
    assertRecorded();

    // A request that names the apply's transaction holds the apply's exact writes, and the mod
    // admits the water there, so it has to leave turned soil where it is.
    var proven = inverse(SAND, AIR, SAND_BLOCK);
    saveRollback(Map.of("left", List.of(left(BANK, "changed"))), List.of(List.of(proven)));
    assertRecorded();
    saveRollback(Map.of(), List.of(List.of(proven), List.of(cell(BANK, dirt, BANK_BLOCK))));
    assertMalformed("Invalid rollback request");
  }

  @Test
  void refusesInverseReferencesOnAppliesOrToAnotherTransaction() throws IOException {
    var inverse = inverse(BANK, AIR, BANK_BLOCK);
    save(APPLY, "apply", Map.of(), List.of(List.of(inverse)));
    assertMalformedRequest(APPLY);

    save(APPLY, "apply", Map.of(), List.of(List.of(cell(BANK, BANK_BLOCK, AIR))));
    for (Object wrong : List.of("tx-" + "a".repeat(64), "bad", 1L)) {
      inverse.put("running_water_of", wrong);
      saveRollback(Map.of(), List.of(List.of(inverse)));
      assertMalformedRequest(ROLLBACK);
    }
  }

  @Test
  void refusesIneligibleOrSubstitutedInverseExpectations() throws IOException {
    for (var expect :
        List.of(
            WATER_BLOCK,
            BANK_BLOCK,
            content("water", Map.of("level", "16")),
            content("water", Map.of("level", "01")),
            content("water", Map.of("level", "1", "extra", "true")),
            content("air", Map.of("extra", "true")),
            Map.<String, Object>of(
                "block", "minecraft:air", "properties", Map.of(), "payload", "AAAA"))) {
      save(APPLY, "apply", Map.of(), List.of(List.of(cell(BANK, BANK_BLOCK, expect))));
      saveRollback(Map.of(), List.of(List.of(inverse(BANK, expect, BANK_BLOCK))));
      assertMalformedRequest(ROLLBACK);
    }
    save(APPLY, "apply", Map.of(), List.of(List.of(cell(BANK, BANK_BLOCK, AIR))));
    saveRollback(
        Map.of(),
        List.of(List.of(inverse(BANK, content("water", Map.of("level", "1")), BANK_BLOCK))));
    assertMalformed("Invalid rollback request");
  }

  @Test
  void keepsUnknownInverseCellMembersUnsupported() throws IOException {
    save(APPLY, "apply", Map.of(), List.of(List.of(cell(BANK, BANK_BLOCK, AIR))));
    var inverse = inverse(BANK, AIR, BANK_BLOCK);
    inverse.put("extra", true);
    saveRollback(Map.of(), List.of(List.of(inverse)));
    assertEquals(
        ReceiptInspection.Status.UNSUPPORTED, ReceiptInspection.inspect(site(), ROLLBACK).status());
    assertEquals(Status.UNSUPPORTED, ReceiptStoreInspection.inspect(site()).status());
  }

  private void assertMalformedRequest(String id) throws IOException {
    assertEquals(
        ReceiptInspection.Status.MALFORMED, ReceiptInspection.inspect(site(), id).status());
    assertEquals(Status.MALFORMED, ReceiptStoreInspection.inspect(site()).status());
  }

  private static Map<String, Object> inverse(
      List<Long> at, Map<String, Object> expect, Map<String, Object> write) {
    var inverse = new HashMap<>(cell(at, expect, write));
    inverse.put(
        "running_water_of",
        "tx-" + ArtifactSha256.hexDigest((PLAN + ":" + APPLY).getBytes(StandardCharsets.UTF_8)));
    return inverse;
  }

  @Test
  void usesRecordedUnitOrderAndReversesCellsWithinUnits() throws IOException {
    saveApply(Map.of("rollback_order", ORDER));
    saveRollback(Map.of(), List.of(RESTORE_BANK, RESTORE_STRUCTURE, RESTORE_WATER));
    assertRecorded();

    saveRollback(Map.of(), List.of(RESTORE_WATER, RESTORE_BANK, RESTORE_STRUCTURE));
    assertMalformed("Invalid rollback request");

    saveRollback(Map.of(), List.of(RESTORE_BANK, RESTORE_STRUCTURE.reversed(), RESTORE_WATER));
    assertMalformed("Invalid rollback request");
  }

  @Test
  void checksPermutationEvenBeforeARollbackExists() throws IOException {
    for (var order :
        List.of(List.of(), List.of(0L, 1L), List.of(0L, 1L, 3L), List.of(0L, 1L, 2L, 3L))) {
      // A prepared receipt has a request but no result to trigger further validation.
      saveApply(Map.of("rollback_order", order, "state", "prepared"));
      assertMalformed("Invalid rollback order");
      var inspected = ReceiptInspection.inspect(site(), APPLY);
      assertEquals(ReceiptInspection.Status.MALFORMED, inspected.status());
      assertTrue(inspected.reason().contains("rollback order"), inspected.reason());
    }
    saveApply(Map.of("rollback_order", ORDER, "state", "prepared"));
    assertEquals(
        ReceiptInspection.Status.UNVERIFIED, ReceiptInspection.inspect(site(), APPLY).status());
    saveApply(Map.of("state", "prepared"));
    assertEquals(
        ReceiptInspection.Status.UNVERIFIED, ReceiptInspection.inspect(site(), APPLY).status());
  }

  @Test
  void acceptsRollbackOfRemainingUnitsWithRecordedOrder() throws IOException {
    saveApply(Map.of("rollback_order", ORDER, "stage", 2L));
    saveRollback(Map.of("left", LEFT_BANK), List.of(RESTORE_STRUCTURE, RESTORE_WATER));
    assertTrue(assertRecorded().receipts().getLast().hasRequest());
    var inspected = ReceiptInspection.inspect(site(), ROLLBACK);
    assertEquals(ReceiptInspection.Status.UNVERIFIED, inspected.status());
    assertEquals(
        List.of(new Cell(7, 0, 0, Cause.UNIT), new Cell(-8, 0, 1, Cause.SUPPORT)),
        inspected.receipt().left().cells());
  }

  @Test
  void usesReverseUnitOrderWithoutRecordedOrder() throws IOException {
    saveApply(Map.of());
    saveRollback(Map.of("left", LEFT_BANK), List.of(RESTORE_WATER, RESTORE_STRUCTURE));
    assertRecorded();

    saveRollback(Map.of("left", LEFT_BANK), List.of(RESTORE_STRUCTURE, RESTORE_WATER));
    assertMalformed("Invalid rollback request");
  }

  @Test
  void rejectsRequestsThatSendLeftUnitsOrOmitUnlistedUnits() throws IOException {
    saveApply(Map.of("rollback_order", ORDER));
    saveRollback(
        Map.of("left", LEFT_BANK), List.of(RESTORE_BANK, RESTORE_STRUCTURE, RESTORE_WATER));
    assertMalformed("Invalid rollback request");

    saveRollback(Map.of(), List.of(RESTORE_STRUCTURE, RESTORE_WATER));
    assertMalformed("Invalid rollback request");

    saveRollback(Map.of("left", LEFT_ALL), List.of(RESTORE_WATER));
    assertMalformed("Invalid rollback request");
  }

  @Test
  void rejectsLeftCellsOutsideTheApplyOrInsideAPartialUnit() throws IOException {
    saveApply(Map.of("rollback_order", ORDER));
    saveRollback(Map.of("left", List.of(left(List.of(0L, -1L, 0L), "changed"))), List.of());
    assertMalformed("Rollback leaves an unknown apply cell");

    saveRollback(Map.of("left", List.of(left(SAND, "changed"))), List.of());
    assertMalformed("Rollback leaves part of an apply unit");
  }

  @Test
  void repeatedApplyPositionCannotAccountForASecondLeftPosition() throws IOException {
    var cell = cell(SAND, SAND_BLOCK, AIR);
    save(APPLY, "apply", Map.of(), List.of(List.of(cell, cell)));
    saveRollback(Map.of("left", LEFT_BANK), List.of());
    assertMalformed("Rollback leaves a repeated apply cell");
  }

  @Test
  void acceptsIndexOnlyRollbackWhenEveryCellIsLeft() throws IOException {
    saveApply(Map.of("rollback_order", ORDER, "state", "rolled_back"));
    saveRollback(Map.of("left", LEFT_ALL), List.of());
    var result = assertRecorded();
    assertFalse(result.receipts().getLast().hasRequest());
    assertEquals(
        INDEX_AFTER,
        result
            .acceptedReceipts()
            .orElseThrow()
            .receipts()
            .get(ROLLBACK)
            .indexAfter()
            .orElseThrow());
  }

  @Test
  void checksIndexOnlyRollbackDimensionAndCoverage() throws IOException {
    saveApply(Map.of("rollback_order", ORDER));
    saveRollback(Map.of("left", LEFT_BANK), List.of());
    assertMalformed("Index-only rollback must leave every apply cell");

    saveRollback(Map.of(), List.of());
    assertMalformed("Index-only rollback must leave every apply cell");

    saveRollback(Map.of("left", LEFT_ALL, "dimension", "minecraft:the_nether"), List.of());
    assertMalformed("Invalid rollback relationship");
  }

  @Test
  void rejectsRequestOrLeftCellsWhenTheApplyIsIndexOnly() throws IOException {
    save(APPLY, "apply", Map.of(), List.of());
    saveRollback(Map.of(), List.of(RESTORE_WATER));
    assertMalformed("Invalid rollback relationship");

    saveRollback(Map.of("left", LEFT_ALL), List.of());
    assertMalformed("Invalid rollback relationship");
  }

  // Plants: holding a rollback to the apply's mask with one appended property calls each of the
  // first two rollbacks malformed, though the pinned Engine writes them.
  @Test
  void takesARollbackThatPredictsAsTheApplyDidOrNamesThoseAsOwned() throws IOException {
    var units = List.of(List.of(cell(SLAB, AIR, STAIRS)));
    var undo = List.of(List.of(cell(SLAB, STAIRS, AIR)));
    masked(APPLY, mask(List.of("waterlogged"), List.of("shape")));
    save(APPLY, "apply", Map.of(), units);

    // A server of protocol 0.2.0 takes no predicted properties.
    masked(ROLLBACK, mask(List.of("waterlogged", "shape"), List.of()));
    saveRollback(Map.of(), undo);
    assertRecorded();
    // The pack data may add a corner and a post to the predicted ones.
    masked(ROLLBACK, mask(List.of("waterlogged"), List.of("shape", "up", "north")));
    saveRollback(Map.of(), undo);
    assertRecorded();

    for (var wrong :
        List.of(
            mask(List.of("waterlogged"), List.of()),
            mask(List.of("shape", "waterlogged"), List.of()),
            mask(List.of("waterlogged"), List.of("up")),
            mask(List.of("waterlogged"), List.of("shape", "up", "north", "east")),
            mask(List.of(), List.of("shape")))) {
      masked(ROLLBACK, wrong);
      saveRollback(Map.of(), undo);
      assertMalformed("Invalid rollback request");
    }
  }

  // Plant: forgetting which blocks a write turns over itself asks for the predicted property back
  // and calls this rollback malformed.
  @Test
  void leavesPredictedPropertiesOutForABlockTheApplyWroteOverItself() throws IOException {
    var units = List.of(List.of(cell(SLAB, STAIRS, TURNED)));
    masked(APPLY, mask(List.of("waterlogged"), List.of("shape")));
    save(APPLY, "apply", Map.of(), units);

    masked(ROLLBACK, mask(List.of("waterlogged"), List.of()));
    saveRollback(Map.of(), List.of(List.of(cell(SLAB, TURNED, STAIRS))));
    assertRecorded();
    // One property more may be the post of the block, two may not be: the block was not reopened.
    masked(ROLLBACK, mask(List.of("waterlogged", "up", "north"), List.of()));
    saveRollback(Map.of(), List.of(List.of(cell(SLAB, TURNED, STAIRS))));
    assertMalformed("Invalid rollback request");
  }

  // Plant: asking for every owned property to stay owned calls this rollback malformed.
  @Test
  void takesARollbackThatPredictsAPropertyTheApplyOwned() throws IOException {
    masked(APPLY, mask(List.of("waterlogged", "half"), List.of("shape")));
    save(APPLY, "apply", Map.of(), List.of(List.of(cell(SLAB, AIR, STAIRS))));

    masked(ROLLBACK, mask(List.of("waterlogged"), List.of("shape", "half")));
    saveRollback(Map.of(), List.of(List.of(cell(SLAB, STAIRS, AIR))));
    assertRecorded();
  }

  // Plant: never counting a block as reopened allows one property more and calls the first
  // rollback malformed.
  @Test
  void letsARollbackThatLeavesABlocksWriteOverItselfAddTwoProperties() throws IOException {
    // The apply turns one stair and places another. The rollback leaves the turned one, so it no
    // longer writes the block over itself.
    var units = List.of(List.of(cell(SLAB, STAIRS, TURNED)), List.of(cell(BANK, AIR, STAIRS)));
    masked(APPLY, mask(List.of("waterlogged"), List.of("shape")));
    save(APPLY, "apply", Map.of(), units);
    var left = Map.of("left", List.of(left(SLAB, "changed")));
    var undo = List.of(List.of(cell(BANK, STAIRS, AIR)));

    masked(ROLLBACK, mask(List.of("waterlogged", "up", "north"), List.of()));
    saveRollback(left, undo);
    assertRecorded();
    masked(ROLLBACK, mask(List.of("waterlogged", "up", "north", "east"), List.of()));
    saveRollback(left, undo);
    assertMalformed("Invalid rollback request");
  }

  private void masked(String receipt, Map<String, Object> mask) {
    masks.put(receipt, Map.of("minecraft:oak_stairs", mask));
  }

  private static Map<String, Object> mask(List<String> properties, List<String> predicted) {
    var mask = new HashMap<String, Object>();
    mask.put("fields", List.of());
    mask.put("properties", properties);
    mask.put("transition", List.of());
    if (!predicted.isEmpty()) mask.put("predicted", predicted);
    return mask;
  }

  private ReceiptStoreInspection.Result assertRecorded() throws IOException {
    var result = ReceiptStoreInspection.inspect(site());
    assertEquals(Status.RECORDED, result.status(), result.reason());
    return result;
  }

  private void assertMalformed(String reason) throws IOException {
    var result = ReceiptStoreInspection.inspect(site());
    assertEquals(Status.MALFORMED, result.status(), result.reason());
    assertEquals(reason, result.reason());
    assertTrue(result.acceptedReceipts().isEmpty());
  }

  private void saveApply(Map<String, ?> members) throws IOException {
    save(APPLY, "apply", members, APPLY_UNITS);
  }

  private void saveRollback(Map<String, ?> members, List<List<Map<String, Object>>> units)
      throws IOException {
    var rollback = new HashMap<String, Object>(members);
    rollback.put("rolls_back", APPLY);
    save(ROLLBACK, "rollback", rollback, units);
  }

  private void save(
      String id, String kind, Map<String, ?> members, List<List<Map<String, Object>>> units)
      throws IOException {
    Path directory = Files.createDirectories(site().resolve("receipts").resolve(id));
    var receipt = new HashMap<String, Object>();
    receipt.put("receipt_id", id);
    receipt.put("kind", kind);
    receipt.put("plan_id", PLAN);
    receipt.put("server", "sandbox");
    receipt.put("state", "done");
    receipt.put("index", Map.of("after", INDEX_AFTER));
    if (units.isEmpty()) {
      Files.deleteIfExists(directory.resolve("request.json"));
      receipt.put("dimension", DIMENSION);
    } else {
      saveRequest(directory, receipt, id, units, masks.getOrDefault(id, Map.of()));
    }
    receipt.putAll(members);
    if ("prepared".equals(receipt.get("state"))) {
      receipt.remove("index");
      receipt.remove("result");
    }
    Files.writeString(directory.resolve("receipt.json"), CanonicalJson.encode(receipt));
  }

  private static void saveRequest(
      Path directory,
      Map<String, Object> receipt,
      String id,
      List<List<Map<String, Object>>> units,
      Object masks)
      throws IOException {
    String key = PLAN + ":" + id;
    String request =
        CanonicalJson.encode(
            Map.of(
                "dimension", DIMENSION,
                "key", key,
                "masks", masks,
                "not_after_tick", 1000L,
                "units", units));
    Files.writeString(directory.resolve("request.json"), request);
    String fingerprint = ArtifactSha256.fingerprint(request.getBytes(StandardCharsets.UTF_8));
    long cells = units.stream().mapToLong(List::size).sum();
    receipt.put("request", fingerprint);
    receipt.put(
        "result",
        Map.of(
            "cells", cells,
            "finished_tick", 100L,
            "id", "tx-" + ArtifactSha256.hexDigest(key.getBytes(StandardCharsets.UTF_8)),
            "key", key,
            "request", fingerprint,
            "state", "done",
            "written", cells));
  }

  private Path site() throws IOException {
    return temp.toRealPath();
  }

  private static Map<String, Object> content(String block, Map<String, String> properties) {
    return Map.of("block", "minecraft:" + block, "properties", properties);
  }

  private static Map<String, Object> cell(
      List<Long> at, Map<String, Object> expect, Map<String, Object> write) {
    return Map.of("at", at, "expect", expect, "write", write);
  }

  private static Map<String, Object> left(List<Long> at, String cause) {
    return Map.of("at", at, "cause", cause);
  }
}
