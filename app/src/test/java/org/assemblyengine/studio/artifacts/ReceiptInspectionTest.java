package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReceiptInspectionTest {
  private static final String ID = "r-000000000001";
  // Schema-shaped metadata only, not a complete receipt store fixture.
  private static final String RECEIPT =
      """
      {"dimension":"minecraft:overworld","kind":"apply","plan_id":"p-0000000000000000","receipt_id":"r-000000000001","server":"sandbox","state":"prepared"}
      """
          .stripTrailing();
  @TempDir Path site;

  private Path receipt() throws Exception {
    Path dir = Files.createDirectories(site.resolve("receipts").resolve(ID));
    return Files.writeString(dir.resolve("receipt.json"), RECEIPT);
  }

  @Test
  void inspectsRecordedFieldsWithoutClaimingStoreValidity() throws Exception {
    receipt();
    var result = ReceiptInspection.inspect(site, ID);
    assertEquals(ReceiptInspection.Status.UNVERIFIED, result.status());
    assertEquals(ID, result.receipt().receiptId());
    assertEquals("p-0000000000000000", result.receipt().planId());
    assertEquals("prepared", result.receipt().state());
    assertEquals(null, result.receipt().requestFingerprint());
  }

  @Test
  void identifiesIncompletePinnedMetadataFixture() throws Exception {
    Path dir = Files.createDirectories(site.resolve("receipts").resolve(ID));
    try (var input = getClass().getResourceAsStream("/contracts/receipt/receipt.json")) {
      Files.copy(input, dir.resolve("receipt.json"));
    }
    var result = ReceiptInspection.inspect(site, ID);
    assertEquals(ReceiptInspection.Status.PARTIAL, result.status());
    assertTrue(result.reason().contains("request is absent"));
    assertEquals(null, result.receipt());
  }

  @Test
  void discoversCandidatesWithoutValidatingSequence() throws Exception {
    assertEquals(
        ReceiptInspection.DiscoveryStatus.ABSENT, ReceiptInspection.discover(site).status());
    receipt();
    Files.createDirectory(site.resolve("receipts/r-000000000003"));
    var found = ReceiptInspection.discover(site);
    assertEquals(ReceiptInspection.DiscoveryStatus.AVAILABLE, found.status());
    assertEquals(List.of(ID, "r-000000000003"), found.receiptIds());
    Files.createFile(site.resolve("receipts/invalid"));
    assertEquals(
        ReceiptInspection.DiscoveryStatus.REFUSED, ReceiptInspection.discover(site).status());
  }

  @Test
  void distinguishesAbsentInvalidAndMalformed() throws Exception {
    assertEquals(ReceiptInspection.Status.ABSENT, ReceiptInspection.inspect(site, ID).status());
    assertEquals(
        ReceiptInspection.Status.REFUSED, ReceiptInspection.inspect(site, "../escape").status());
    Path file = receipt();
    Files.writeString(file, RECEIPT.replace(ID, "r-000000000002"));
    assertEquals(ReceiptInspection.Status.MALFORMED, ReceiptInspection.inspect(site, ID).status());
    Files.writeString(file, "{\"kind\":null,\"kind\":null}");
    assertEquals(ReceiptInspection.Status.MALFORMED, ReceiptInspection.inspect(site, ID).status());
    Files.writeString(file, RECEIPT.replace(",\"kind\":", ",\"future\":true,\"kind\":"));
    assertEquals(
        ReceiptInspection.Status.UNSUPPORTED, ReceiptInspection.inspect(site, ID).status());
    Files.write(file, new byte[] {(byte) 0xc3, (byte) 0x28});
    assertEquals(ReceiptInspection.Status.MALFORMED, ReceiptInspection.inspect(site, ID).status());
  }

  @Test
  void requiresCanonicalJsonBytes() throws Exception {
    Path file = receipt();
    String original = Files.readString(file).stripTrailing();
    String[][] mutations = {
      {"leading whitespace", " " + original},
      {"final newline", original + "\n"},
      {
        "key order",
        original.replace(
            "{\"dimension\":\"minecraft:overworld\",\"kind\":\"apply\"",
            "{\"kind\":\"apply\",\"dimension\":\"minecraft:overworld\"")
      },
      {"alternate escape", original.replace("\"kind\"", "\"\\u006bind\"")}
    };
    for (String[] mutation : mutations) {
      Files.writeString(file, mutation[1]);
      var result = ReceiptInspection.inspect(site, ID);
      assertEquals(ReceiptInspection.Status.MALFORMED, result.status(), mutation[0]);
      assertTrue(result.reason().toLowerCase().contains("canonical"), mutation[0]);
    }
  }

  @Test
  void boundsInput() throws Exception {
    Path file = receipt();
    RecordFixtures.sparse(file, RecordLimits.DEFAULT.receiptBytes() + 1);
    assertEquals(ReceiptInspection.Status.REFUSED, ReceiptInspection.inspect(site, ID).status());
    Files.writeString(file, "[".repeat(33) + "]".repeat(33));
    assertEquals(ReceiptInspection.Status.REFUSED, ReceiptInspection.inspect(site, ID).status());
  }

  @Test
  void refusesLinksAndNonregularFiles() throws Exception {
    Path outside = Files.createDirectory(site.resolve("outside"));
    Files.createSymbolicLink(site.resolve("receipts"), outside);
    assertEquals(
        ReceiptInspection.DiscoveryStatus.REFUSED, ReceiptInspection.discover(site).status());
    assertEquals(ReceiptInspection.Status.REFUSED, ReceiptInspection.inspect(site, ID).status());
    Files.delete(site.resolve("receipts"));
    Path dir = Files.createDirectories(site.resolve("receipts").resolve(ID));
    Files.createSymbolicLink(dir.resolve("receipt.json"), outside);
    assertEquals(ReceiptInspection.Status.REFUSED, ReceiptInspection.inspect(site, ID).status());
    Files.delete(dir.resolve("receipt.json"));
    Files.createDirectory(dir.resolve("receipt.json"));
    assertEquals(ReceiptInspection.Status.UNREADABLE, ReceiptInspection.inspect(site, ID).status());
  }

  @Test
  void enforcesResultInvariant() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new ReceiptInspection.Result(ReceiptInspection.Status.UNVERIFIED, "reason", null));
  }
}
