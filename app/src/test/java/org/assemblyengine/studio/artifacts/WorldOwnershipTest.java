package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorldOwnershipTest {
  private static final String FIRST = RecordFixtures.id(1);
  private static final String HASH = "sha256:" + "a".repeat(64);
  private static final String CHUNK = "minecraft/overworld/r.0.0/c.0.0.own";
  private static final Map<String, Long> QUALIFIED = Map.of("bay.old", 1L, "bay.other", 2L);
  @TempDir Path root;
  private Path store;
  private Path index;
  private Path scope;
  private Path manifest;

  @BeforeEach
  void prepare() throws IOException {
    root = root.toRealPath();
    store = Files.createDirectory(root.resolve(".ae-world"));
    index = store.resolve("ownership");
    scope = index.resolve("scope.json");
    manifest = index.resolve("manifest.json");
  }

  private WorldFormat world(String hash, long acceptances) throws IOException {
    var fields =
        new HashMap<String, Object>(Map.of("features", List.of(), "world", "hall", "format", 2L));
    if (hash != null)
      fields.put(
          "legacy",
          Map.of(
              "assembly",
              "bay",
              "archive",
              HASH,
              "receipts",
              1L,
              "acceptances",
              acceptances,
              "manifest",
              hash,
              "plans",
              Map.of()));
    Files.writeString(store.resolve("format.json"), CanonicalJson.encode(fields));
    return WorldFormat.read(root, "hall", "bay");
  }

  private String manifest(boolean imported) throws IOException {
    var bytes =
        ByteBuffer.allocate(64)
            .putInt(0x41454f31)
            .putInt(1)
            .putLong(0)
            .putLong(0)
            .putLong(0)
            .putInt(1)
            .putInt(1)
            .putLong(1)
            .putLong(0)
            .putInt(1)
            .putInt(2)
            .array();
    Path chunk = index.resolve(CHUNK);
    Files.createDirectories(chunk.getParent());
    Files.write(chunk, bytes);
    var fields = new HashMap<String, Object>();
    fields.put("elements", imported ? Map.of("old", 1L, "other", 2L) : QUALIFIED);
    fields.put("files", Map.of(CHUNK, ArtifactSha256.fingerprint(bytes)));
    fields.put("next_element", 3L);
    fields.put("next_role", 2L);
    fields.put("receipt", FIRST);
    fields.put("roles", Map.of("sample:base", Map.of("class", "body", "id", 1L, "scoped", false)));
    if (!imported) fields.putAll(Map.of("format", 2L, "world", "hall"));
    Files.writeString(manifest, CanonicalJson.encode(fields));
    return RecordReader.fingerprint(manifest);
  }

  private void receipt(boolean imported, String hash) throws IOException {
    receipt(1, imported, hash);
  }

  private void receipt(int number, boolean imported, String hash) throws IOException {
    Path entries = Files.createDirectories(store.resolve("history/entries"));
    var directory = RecordFixtures.apply(root.resolve("staging"), number, 1);
    var file = directory.resolve("receipt.json");
    var fields = new HashMap<>(Json.object(Json.parse(Files.readString(file))));
    if (hash != null) fields.put("index", Map.of("after", hash));
    if (!imported) fields.putAll(Map.of("format", 2L, "world", "hall", "assembly", "bay"));
    Files.writeString(file, CanonicalJson.encode(fields));
    Files.move(directory, entries.resolve(directory.getFileName()));
  }

  private Path acceptance(int number, boolean imported, String hash) throws IOException {
    var content = Map.of("block", "minecraft:stone", "properties", Map.of());
    var entry =
        Map.of(
            "at",
            List.of(0L, 0L, 0L),
            "element",
            imported ? "old" : "bay.old",
            "co_owners",
            List.of(imported ? "other" : "bay.other"),
            "expected",
            content,
            "found",
            Map.of("block", "minecraft:air", "properties", Map.of()),
            "role",
            "sample:base",
            "since",
            FIRST);
    var fields =
        new HashMap<String, Object>(
            Map.of(
                "after",
                hash,
                "dimension",
                "minecraft:overworld",
                "receipt",
                FIRST,
                "records",
                List.of(entry),
                "snapshot",
                HASH,
                "tick",
                101L));
    if (!imported) fields.putAll(Map.of("format", 2L, "world", "hall"));
    Path file =
        Files.createDirectories(index.resolve("accepted"))
            .resolve("a-00000000000" + number + ".json");
    return Files.writeString(file, CanonicalJson.encode(fields));
  }

  private OwnershipIndexInspection.Result inspect(WorldFormat world) {
    var storeResult = ReceiptStoreInspection.inspect(world);
    assertTrue(storeResult.acceptedReceipts().isPresent(), storeResult.reason());
    return OwnershipIndexInspection.inspect(root, storeResult.acceptedReceipts().orElseThrow());
  }

  private void expect(WorldFormat world, OwnershipIndexInspection.Status status) {
    var result = inspect(world);
    assertEquals(status, result.status(), result.reason());
  }

  @Test
  void verifiesQualifiedManifestAndAcceptanceAgainstTheWorld() throws IOException {
    String hash = manifest(false);
    receipt(false, hash);
    var world = world(null, 0);
    expect(world, OwnershipIndexInspection.Status.RECORDED);
    Path file = acceptance(1, false, hash);
    expect(world, OwnershipIndexInspection.Status.RECORDED);
    String valid = Files.readString(file);
    for (String invalid :
        List.of(
            valid.replace("bay.old", "old"),
            valid.replace("bay.other", "other"),
            valid.replace("bay.other", "bay.old"),
            valid.replace("bay.old", "elsewhere.old"),
            valid.replace("hall", "foreign"),
            valid.replace("\"format\":2,", ""))) {
      Files.writeString(file, invalid);
      expect(world, OwnershipIndexInspection.Status.REFUSED);
    }
    Files.writeString(file, valid);
    Files.writeString(manifest, Files.readString(manifest).replace("hall", "foreign"));
    expect(world, OwnershipIndexInspection.Status.REFUSED);
  }

  @Test
  void requiresEveryLegacyIdAndTheExactOldDigest() throws IOException {
    String hash = manifest(true);
    receipt(true, hash);
    var world = world(hash, 0);
    expect(world, OwnershipIndexInspection.Status.REFUSED);
    String valid = CanonicalJson.encode(Map.of("manifest", hash, "elements", QUALIFIED));
    Files.writeString(scope, valid);
    expect(world, OwnershipIndexInspection.Status.RECORDED);
    for (String invalid :
        List.of(
            valid.replace("bay.old", "old"),
            valid.replace("bay.other", "other"),
            valid.replace("old\":1", "old\":2"),
            valid.replace(hash, HASH),
            CanonicalJson.encode(Map.of("manifest", hash, "elements", Map.of("bay.old", 1L))))) {
      Files.writeString(scope, invalid);
      expect(world, OwnershipIndexInspection.Status.REFUSED);
    }
    Files.writeString(scope, valid);
    expect(world(HASH, 0), OwnershipIndexInspection.Status.REFUSED);
  }

  @Test
  void firstNewAcceptanceUpgradesTheManifestButKeepsTheReceipt() throws IOException {
    String oldHash = manifest(true);
    receipt(true, oldHash);
    Path old = acceptance(1, true, oldHash);
    String original = Files.readString(old);
    var world = world(oldHash, 1);
    Files.writeString(
        scope, CanonicalJson.encode(Map.of("manifest", oldHash, "elements", QUALIFIED)));
    expect(world, OwnershipIndexInspection.Status.RECORDED);
    String newHash = manifest(false);
    Path recent = acceptance(2, false, newHash);
    expect(world, OwnershipIndexInspection.Status.REFUSED);
    Files.delete(scope);
    assertEquals(2, inspect(world).acceptances());
    assertEquals(original, Files.readString(old));
    acceptance(2, true, newHash);
    expect(world, OwnershipIndexInspection.Status.REFUSED);
    Files.delete(recent);
    Files.delete(old);
    expect(world, OwnershipIndexInspection.Status.REFUSED);
  }

  @Test
  void refusesRestoredIndexAfterLaterIndexedApply() throws IOException {
    String oldHash = manifest(true);
    receipt(true, oldHash);
    var world = world(oldHash, 0);
    Files.writeString(
        scope, CanonicalJson.encode(Map.of("manifest", oldHash, "elements", QUALIFIED)));
    String original = Files.readString(manifest);
    receipt(2, false, null);
    expect(world, OwnershipIndexInspection.Status.RECORDED);

    manifest(false);
    Files.delete(scope);
    Files.writeString(manifest, Files.readString(manifest).replace(FIRST, RecordFixtures.id(3)));
    receipt(3, false, RecordReader.fingerprint(manifest));
    expect(world, OwnershipIndexInspection.Status.RECORDED);
    Files.writeString(manifest, original);
    Files.writeString(
        scope, CanonicalJson.encode(Map.of("manifest", oldHash, "elements", QUALIFIED)));
    expect(world, OwnershipIndexInspection.Status.REFUSED);
  }

  @Test
  void checksSinceAgainstTheEnclosingReceiptAndIndexedHistory() throws IOException {
    String oldHash = manifest(true);
    receipt(true, oldHash);
    var world = world(oldHash, 1);
    Path old = acceptance(1, true, oldHash);
    String original = Files.readString(old);
    manifest(false);
    Files.writeString(manifest, Files.readString(manifest).replace(FIRST, RecordFixtures.id(3)));
    String hash = RecordReader.fingerprint(manifest);
    receipt(2, false, null);
    receipt(3, false, hash);
    Path recent = acceptance(2, false, hash);
    String current =
        Files.readString(recent)
            .replace("\"receipt\":\"" + FIRST, "\"receipt\":\"" + RecordFixtures.id(3));
    Files.writeString(recent, current);
    expect(world, OwnershipIndexInspection.Status.RECORDED);
    for (String id : List.of(RecordFixtures.id(0), RecordFixtures.id(3))) {
      Files.writeString(old, original.replace("\"since\":\"" + FIRST, "\"since\":\"" + id));
      expect(world, OwnershipIndexInspection.Status.REFUSED);
    }
    Files.writeString(old, original);
    Files.writeString(
        recent, current.replace("\"since\":\"" + FIRST, "\"since\":\"" + RecordFixtures.id(2)));
    expect(world, OwnershipIndexInspection.Status.REFUSED);
    Files.writeString(recent, current);
    acceptance(3, false, hash);
    expect(world, OwnershipIndexInspection.Status.REFUSED);
  }

  @Test
  void refusesMissingImportedIndexAndPendingOrStaleEvidence() throws IOException {
    expect(world(null, 0), OwnershipIndexInspection.Status.ABSENT);
    String hash = manifest(true);
    receipt(true, hash);
    var world = world(hash, 0);
    Files.writeString(scope, CanonicalJson.encode(Map.of("manifest", hash, "elements", QUALIFIED)));
    var accepted = ReceiptStoreInspection.inspect(world).acceptedReceipts().orElseThrow();
    expect(world, OwnershipIndexInspection.Status.RECORDED);
    Files.createFile(index.resolve("pending.json"));
    expect(world, OwnershipIndexInspection.Status.REFUSED);
    Files.delete(index.resolve("pending.json"));
    Files.move(index, root.resolve("index"));
    expect(world, OwnershipIndexInspection.Status.REFUSED);
    Files.createFile(Files.createDirectory(index).resolve("lock"));
    expect(world, OwnershipIndexInspection.Status.REFUSED);
    Files.delete(index.resolve("lock"));
    Files.delete(index);
    Files.move(root.resolve("index"), index);
    Files.createFile(root.resolve(".ae-conversion"));
    assertEquals(
        OwnershipIndexInspection.Status.UNREADABLE,
        OwnershipIndexInspection.inspect(root, accepted).status());
  }

  /// The converted manifest is the only thing here that names an index: the record has none.
  @Test
  void aConvertedWorldWithTheLockAloneMissesItsIndex() throws IOException {
    receipt(true, null);
    Files.createFile(Files.createDirectory(index).resolve("lock"));
    expect(world(HASH, 0), OwnershipIndexInspection.Status.REFUSED);
    expect(world(HASH, 1), OwnershipIndexInspection.Status.REFUSED);
  }

  @Test
  void aWorldWithTheLockAloneHasNoIndexYet() throws IOException {
    Files.createDirectory(index);
    expect(world(null, 0), OwnershipIndexInspection.Status.ABSENT);
    var lock = Files.createFile(index.resolve("lock"));
    expect(world(null, 0), OwnershipIndexInspection.Status.ABSENT);

    Files.createFile(index.resolve("other"));
    expect(world(null, 0), OwnershipIndexInspection.Status.REFUSED);
    Files.delete(index.resolve("other"));
    Files.delete(lock);
    Files.createSymbolicLink(lock, root.resolve("elsewhere"));
    expect(world(null, 0), OwnershipIndexInspection.Status.REFUSED);
  }

  @Test
  void theLockAndStagedFilesBesideAnIndexAreNotPartOfIt() throws IOException {
    receipt(false, manifest(false));
    var world = world(null, 0);
    Files.createFile(index.resolve("lock"));
    var staged = Files.createDirectory(index.resolve("staged"));
    Files.writeString(staged.resolve("a".repeat(64)), "staged");
    expect(world, OwnershipIndexInspection.Status.RECORDED);

    Files.writeString(staged.resolve("notes"), "not the engine's");
    expect(world, OwnershipIndexInspection.Status.REFUSED);
    Files.delete(staged.resolve("notes"));
    Files.delete(manifest);
    expect(world, OwnershipIndexInspection.Status.REFUSED);
  }
}
