package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorldHistoryTest {
  private static final String FIRST = RecordFixtures.id(1);
  private static final String SECOND = RecordFixtures.id(2);
  private static final String FRESH = "{\"features\":[],\"format\":2,\"world\":\"hall\"}";
  private static final String LEGACY =
      "{\"features\":[],\"format\":2,\"legacy\":{\"acceptances\":0,\"archive\":\"sha256:"
          + "a".repeat(64)
          + "\",\"assembly\":\"bay\",\"manifest\":null,\"plans\":{},\"receipts\":1},\"world\":\"hall\"}";
  @TempDir Path root;
  private Path declaration;

  @BeforeEach
  void prepare() throws IOException {
    root = Files.createDirectory(root.toRealPath().resolve("hall"));
    declaration = Files.createDirectories(root.resolve(".ae-world")).resolve("format.json");
  }

  private WorldFormat world(String text) throws IOException {
    Files.writeString(declaration, text);
    return WorldFormat.read(root, "hall", "bay");
  }

  private Path history() throws IOException {
    return Files.createDirectories(root.resolve(".ae-world/history"));
  }

  private void publish() throws IOException {
    Files.move(history().resolve("receipts"), history().resolve("entries"));
  }

  private static void qualify(Path directory, String assembly, String version) throws IOException {
    Path receipt = directory.resolve("receipt.json");
    var members = new HashMap<>(Json.object(Json.parse(Files.readString(receipt))));
    members.put("format", 2L);
    members.put("assembly", assembly);
    members.put("world", "hall");
    if (version != null) members.put("ae_version", version);
    Files.writeString(receipt, CanonicalJson.encode(members));
  }

  @Test
  void readsOnlyDeclaredWorldHistory() throws IOException {
    var world = world(FRESH);
    var entry = RecordFixtures.apply(history(), 1, 2);
    qualify(entry, "bay", "0.6.0");
    publish();
    assertEquals(List.of(FIRST), ReceiptInspection.discover(world).receiptIds());
    var selected = ReceiptInspection.inspect(world, FIRST);
    assertEquals(ReceiptInspection.Status.UNVERIFIED, selected.status(), selected.reason());
    assertEquals("bay", selected.receipt().assembly());
    assertEquals("0.6.0", selected.receipt().aeVersion());
    assertEquals(ReceiptInspection.Status.ABSENT, ReceiptInspection.inspect(root, FIRST).status());
    var store = ReceiptStoreInspection.inspect(world);
    assertEquals(ReceiptStoreInspection.Status.RECORDED, store.status(), store.reason());
    assertEquals("0.6.0", store.receipts().getFirst().aeVersion());
    assertEquals("0.6.0", SiteArtifacts.read(world).receipts().getFirst().aeVersion());
    assertEquals("bay", store.receipts().getFirst().assembly());
    assertTrue(store.rollbackCandidates().contains(FIRST));
  }

  @Test
  void projectsReversalWithoutChangingImportedApply() throws IOException {
    var world = world(LEGACY);
    var apply = RecordFixtures.apply(history(), 1, 2).resolve("receipt.json");
    String original = Files.readString(apply);
    var reversal = RecordFixtures.rollback(history(), 2, 1, 2);
    Files.writeString(apply, original);
    qualify(reversal, "bay", null);
    publish();
    var store = ReceiptStoreInspection.inspect(world);
    assertEquals(ReceiptStoreInspection.Status.RECORDED, store.status(), store.reason());
    assertEquals("rolled_back", store.receipts().getFirst().state());
    assertEquals("bay", store.receipts().getFirst().assembly());
    assertNull(store.receipts().getFirst().aeVersion());
    assertNull(store.receipts().getLast().aeVersion());
    assertTrue(store.completedApplies().isEmpty());
    var catalog = SiteArtifacts.read(world);
    assertEquals(
        "rolled_back",
        catalog.receipts().stream()
            .filter(record -> record.id().equals(FIRST))
            .findFirst()
            .orElseThrow()
            .state());
    assertTrue(catalog.plans().isEmpty());
    assertTrue(store.rollbackCandidates().isEmpty());
    assertEquals("done", ReceiptInspection.recordedStatus(world, FIRST).state());
    assertEquals(
        original,
        Files.readString(history().resolve("entries").resolve(FIRST).resolve("receipt.json")));
    assertEquals(
        ReceiptInspection.Status.UNVERIFIED, ReceiptInspection.inspect(world, SECOND).status());
  }

  @Test
  void refusesUnverifiedReversalAndPreservesImportedApply() throws IOException {
    var world = world(LEGACY);
    var apply = RecordFixtures.apply(history(), 1, 2).resolve("receipt.json");
    String original = Files.readString(apply);
    var reversal = RecordFixtures.rollback(history(), 2, 1, 2);
    Files.writeString(apply, original);
    qualify(reversal, "bay", null);
    publish();

    var defaults = RecordLimits.DEFAULT;
    var limits =
        defaults.records(
            1, defaults.requestBytes(), defaults.receiptBytes(), defaults.entryBytes());
    var result = ReceiptStoreInspection.inspect(world, limits);
    assertEquals(ReceiptStoreInspection.Status.REFUSED, result.status(), result.reason());
    assertTrue(result.receipts().isEmpty());
    assertTrue(result.acceptedReceipts().isEmpty());
    assertEquals(
        original,
        Files.readString(history().resolve("entries").resolve(FIRST).resolve("receipt.json")));
    assertEquals("done", ReceiptInspection.recordedStatus(world, FIRST).state());
    Files.delete(history().resolve("entries").resolve(SECOND).resolve("request.json"));
    var catalog = SiteArtifacts.read(world);
    assertEquals(2, catalog.receipts().size());
    for (var receipt : catalog.receipts()) {
      assertEquals("unavailable", receipt.state());
    }
    String plan = catalog.receipts().getFirst().planId();
    assertNull(SiteArtifacts.holdingApply(catalog.receipts(), plan, null, "sandbox"));
    assertEquals("done", ReceiptInspection.recordedStatus(world, FIRST).state());
  }

  @Test
  void refusesGapInImportedPrefixEvenWhenLaterRecordsFillTheCount() throws IOException {
    var world = world(LEGACY);
    qualify(RecordFixtures.apply(history(), 2, 1), "bay", null);
    publish();
    var discovery = ReceiptInspection.discover(world);
    assertEquals(ReceiptInspection.DiscoveryStatus.REFUSED, discovery.status());
    assertTrue(discovery.receiptIds().isEmpty());
    assertEquals(
        ReceiptStoreInspection.Status.MALFORMED, ReceiptStoreInspection.inspect(world).status());
  }

  @Test
  void fencesInterruptedConversionAndUndoEvenForAnAbsentStore() throws IOException {
    var world = world(FRESH);
    assertEquals(
        ReceiptStoreInspection.Status.ABSENT, ReceiptStoreInspection.inspect(world).status());
    for (Path operation :
        List.of(
            root.resolve(".ae-conversion"),
            root.resolveSibling(".hall.ae-conversion"),
            root.resolveSibling(".hall.ae-conversion.complete"))) {
      if (operation.getParent().equals(root)) Files.createFile(operation);
      else Files.createDirectory(operation);
      assertThrows(IOException.class, () -> WorldFormat.read(root, "hall", "bay"));
      assertTrue(ReceiptStoreInspection.inspect(world).acceptedReceipts().isEmpty());
      assertEquals(
          ReceiptInspection.DiscoveryStatus.UNREADABLE, ReceiptInspection.discover(world).status());
      Files.delete(operation);
    }
    qualify(RecordFixtures.apply(history(), 1, 1), "bay", null);
    publish();
    Files.createFile(root.resolve(".ae-conversion"));
    assertNull(ReceiptInspection.inspect(world, FIRST).receipt());
    assertTrue(ReceiptStoreInspection.inspect(world).acceptedReceipts().isEmpty());
  }

  @Test
  void checksPendingIndexOnlyInTheWorldStore() throws IOException {
    var world = world(FRESH);
    Files.createFile(Files.createDirectories(root.resolve(".ae/index")).resolve("pending.json"));
    assertFalse(ReceiptStoreInspection.inspect(world).pendingIndex());
    Path pending =
        Files.createDirectories(root.resolve(".ae-world/ownership")).resolve("pending.json");
    Files.createFile(pending);
    assertTrue(ReceiptStoreInspection.inspect(world).pendingIndex());
    qualify(RecordFixtures.apply(history(), 1, 1), "bay", null);
    publish();
    assertTrue(ReceiptStoreInspection.inspect(world).pendingIndex());
    Files.delete(pending);
    assertFalse(ReceiptStoreInspection.inspect(world).pendingIndex());
  }

  @Test
  void refusesMissingAndMisplacedImports() throws IOException {
    var world = world(LEGACY);
    assertEquals(
        ReceiptStoreInspection.Status.MALFORMED, ReceiptStoreInspection.inspect(world).status());
    RecordFixtures.apply(history(), 1, 1);
    RecordFixtures.apply(history(), 2, 1);
    publish();
    assertEquals(
        ReceiptStoreInspection.Status.MALFORMED, ReceiptStoreInspection.inspect(world).status());
    assertEquals(
        ReceiptInspection.Status.MALFORMED, ReceiptInspection.inspect(world, SECOND).status());
    qualify(history().resolve("entries").resolve(SECOND), "bay", null);
    assertEquals(
        ReceiptStoreInspection.Status.RECORDED, ReceiptStoreInspection.inspect(world).status());
    qualify(history().resolve("entries").resolve(FIRST), "bay", null);
    assertEquals(
        ReceiptStoreInspection.Status.UNSUPPORTED, ReceiptStoreInspection.inspect(world).status());
  }

  @Test
  void refusesForeignAndStaleScope() throws IOException {
    var world = world(FRESH);
    qualify(RecordFixtures.apply(history(), 1, 1), "elsewhere", null);
    publish();
    assertEquals(
        ReceiptStoreInspection.Status.MALFORMED, ReceiptStoreInspection.inspect(world).status());
    assertNull(ReceiptInspection.recordedStatus(world, FIRST));
    Files.writeString(declaration, LEGACY);
    assertFalse(ReceiptStoreInspection.inspect(world).acceptedReceipts().isPresent());
    assertNull(ReceiptInspection.inspect(world, FIRST).receipt());
  }

  @Test
  void rejectsUnsupportedOrAmbiguousDeclarations() throws IOException {
    for (String invalid :
        List.of(
            FRESH + "\n",
            FRESH.replace("[]", "[\"extra\"]"),
            FRESH.replace("2", "3"),
            FRESH.replace("hall", "other"),
            FRESH.replace("\"format\":2", "\"format\":2,\"format\":2"),
            LEGACY.replace("\"receipts\":1", "\"receipts\":-1"),
            LEGACY.replace("\"plans\":{},", ""),
            LEGACY.replace("bay", "other"),
            LEGACY.replace("\"manifest\":null", "\"manifest\":\"missing\""),
            LEGACY.replace("\"plans\":{}", "\"plans\":{\"../bad\":null}")))
      assertThrows(IOException.class, () -> world(invalid), invalid);
  }
}
