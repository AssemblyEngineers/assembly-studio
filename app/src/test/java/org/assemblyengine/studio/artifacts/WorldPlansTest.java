package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorldPlansTest {
  private static final String HASH = "sha256:" + "a".repeat(64);
  private static final String GAP = "p-0000000000000000";
  private static final Path REGISTRY =
      Path.of(
          "src/test/resources/contracts/plan-directory/one-box/.ae/plans/p-49bcd844612d72ac/registry.json");
  @TempDir Path root;
  private Path store;
  private Path current;
  private Path history;

  @BeforeEach
  void prepare() throws IOException {
    root = root.toRealPath();
    store = Files.createDirectory(root.resolve(".ae-world"));
    current = store.resolve("plans");
    history = store.resolve("history/legacy/plans");
  }

  private WorldFormat world(Map<String, ?> plans, long receipts) throws IOException {
    var fields =
        new HashMap<String, Object>(Map.of("format", 2L, "world", "hall", "features", List.of()));
    if (!plans.isEmpty() || receipts > 0)
      fields.put(
          "legacy",
          Map.of(
              "assembly",
              "bay",
              "archive",
              HASH,
              "acceptances",
              0L,
              "receipts",
              receipts,
              "plans",
              plans,
              "manifest",
              HASH));
    Files.writeString(store.resolve("format.json"), CanonicalJson.encode(fields));
    return WorldFormat.read(root, "hall", "bay");
  }

  private String plan(boolean imported, String owner, String dimension) throws IOException {
    return plan(imported, owner, dimension, false, false, false);
  }

  private String plan(
      boolean imported,
      String owner,
      String dimension,
      boolean staged,
      boolean conflict,
      boolean blocking)
      throws IOException {
    String prefix = imported ? "" : "bay.";
    var folder = Files.createDirectories((imported ? history : current).resolve("staging"));
    Files.createDirectory(folder.resolve("cells"));
    Files.copy(REGISTRY, folder.resolve("registry.json"));
    var air = Map.of("block", "minecraft:air", "properties", Map.of());
    var stone = Map.of("block", "minecraft:stone", "properties", Map.of());
    var cell =
        Map.of(
            "at",
            List.of(0L, 0L, 0L),
            "kind",
            "write",
            "from",
            air,
            "to",
            stone,
            "owner",
            Map.of("element", owner, "role", "sample:base"),
            "co_owners",
            List.of(prefix + "other"));
    Files.writeString(folder.resolve("cells/c.0.0.json"), CanonicalJson.encode(List.of(cell)));
    Files.writeString(folder.resolve("order.json"), "{\"units\":[[[0,0,0]]]}");
    var files = new HashMap<String, String>();
    if (staged) {
      var second = new HashMap<>(cell);
      second.put("at", List.of(1L, 0L, 0L));
      Files.writeString(
          folder.resolve("cells/c.0.0.json"), CanonicalJson.encode(List.of(cell, second)));
      Files.writeString(folder.resolve("order.json"), "{\"units\":[[[0,0,0]],[[1,0,0]]]}");
      Files.writeString(folder.resolve("stages.json"), "{\"max_cells\":1,\"stages\":[1,1]}");
      files.put("stages.json", RecordReader.fingerprint(folder.resolve("stages.json")));
    }
    if (conflict) {
      var contenders =
          Map.of(
              "at",
              List.of(1L, 0L, 0L),
              "kind",
              "conflict",
              "elements",
              List.of(prefix + "floor", prefix + "other"));
      Files.writeString(
          folder.resolve("cells/c.0.0.json"), CanonicalJson.encode(List.of(cell, contenders)));
    }
    for (String name : List.of("cells/c.0.0.json", "order.json", "registry.json"))
      files.put(name, RecordReader.fingerprint(folder.resolve(name)));
    var fields = new HashMap<String, Object>();
    fields.put("blocking", blocking);
    fields.put("dimension", dimension);
    fields.put("elements", List.of(prefix + "floor", prefix + "other"));
    fields.put("roles", Map.of("sample:base", Map.of("scoped", false, "class", "body")));
    fields.put("model", HASH);
    fields.put("files", files);
    fields.put("data_files", List.of(imported ? "data/shape.bin" : "bay/data/shape.bin"));
    if (!imported) fields.putAll(Map.of("format", 2L, "world", "hall", "assembly", "bay"));
    String id =
        "p-"
            + ArtifactSha256.hexDigest(
                    CanonicalJson.encode(fields).getBytes(StandardCharsets.UTF_8))
                .substring(0, 16);
    fields.put("info", Map.of("snapshot", HASH, "engine", Map.of("build", HASH)));
    fields.put("plan_id", id);
    Files.writeString(folder.resolve("manifest.json"), CanonicalJson.encode(fields));
    Files.move(folder, folder.resolveSibling(id));
    return id;
  }

  private void receipt(String id, boolean imported) throws IOException {
    receipt(id, imported, 1, null);
  }

  private void receipt(String id, boolean imported, int sequence, Long stage) throws IOException {
    var directory = RecordFixtures.apply(root.resolve("staging"), sequence, 1);
    var request = directory.resolve("request.json");
    var file = directory.resolve("receipt.json");
    var fields = new HashMap<>(Json.object(Json.parse(Files.readString(file))));
    String key = id + ":" + RecordFixtures.id(sequence);
    String text = Files.readString(request).replace("p-0123456789abcdef", id);
    if (stage != null) {
      fields.put("stage", stage);
      text = text.replace("[0,0,0]", "[" + stage + ",0,0]");
    }
    Files.writeString(request, text);
    String fingerprint = RecordReader.fingerprint(request);
    fields.put("plan_id", id);
    fields.put("request", fingerprint);
    fields.put(
        "result",
        Map.of(
            "cells",
            1L,
            "finished_tick",
            100L,
            "id",
            RecordReader.transactionId(key),
            "key",
            key,
            "request",
            fingerprint,
            "state",
            "done",
            "written",
            1L));
    if (!imported) fields.putAll(Map.of("format", 2L, "world", "hall", "assembly", "bay"));
    Files.writeString(file, CanonicalJson.encode(fields));
    Files.move(
        directory,
        Files.createDirectories(store.resolve("history/entries")).resolve(directory.getFileName()));
  }

  @Test
  void readsOnePlanPerLookupAndChecksBothStageRequests() throws Exception {
    String id = plan(false, "bay.floor", "minecraft:overworld", true, false, false);
    receipt(id, false, 1, 0L);
    receipt(id, false, 2, 1L);
    var world = world(Map.of(), 0);
    var scope = ArtifactScope.world(world);
    var entries = new TreeMap<String, ReceiptStoreEntry>();
    for (Path directory : ReceiptStoreFiles.receiptDirectories(scope.receipts())) {
      String record = directory.getFileName().toString();
      entries.put(
          record,
          ReceiptStoreEntry.decode(
              record,
              ReceiptStoreFiles.entryFiles(directory),
              RecordLimits.DEFAULT,
              new ReceiptStoreEntry.Kept(),
              world));
    }
    var history = ReceiptStoreRelationships.validate(entries);
    var reads = new AtomicInteger();
    // A name absent from the plan forces the lookup to visit both stages.
    for (int lookup = 1; lookup <= 2; lookup++) {
      var result =
          history.appliedReceipt(
              scope,
              receipt -> {
                reads.incrementAndGet();
                return PlanInspection.changes(world, "bay.absent", receipt);
              });
      assertTrue(result.known());
      assertNull(result.receipt());
      assertEquals(lookup, reads.get());
    }
    Path file = scope.receipts().resolve(RecordFixtures.id(1)).resolve("receipt.json");
    Files.writeString(file, Files.readString(file).replace("\"stage\":0", "\"stage\":1"));
    assertFalse(ReceiptStoreInspection.appliedReceipt(world, "absent").known());
  }

  @Test
  void requiresTheDeclaredStageAndItsOwnOrderedUnits() throws IOException {
    String id = plan(false, "bay.floor", "minecraft:overworld", true, false, false);
    receipt(id, false);
    var world = world(Map.of(), 0);
    Path file =
        store.resolve("history/entries").resolve(RecordFixtures.id(1)).resolve("receipt.json");
    var fields = new HashMap<>(Json.object(Json.parse(Files.readString(file))));
    assertFalse(ReceiptStoreInspection.appliedReceipt(world, "floor").known());
    for (long stage : List.of(2L, 1L, 0L)) {
      fields.put("stage", stage);
      Files.writeString(file, CanonicalJson.encode(fields));
      var lookup = ReceiptStoreInspection.appliedReceipt(world, "floor");
      assertEquals(stage == 0, lookup.known(), "Stage " + stage);
      if (stage == 0) assertEquals(id, lookup.receipt().planId());
      else assertNull(lookup.receipt());
    }
  }

  @Test
  void refusesAStageOnAnUnstagedPlan() throws IOException {
    String id = plan(false, "bay.floor", "minecraft:overworld");
    receipt(id, false);
    var world = world(Map.of(), 0);
    Path file =
        store.resolve("history/entries").resolve(RecordFixtures.id(1)).resolve("receipt.json");
    var fields = new HashMap<>(Json.object(Json.parse(Files.readString(file))));
    fields.put("stage", 0L);
    Files.writeString(file, CanonicalJson.encode(fields));
    assertFalse(ReceiptStoreInspection.appliedReceipt(world, "floor").known());
  }

  @Test
  void requiresOrderedContendersAndBlockingForWorldConflicts() throws IOException {
    var world = world(Map.of(), 0);
    String invalid = plan(false, "bay.floor", "minecraft:overworld", false, true, false);
    assertEquals(PlanInspection.Status.MALFORMED, PlanInspection.inspect(world, invalid).status());
    String valid = plan(false, "bay.floor", "minecraft:overworld", false, true, true);
    assertEquals(PlanInspection.Status.UNVERIFIED, PlanInspection.inspect(world, valid).status());
    var reversed =
        Map.of(
            "at",
            List.of(0L, 0L, 0L),
            "kind",
            "conflict",
            "elements",
            List.of("bay.other", "bay.floor"));
    assertThrows(
        IllegalArgumentException.class, () -> PlanCellsSchema.validateCell(reversed, "bay"));
  }

  @Test
  void readsBothStoresWithoutChangingTheImportedManifest() throws IOException {
    String old = plan(true, "floor", "minecraft:overworld");
    String recent = plan(false, "bay.floor", "minecraft:overworld");
    Path file = history.resolve(old).resolve("manifest.json");
    String original = Files.readString(file);
    var world = world(Map.of(old, RecordReader.fingerprint(file)), 0);
    assertEquals(
        List.of(old, recent).stream().sorted().toList(), PlanInspection.discover(world).planIds());
    for (String id : List.of(old, recent)) {
      var result = PlanInspection.inspect(world, id);
      assertEquals(PlanInspection.Status.UNVERIFIED, result.status(), result.reason());
      assertEquals(id.equals(old), result.manifest().historical());
      var cell = result.cells().cells().getFirst();
      assertEquals("bay.floor", cell.owner().element());
      assertEquals("sample:base", cell.owner().role());
      assertEquals(List.of("bay.other"), cell.coOwners());
      assertEquals("bay.floor", result.cells().tally().elements().getFirst().element());
    }
    assertEquals(original, Files.readString(file));
    assertEquals(PlanInspection.Status.ABSENT, PlanInspection.inspect(root, recent).status());
    Files.writeString(file, original.replace(HASH, "sha256:" + "b".repeat(64)));
    assertEquals(PlanInspection.Status.REFUSED, PlanInspection.inspect(world, old).status());
  }

  @Test
  void rejectsCollisionsUndeclaredPlansAndInventedEvidence() throws IOException {
    Files.createDirectories(history.resolve(GAP));
    var plans = new HashMap<String, Object>();
    plans.put(GAP, null);
    var world = world(plans, 0);
    assertEquals(PlanInspection.Status.ABSENT, PlanInspection.inspect(world, GAP).status());
    Files.createFile(history.resolve(GAP).resolve("manifest.json"));
    assertEquals(PlanInspection.Status.REFUSED, PlanInspection.inspect(world, GAP).status());
    Files.delete(history.resolve(GAP).resolve("manifest.json"));
    Files.createDirectories(current.resolve(GAP));
    assertEquals(PlanInspection.DiscoveryStatus.REFUSED, PlanInspection.discover(world).status());
    assertEquals(PlanInspection.Status.REFUSED, PlanInspection.inspect(world, GAP).status());
    Files.delete(current.resolve(GAP));
    var fresh = world(Map.of(), 0);
    assertEquals(PlanInspection.DiscoveryStatus.REFUSED, PlanInspection.discover(fresh).status());
    assertEquals(PlanInspection.Status.REFUSED, PlanInspection.inspect(fresh, GAP).status());
  }

  @Test
  void rejectsForeignAndLocalOwnersInNewPlans() throws IOException {
    var world = world(Map.of(), 0);
    for (String owner : List.of("floor", "other.floor", "hall.bay.floor")) {
      String id = plan(false, owner, "minecraft:overworld");
      assertEquals(PlanInspection.Status.MALFORMED, PlanInspection.inspect(world, id).status());
    }
    String recent = plan(false, "bay.floor", "minecraft:overworld");
    var file = current.resolve(recent).resolve("manifest.json");
    var fields = new HashMap<>(Json.object(Json.parse(Files.readString(file))));
    for (String path :
        List.of(
            "data/panel.bin",
            "other/data/panel.bin",
            ".ae/libraries/" + "a".repeat(64) + "/data/panel.bin")) {
      fields.put("data_files", List.of(path));
      assertThrows(
          IllegalArgumentException.class, () -> PlanManifestSchema.validate(fields, world));
    }
    fields.put(
        "data_files",
        List.of(".ae-world/libraries/" + "a".repeat(64) + "/data/panel.bin", "bay/data/panel.bin"));
    PlanManifestSchema.validate(fields, world);
  }

  @Test
  void checksTypedNamesWithoutQualifyingDowngradeCauses() throws IOException {
    var world = world(Map.of(), 0);
    String id = plan(false, "bay.floor", "minecraft:overworld");
    var fields =
        new HashMap<>(
            Json.object(
                Json.parse(Files.readString(current.resolve(id).resolve("manifest.json")))));
    fields.put("releases", List.of("bay.removed"));
    fields.put("released_through", 1L);
    PlanManifestSchema.validate(fields, world);
    for (String member : List.of("world", "assembly", "format")) {
      var invalid = new HashMap<>(fields);
      invalid.remove(member);
      assertThrows(
          IllegalArgumentException.class, () -> PlanManifestSchema.validate(invalid, world));
    }
    fields.put("releases", List.of("other.removed"));
    assertThrows(IllegalArgumentException.class, () -> PlanManifestSchema.validate(fields, world));
    var downgrade =
        new HashMap<>(
            Map.of(
                "cause", "warning", "element", "bay.floor", "code", "AE4173", "reason", "Known"));
    var companion = Map.of("downgrades", List.of(downgrade));
    PlanCompanionSchema.downgrades(companion, "bay");
    downgrade.put("element", "floor");
    assertThrows(
        IllegalArgumentException.class, () -> PlanCompanionSchema.downgrades(companion, "bay"));
    var conflict =
        Map.of(
            "kind",
            "conflict",
            "at",
            List.of(0L, 0L, 0L),
            "elements",
            List.of("bay.floor", "other.floor"));
    assertThrows(
        IllegalArgumentException.class, () -> PlanCellsSchema.validateCell(conflict, "bay"));
  }

  @Test
  void joinsANewApplyOnlyToItsOwnWorldPlan() throws IOException {
    String recent = plan(false, "bay.floor", "minecraft:overworld");
    receipt(recent, false);
    var world = world(Map.of(), 0);
    var lookup = ReceiptStoreInspection.appliedReceipt(world, "floor");
    assertTrue(lookup.known());
    assertEquals(recent, lookup.receipt().planId());
    Files.createDirectories(history.resolve(recent));
    assertFalse(ReceiptStoreInspection.appliedReceipt(world, "floor").known());
  }

  @Test
  void resolvesImportedApplyByLocalAndQualifiedNames() throws IOException {
    String old = plan(true, "floor", "minecraft:overworld");
    receipt(old, true);
    var world =
        world(
            Map.of(old, RecordReader.fingerprint(history.resolve(old).resolve("manifest.json"))),
            1);
    for (String name : List.of("floor", "bay.floor", "bay.other")) {
      var lookup = ReceiptStoreInspection.appliedReceipt(world, name);
      assertTrue(lookup.known(), name);
      assertEquals(RecordFixtures.id(1), lookup.receipt().id());
    }
    assertFalse(ReceiptStoreInspection.appliedReceipt(world, "elsewhere.floor").known());
    var absent = ReceiptStoreInspection.appliedReceipt(world, "absent");
    assertTrue(absent.known());
    assertNull(absent.receipt());
    Files.delete(history.resolve(old).resolve("manifest.json"));
    assertFalse(ReceiptStoreInspection.appliedReceipt(world, "floor").known());
  }

  @Test
  void refusesAnApplyWithAPlanFromAnotherHistoryOrDimension() throws IOException {
    String old = plan(true, "floor", "minecraft:overworld");
    receipt(old, false);
    var world =
        world(
            Map.of(old, RecordReader.fingerprint(history.resolve(old).resolve("manifest.json"))),
            0);
    assertFalse(ReceiptStoreInspection.appliedReceipt(world, "floor").known());
    String recent = plan(false, "bay.floor", "minecraft:the_nether");
    Files.move(store.resolve("history/entries"), root.resolve("previous"));
    receipt(recent, false);
    assertFalse(ReceiptStoreInspection.appliedReceipt(world, "floor").known());
  }
}
