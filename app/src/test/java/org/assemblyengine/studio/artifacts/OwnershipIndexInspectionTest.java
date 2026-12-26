package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OwnershipIndexInspectionTest {
  private static final Path FIXTURES = Path.of("src/test/resources/ownership-index");
  @TempDir Path temp;

  private Path copy(String name) throws Exception {
    Path source = FIXTURES.resolve(name), target = temp.toRealPath().resolve(name);
    try (var walk = Files.walk(source)) {
      for (Path path : walk.toList()) {
        Path dest = target.resolve(source.relativize(path).toString());
        if (Files.isDirectory(path)) Files.createDirectories(dest);
        else Files.copy(path, dest);
      }
    }
    return target;
  }

  private OwnershipIndexInspection.Result inspect(Path site) {
    var store = ReceiptStoreInspection.inspect(site);
    assertTrue(store.acceptedReceipts().isPresent(), store.reason());
    return OwnershipIndexInspection.inspect(site, store.acceptedReceipts().orElseThrow());
  }

  @Test
  void theMostOfAnIndexIsReadAndOneMoreIsRefused() throws Exception {
    Path site = copy("drift-accepted");
    Path index = site.resolve("index");
    int entries;
    long chunk;
    long bytes = 0;
    try (var walk = Files.walk(index)) {
      var files = walk.filter(path -> !path.equals(index)).toList();
      entries = files.size();
      for (Path file : files) if (Files.isRegularFile(file)) bytes += Files.size(file);
      chunk =
          Files.size(
              files.stream().filter(path -> path.toString().endsWith(".own")).findAny().get());
    }
    var store = ReceiptStoreInspection.inspect(site).acceptedReceipts().orElseThrow();
    assertEquals(
        OwnershipIndexInspection.Status.RECORDED,
        OwnershipIndexInspection.inspect(site, store, index(entries, (int) chunk, bytes)).status());
    for (var past :
        List.of(
            index(entries - 1, (int) chunk, bytes),
            index(entries, (int) chunk - 1, bytes),
            index(entries, (int) chunk, bytes - 1)))
      assertEquals(
          OwnershipIndexInspection.Status.REFUSED,
          OwnershipIndexInspection.inspect(site, store, past).status(),
          past.toString());
  }

  private static RecordLimits index(int files, int chunk, long bytes) {
    var limits = RecordLimits.DEFAULT;
    return new RecordLimits(
        limits.cells(),
        limits.requestBytes(),
        limits.receiptBytes(),
        limits.entryBytes(),
        files,
        chunk,
        bytes,
        limits.siteBytes(),
        limits.stages(),
        limits.outputBytes(),
        limits.heldBytes());
  }

  @Test
  void pinnedValidIndexesAndNoIndex() throws Exception {
    for (String name :
        List.of("no-index", "merged-claim", "merged-adopted", "drift-accepted", "unmerged")) {
      var result = inspect(copy(name));
      assertEquals(
          name.equals("no-index")
              ? OwnershipIndexInspection.Status.ABSENT
              : OwnershipIndexInspection.Status.RECORDED,
          result.status(),
          name + ": " + result.reason());
    }
  }

  @Test
  void pinnedReaderRefusals() throws Exception {
    for (String name :
        List.of(
            "unknown-file",
            "chunk-at-wrong-path",
            "chunk-bytes-changed",
            "chunk-missing",
            "manifest-missing",
            "manifest-missing-rollback",
            "manifest-not-canonical",
            "manifest-unknown-member",
            "fingerprint-mismatch",
            "duplicate-id",
            "id-past-counter",
            "chunk-trailing-bytes",
            "chunk-empty",
            "record-out-of-chunk",
            "records-out-of-order",
            "unknown-role",
            "unknown-element",
            "co-owner-is-element",
            "until-not-after-since",
            "records-overlap",
            "claims-two-live",
            "since-not-merged",
            "since-rollback",
            "until-not-merged",
            "manifest-receipt-other",
            "acceptance-gap",
            "acceptance-not-canonical",
            "acceptance-invalid",
            "acceptance-receipt-unknown",
            "acceptance-after-other",
            "pending",
            "accept-pending")) {
      var result = inspect(copy(name));
      assertEquals(
          OwnershipIndexInspection.Status.REFUSED, result.status(), name + ": " + result.reason());
    }
  }

  @Test
  void refusesLinksAndUnacceptedStore() throws Exception {
    Path site = temp.toRealPath().resolve("site");
    Files.createDirectories(site);
    assertEquals(
        OwnershipIndexInspection.Status.REFUSED,
        OwnershipIndexInspection.inspect(site, null).status());
    var accepted = ReceiptStoreInspection.inspect(site).acceptedReceipts().orElseThrow();
    Files.createSymbolicLink(site.resolve("index"), temp.toRealPath());
    assertEquals(
        OwnershipIndexInspection.Status.REFUSED,
        OwnershipIndexInspection.inspect(site, accepted).status());
  }

  @Test
  void largeAcceptancePayloadIsCheckedWithoutRecursion() throws Exception {
    Path site = copy("drift-accepted");
    Path acceptance = site.resolve("index/accepted/a-000000000001.json");
    String original = Files.readString(acceptance);
    String payload = "A".repeat(200_000);
    Files.writeString(
        acceptance,
        original.replaceFirst(
            "\"properties\":\\{\\}", "\"payload\":\"" + payload + "\",\"properties\":{}"));
    var result = inspect(site);
    assertEquals(OwnershipIndexInspection.Status.RECORDED, result.status(), result.reason());
    Files.writeString(
        acceptance,
        Files.readString(acceptance)
            .replace(payload, payload.substring(0, payload.length() - 1) + "!"));
    assertEquals(OwnershipIndexInspection.Status.REFUSED, inspect(site).status());
  }

  /// The records are checked as they are read, and the refusal of one still stands at the end.
  @Test
  void oneWrongRecordOfAnAcceptanceRefusesTheIndex() throws Exception {
    Path site = copy("drift-accepted");
    Path acceptance = site.resolve("index/accepted/a-000000000001.json");
    String original = Files.readString(acceptance);
    assertTrue(original.contains("\"role\":\"core:base\""));
    Files.writeString(
        acceptance, original.replace("\"role\":\"core:base\"", "\"role\":\"Not a role\""));
    var result = inspect(site);
    assertEquals(OwnershipIndexInspection.Status.REFUSED, result.status(), result.reason());
  }

  @Test
  void nestedAcceptanceSchemaAndJsonLimitFailClosed() throws Exception {
    Path site = copy("drift-accepted");
    Path acceptance = site.resolve("index/accepted/a-000000000001.json");
    String original = Files.readString(acceptance);
    Files.writeString(acceptance, original.replace("\"at\":[0,-1,0]", "\"at\":[0,-1]"));
    assertEquals(OwnershipIndexInspection.Status.REFUSED, inspect(site).status());
    Files.writeString(
        acceptance, original.replace("\"properties\":{}", "\"properties\":{\"Bad\":\"x\"}"));
    assertEquals(OwnershipIndexInspection.Status.REFUSED, inspect(site).status());
    Files.writeString(acceptance, " ".repeat(1_048_577));
    assertEquals(OwnershipIndexInspection.Status.REFUSED, inspect(site).status());
  }

  @Test
  void rejectsTruncatedChunkBytes() throws Exception {
    Path site = copy("merged-adopted");
    Path chunk = site.resolve("index/minecraft/overworld/r.0.0/c.0.0.own");
    byte[] original = Files.readAllBytes(chunk);
    Files.write(chunk, java.util.Arrays.copyOf(original, original.length - 1));
    var result = inspect(site);
    assertEquals(OwnershipIndexInspection.Status.REFUSED, result.status());
    assertEquals("Chunk hash does not match", result.reason());
  }

  @Test
  void refusesAChunkFileOfTheRetiredGzipLayout() throws Exception {
    Path site = copy("merged-adopted");
    Path chunk = site.resolve("index/minecraft/overworld/r.0.0/c.0.0.own");
    Files.move(chunk, site.resolve("index/minecraft/overworld/r.0.0/c.0.0.own.gz"));
    var result = inspect(site);
    assertEquals(OwnershipIndexInspection.Status.REFUSED, result.status(), result.reason());
  }

  @Test
  void receiptEvidenceIsBoundToItsSite() throws Exception {
    Path first = temp.toRealPath().resolve("first"), second = temp.toRealPath().resolve("second");
    Files.createDirectories(first);
    Files.createDirectories(second);
    var evidence = ReceiptStoreInspection.inspect(first).acceptedReceipts().orElseThrow();
    assertEquals(
        OwnershipIndexInspection.Status.REFUSED,
        OwnershipIndexInspection.inspect(second, evidence).status());
    assertEquals(
        OwnershipIndexInspection.Status.ABSENT,
        OwnershipIndexInspection.inspect(first.resolve("."), evidence).status());
  }

  @Test
  void oversizedIntegerDoesNotLeakItsContents() throws Exception {
    Path site = copy("merged-adopted");
    Path manifest = site.resolve("index/manifest.json");
    String sentinel = "1234567890123456789012345678901234567890";
    Files.writeString(
        manifest,
        Files.readString(manifest)
            .replaceFirst("\"next_element\":[0-9]+", "\"next_element\":" + sentinel));
    var result = inspect(site);
    assertEquals(OwnershipIndexInspection.Status.REFUSED, result.status());
    assertTrue(result.reason().length() < 100);
    assertFalse(result.reason().contains(sentinel));
  }

  @Test
  void inaccessiblePendingParentIsNotTreatedAsAbsent() throws Exception {
    Path site = temp.toRealPath().resolve("unsearchable");
    Files.createDirectories(site.resolve(".ae/index"));
    var evidence = ReceiptStoreInspection.inspect(site).acceptedReceipts().orElseThrow();
    Path parent = site.resolve(".ae/index");
    org.junit.jupiter.api.Assumptions.assumeTrue(
        Files.getFileStore(parent).supportsFileAttributeView("posix"));
    var permissions = Files.getPosixFilePermissions(parent);
    try {
      Files.setPosixFilePermissions(parent, java.util.Set.of());
      boolean denied;
      try {
        Files.readAttributes(
            parent.resolve("pending.json"),
            java.nio.file.attribute.BasicFileAttributes.class,
            java.nio.file.LinkOption.NOFOLLOW_LINKS);
        denied = false;
      } catch (java.nio.file.AccessDeniedException e) {
        denied = true;
      } catch (java.nio.file.NoSuchFileException e) {
        denied = false;
      }
      org.junit.jupiter.api.Assumptions.assumeTrue(denied, "Process bypasses search permissions");
      assertEquals(
          OwnershipIndexInspection.Status.UNREADABLE,
          OwnershipIndexInspection.inspect(site, evidence).status());
    } finally {
      Files.setPosixFilePermissions(parent, permissions);
    }
  }

  @Test
  void inaccessibleIndexParentIsNotTreatedAsAbsent() throws Exception {
    Path site = temp.toRealPath().resolve("blocked");
    Files.createDirectories(site);
    var evidence = ReceiptStoreInspection.inspect(site).acceptedReceipts().orElseThrow();
    org.junit.jupiter.api.Assumptions.assumeTrue(
        Files.getFileStore(site).supportsFileAttributeView("posix"));
    var permissions = Files.getPosixFilePermissions(site);
    try {
      Files.setPosixFilePermissions(site, java.util.Set.of());
      boolean denied;
      try {
        Files.readAttributes(
            site.resolve("index"),
            java.nio.file.attribute.BasicFileAttributes.class,
            java.nio.file.LinkOption.NOFOLLOW_LINKS);
        denied = false;
      } catch (java.nio.file.AccessDeniedException e) {
        denied = true;
      } catch (java.nio.file.NoSuchFileException e) {
        denied = false;
      }
      org.junit.jupiter.api.Assumptions.assumeTrue(denied, "Process bypasses search permissions");
      assertEquals(
          OwnershipIndexInspection.Status.UNREADABLE,
          OwnershipIndexInspection.inspect(site, evidence).status());
    } finally {
      Files.setPosixFilePermissions(site, permissions);
    }
  }
}
