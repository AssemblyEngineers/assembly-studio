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
import java.util.Set;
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

  private static String note(String plan, String file, String hash) {
    return CanonicalJson.encode(
        Map.of(
            "by",
            "reviewer",
            "plan_id",
            plan,
            "snapshot",
            HASH,
            "renders",
            List.of(Map.of("file", file, "hash", hash))));
  }

  @Test
  void acceptsOriginalRenderPathsOnlyForTheInventoriedRecord() throws IOException {
    String id = plan(true, "floor", "minecraft:overworld");
    Path folder = history.resolve(id);
    var world = world(Map.of(id, RecordReader.fingerprint(folder.resolve("manifest.json"))), 0);
    Path image = Files.createDirectories(folder.resolve("renders")).resolve("iso.change.png");
    Files.writeString(image, "sample");
    String original = ".ae/plans/" + id + "/renders/iso.change.png";
    String physical = ".ae-world/history/legacy/plans/" + id + "/renders/iso.change.png";
    Path review = Files.createDirectories(store.resolve("reviews")).resolve(id + ".json");
    String hash = RecordReader.fingerprint(image);
    String note = note(id, original, hash);
    Files.writeString(review, note);
    assertEquals(
        InspectionRecordInspection.Status.REFUSED,
        InspectionRecordInspection.inspect(world, id).status());
    String path = ".ae-world/reviews/" + id + ".json";
    Files.writeString(
        store.resolve("conversion.json"),
        CanonicalJson.encode(
            Map.of(
                "format",
                2L,
                "world",
                "hall",
                "files",
                Map.of(path, RecordReader.fingerprint(review)),
                "directories",
                List.of(".ae-world/reviews"))));
    var result = InspectionRecordInspection.inspect(world, id);
    assertEquals(InspectionRecordInspection.Status.UNVERIFIED, result.status(), result.reason());
    assertEquals(original, result.record().renders().getFirst().file());
    Files.writeString(review, note.replace("reviewer", "other"));
    assertEquals(
        InspectionRecordInspection.Status.REFUSED,
        InspectionRecordInspection.inspect(world, id).status());
    Files.writeString(review, note(id, physical, hash));
    assertEquals(
        InspectionRecordInspection.Status.UNVERIFIED,
        InspectionRecordInspection.inspect(world, id).status());
    String mixed =
        CanonicalJson.encode(
            Map.of(
                "by",
                "reviewer",
                "plan_id",
                id,
                "snapshot",
                HASH,
                "renders",
                List.of(
                    Map.of("file", physical, "hash", hash),
                    Map.of("file", original, "hash", hash))));
    Files.writeString(review, mixed);
    assertEquals(
        InspectionRecordInspection.Status.MALFORMED,
        InspectionRecordInspection.inspect(world, id).status());
    Files.writeString(review, note(id, physical, hash));
    Files.writeString(image, "changed");
    assertEquals(
        InspectionRecordInspection.Status.PARTIAL,
        InspectionRecordInspection.inspect(world, id).status());
  }

  @Test
  void keepsRollbackNotesSeparateAndAllowsMissingPlanManifest() throws IOException {
    String id = plan(false, "bay.floor", "minecraft:overworld");
    var world = world(Map.of(), 0);
    Path folder = current.resolve(id);
    Path image = Files.createDirectories(folder.resolve("renders")).resolve("iso.before.png");
    Files.writeString(image, "sample");
    Path reviews = Files.createDirectories(store.resolve("reviews"));
    String name = ".ae-world/plans/" + id + "/renders/iso.before.png";
    String note = note(id, name, RecordReader.fingerprint(image));
    Files.writeString(reviews.resolve(id + ".json"), note);
    assertEquals(
        InspectionRecordInspection.Status.UNVERIFIED,
        InspectionRecordInspection.inspect(world, id).status());
    assertEquals(
        InspectionRecordInspection.Status.ABSENT,
        InspectionRecordInspection.inspectRollback(world, id).status());
    Path rollback = reviews.resolve(id + ".rollback.json");
    Files.writeString(rollback, note.replace("before", "after"));
    assertEquals(
        InspectionRecordInspection.Status.MALFORMED,
        InspectionRecordInspection.inspectRollback(world, id).status());
    Files.writeString(rollback, note);
    Files.delete(folder.resolve("manifest.json"));
    assertEquals(
        InspectionRecordInspection.Status.UNVERIFIED,
        InspectionRecordInspection.inspectRollback(world, id).status());
    assertNull(InspectionRecordInspection.inspect(world, id).record());
  }

  @Test
  void readsCurrentAndHistoricalRenderMetadataAndImages() throws Exception {
    String old = plan(true, "floor", "minecraft:overworld");
    String recent = plan(false, "bay.floor", "minecraft:overworld");
    var world =
        world(
            Map.of(old, RecordReader.fingerprint(history.resolve(old).resolve("manifest.json"))),
            0);
    for (String id : List.of(old, recent)) {
      var renders = (id.equals(old) ? history : current).resolve(id).resolve("renders");
      Files.move(RealRenderFixture.install(root.resolve("staging")), renders);
      Path file = renders.resolve("renders.json");
      String text = Files.readString(file).replace(RealRenderFixture.PLAN, id);
      Files.writeString(file, text);
      var index = RenderInspection.inspect(world, id);
      assertEquals(RenderInspection.Status.UNVERIFIED, index.status(), index.reason());
      var entry = (RenderInspection.Rendered) index.entries().getFirst();
      assertEquals(RenderImage.Status.UNVERIFIED, RenderImage.read(world, id, entry).status());
      Files.writeString(file, text.replace("iso", "unknown_view"));
      Files.move(renders.resolve("iso.change.png"), renders.resolve("unknown_view.change.png"));
      assertEquals(RenderInspection.Status.MALFORMED, RenderInspection.inspect(world, id).status());
      assertEquals(RenderImage.Status.REFUSED, RenderImage.read(world, id, entry).status());
    }
    Files.createDirectories(current.resolve(old));
    assertTrue(RenderInspection.inspect(world, old).entries().isEmpty());
  }

  @Test
  void rejectsACellFilenameWithNoCoordinatesAcrossMetadataReaders() throws IOException {
    String id = plan(false, "bay.floor", "minecraft:overworld");
    var world = world(Map.of(), 0);
    Path manifest = current.resolve(id).resolve("manifest.json");
    Files.writeString(
        manifest, Files.readString(manifest).replace("cells/c.0.0.json", "cells/c.json"));
    assertThrows(IOException.class, () -> PlanDesignInputs.read(world, id));
    assertNull(PlanInspection.releases(world, id));
    assertNull(PlanDesignInputs.newestPlan(world));
    assertEquals(PlanInspection.Status.MALFORMED, PlanInspection.inspect(world, id).status());
  }

  @Test
  void readsOnlyTheNewestManifestAndRechecksTheDeclaration() throws IOException {
    String id = plan(false, "bay.floor", "minecraft:overworld");
    var world = world(Map.of(), 0);
    for (int i = 0; i < 100; i++) {
      Path candidate = Files.createDirectory(current.resolve("p-%016x".formatted(i)));
      Path file = Files.writeString(candidate.resolve("manifest.json"), "{}");
      Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(1000L));
    }
    var reads = new AtomicInteger();
    String newest =
        PlanDesignInputs.newestPlan(
            world,
            (scope, selected) -> {
              reads.incrementAndGet();
              assertEquals(id, selected);
              return WorldPlan.metadata(scope, selected);
            });
    assertEquals(id, newest);
    assertEquals(1, reads.get());
    assertNull(
        PlanDesignInputs.newestPlan(
            world,
            (scope, selected) -> {
              var metadata = WorldPlan.metadata(scope, selected);
              Files.createFile(root.resolve(".ae-conversion"));
              return metadata;
            }));
  }

  @Test
  void catalogsBothStoresAndKeepsMissingHistoricalEvidenceVisible() throws IOException {
    String old = plan(true, "floor", "minecraft:overworld");
    String recent = plan(false, "bay.floor", "minecraft:overworld");
    Path manifest = history.resolve(old).resolve("manifest.json");
    var declared = new HashMap<String, Object>();
    declared.put(old, RecordReader.fingerprint(manifest));
    declared.put(GAP, null);
    Files.createDirectories(history.resolve(GAP));
    var world = world(declared, 1);
    receipt(old, true);
    var catalog = SiteArtifacts.read(world, "sandbox");
    assertEquals(3, catalog.plans().size());
    var historical =
        catalog.plans().stream().filter(p -> p.id().equals(old)).findFirst().orElseThrow();
    assertTrue(historical.historical());
    assertTrue(historical.applied());
    assertEquals(List.of("data/shape.bin"), historical.designInputs().dataFiles());
    assertEquals(SiteArtifacts.planModified(world, old), historical.modified());
    assertEquals("bay", catalog.receipts().getFirst().assembly());
    var fresh =
        catalog.plans().stream().filter(p -> p.id().equals(recent)).findFirst().orElseThrow();
    assertFalse(fresh.historical());
    assertFalse(fresh.applied());
    assertEquals(List.of("bay/data/shape.bin"), fresh.designInputs().dataFiles());
    var missing =
        catalog.plans().stream().filter(p -> p.id().equals(GAP)).findFirst().orElseThrow();
    assertTrue(missing.historical());
    assertNull(missing.designInputs());
    assertFalse(missing.applied());
    assertFalse(
        SiteArtifacts.read(world, "other").plans().stream().anyMatch(SiteArtifacts.Plan::applied));
    Files.writeString(
        manifest, Files.readString(manifest).replace(HASH, "sha256:" + "b".repeat(64)));
    assertFalse(SiteArtifacts.read(world).plans().stream().anyMatch(SiteArtifacts.Plan::applied));
  }

  @Test
  void catalogWithholdsInvalidStageEvidenceAndIgnoresSiteAliases() throws IOException {
    String id = plan(false, "bay.floor", "minecraft:overworld", true, false, false);
    var world = world(Map.of(), 0);
    receipt(id, false, 1, 0L);
    receipt(id, false, 2, 1L);
    Files.createDirectories(root.resolve(".ae/plans").resolve(GAP));
    var catalog = SiteArtifacts.read(world);
    assertEquals(1, catalog.plans().size());
    assertEquals(2, catalog.plans().getFirst().stages());
    assertTrue(catalog.plans().getFirst().applied());
    Files.writeString(
        current.resolve(id).resolve("stages.json"), "{\"max_cells\":2,\"stages\":[2]}");
    assertFalse(SiteArtifacts.read(world).plans().getFirst().applied());
    assertNull(SiteArtifacts.read(world).plans().getFirst().designInputs());
    Files.createFile(root.resolve(".ae-conversion"));
    assertTrue(SiteArtifacts.read(world).plans().isEmpty());
    assertTrue(SiteArtifacts.read(world).receipts().isEmpty());
  }

  @Test
  void readsScopedPlanMetadataWithoutRewritingHistoricalPaths() throws IOException {
    String old = plan(true, "floor", "minecraft:overworld");
    Path oldFile = history.resolve(old).resolve("manifest.json");
    String digest = RecordReader.fingerprint(oldFile);
    var world = world(Map.of(old, digest), 0);
    assertNull(PlanDesignInputs.newestPlan(world));
    String recent = plan(false, "bay.floor", "minecraft:overworld");
    Path recentFile = current.resolve(recent).resolve("manifest.json");
    Files.setLastModifiedTime(
        oldFile, java.nio.file.attribute.FileTime.fromMillis(2_000_000_000_000L));
    assertEquals(recent, PlanDesignInputs.newestPlan(world));
    assertEquals(List.of("data/shape.bin"), PlanDesignInputs.read(world, old).dataFiles());
    assertEquals(List.of("bay/data/shape.bin"), PlanDesignInputs.read(world, recent).dataFiles());
    assertEquals(digest, PlanDesignInputs.read(world, old).manifestFingerprint());
    for (String id : List.of(old, recent)) {
      var observation = PlanDesignInputs.observe(world, id, Set.of("bay.floor", "bay.other"));
      assertTrue(observation.coversElements());
      assertFalse(
          PlanDesignInputs.observe(world, id, Set.of("other.floor", "other.other"))
              .coversElements());
      var plan = PlanInspection.inspect(world, id).manifest();
      assertTrue(PlanInspection.registryGame(world, plan).isPresent());
      assertEquals(Boolean.FALSE, PlanInspection.releases(world, id));
      var registry = (id.equals(old) ? history : current).resolve(id).resolve("registry.json");
      Files.writeString(registry, "{}");
      assertTrue(PlanInspection.registryGame(world, plan).isEmpty());
    }
    Files.writeString(oldFile, Files.readString(oldFile).replace(HASH, "sha256:" + "b".repeat(64)));
    assertThrows(IOException.class, () -> PlanDesignInputs.read(world, old));
    assertNull(PlanInspection.releases(world, old));
    Files.writeString(
        recentFile, Files.readString(recentFile).replace("bay.floor", "bay.other_floor"));
    assertThrows(IOException.class, () -> PlanDesignInputs.read(world, recent));
    assertNull(PlanInspection.releases(world, recent));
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
