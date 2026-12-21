package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ArtifactInspectionBoundaryTest {
  private static final Path CONTRACTS = Path.of("src/test/resources/contracts");
  private static final String FIRST = "r-000000000001";
  private static final String SECOND = "r-000000000002";
  private static final String PLAN = "p-5160af9d302b9546";
  private static final String SNAPSHOT =
      "sha256:bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7";
  private static final String RENDER = ".ae/plans/" + PLAN + "/renders/iso.change.png";
  private static final int PNG_SIGNATURE_AND_HEADER_BYTES = 33;
  private static final int PNG_END_BYTES = 12;
  private static final int PNG_SCANLINE_BYTES = 1 + 1600 * 3;
  private static final int PNG_IMAGE_BYTES = 900 * PNG_SCANLINE_BYTES;

  @TempDir Path site;

  @Test
  void incompleteLaterReceiptWithholdsEvidenceForAnOtherwiseEligibleApply() throws Exception {
    Path root = site.toRealPath();
    Path stores = CONTRACTS.resolve("receipt-store");
    copyTree(stores.resolve("applied/receipts"), root.resolve("receipts"));
    copyTree(CONTRACTS.resolve("plan-directory/one-box/.ae/plans"), root.resolve(".ae/plans"));
    var eligible = ReceiptStoreInspection.appliedReceipt(root, "floor");
    assertTrue(eligible.known());
    assertEquals(FIRST, eligible.receipt().id());

    Path later = Files.createDirectory(root.resolve("receipts").resolve(SECOND));
    String prepared =
        Files.readString(stores.resolve("prepared/receipts/" + FIRST + "/receipt.json"));
    Files.writeString(later.resolve("receipt.json"), prepared.replace(FIRST, SECOND));
    var partial = ReceiptStoreInspection.inspect(root);
    assertEquals(ReceiptStoreInspection.Status.PARTIAL, partial.status());
    assertEquals("Receipt " + SECOND + " has no request file", partial.reason());
    // The form says what is missing and what to do, without claiming the command has stopped.
    assertEquals(
        "Roll back is unavailable. Receipt r-000000000002 has no request file. A command may still"
            + " be writing it. Wait for it to finish, or choose Inspect saved command results if it"
            + " stopped.",
        partial.rollbackStoreProblem());
    assertTrue(partial.receipts().isEmpty());
    assertTrue(partial.acceptedReceipts().isEmpty());
    var lookup = ReceiptStoreInspection.appliedReceipt(root, "floor");
    assertFalse(lookup.known());
    assertNull(lookup.receipt());
  }

  @Test
  void checksSnapshotAndEarlierRenderBeforeDecodingLaterRender() throws Exception {
    Path file = writeFixture("/inspection-record/record.json", ".ae/reviews/" + PLAN + ".json");
    String original = Files.readString(file);
    Files.writeString(file, original.replace("}],\"snapshot\"", "},{}],\"snapshot\""));
    var noSnapshot = InspectionRecordInspection.inspect(site, PLAN, null);
    assertEquals(InspectionRecordInspection.Status.PARTIAL, noSnapshot.status());
    assertEquals("Plan world snapshot is unavailable", noSnapshot.reason());
    var missing = InspectionRecordInspection.inspect(site, PLAN, SNAPSHOT);
    assertEquals(InspectionRecordInspection.Status.PARTIAL, missing.status());
    assertEquals("Recorded render is absent: " + RENDER, missing.reason());
    assertNull(missing.record());

    Path image = site.resolve(RENDER);
    Files.createDirectories(image.getParent());
    Files.createSymbolicLink(image, file);
    var linked = InspectionRecordInspection.inspect(site, PLAN, SNAPSHOT);
    assertEquals(InspectionRecordInspection.Status.REFUSED, linked.status());
    assertEquals("Symbolic link in recorded render path", linked.reason());
    assertNull(linked.record());
  }

  @Test
  void hashesThroughTheByteLimitAndRefusesTheNextByte() throws Exception {
    Path file = writeFixture("/inspection-record/record.json", ".ae/reviews/" + PLAN + ".json");
    String original = Files.readString(file);
    Files.writeString(
        file,
        original.replace(
            "sha256:5839f359855e1adbd07d9cf208dc19fc48671fbc30f84e6ec3a52fa71ce8349d",
            "sha256:3b6a07d0d404fab4e23b6d34bc6696a6a312dd92821332385e5af7c01c421351"));
    Path image = site.resolve(RENDER);
    Files.createDirectories(image.getParent());
    try (var output = Files.newOutputStream(image)) {
      byte[] mebibyte = new byte[1024 * 1024];
      for (int i = 0; i < 64; i++) output.write(mebibyte);
    }
    var exact = InspectionRecordInspection.inspect(site, PLAN, SNAPSHOT);
    assertEquals(InspectionRecordInspection.Status.UNVERIFIED, exact.status(), exact.reason());
    Files.write(image, new byte[1], StandardOpenOption.APPEND);
    var oversized = InspectionRecordInspection.inspect(site, PLAN, SNAPSHOT);
    assertEquals(InspectionRecordInspection.Status.REFUSED, oversized.status());
    assertEquals("Recorded render exceeds byte limit: " + RENDER, oversized.reason());
    assertNull(oversized.record());
  }

  @Test
  void checksPublicationInOrderAndWithholdsEntriesOnFailure() throws Exception {
    Path index =
        writeFixture(
            "/contracts/render/one-box.json", ".ae/plans/" + PLAN + "/renders/renders.json");
    Path directory = index.getParent();
    byte[] original = Files.readAllBytes(index);
    Path unexpected = Files.createFile(directory.resolve("extra.png"));
    Files.write(index, new byte[] {(byte) 0xff});
    Path pending = Files.createFile(directory.resolve(".pending"));

    var publishing = RenderInspection.inspect(site, PLAN);
    assertEquals(RenderInspection.Status.PENDING, publishing.status());
    assertTrue(publishing.entries().isEmpty());
    Files.delete(pending);
    var malformed = RenderInspection.inspect(site, PLAN);
    assertEquals(RenderInspection.Status.MALFORMED, malformed.status());
    assertEquals("Render index is not UTF-8", malformed.reason());

    Files.write(index, original);
    var unexpectedFile = RenderInspection.inspect(site, PLAN);
    assertEquals(RenderInspection.Status.MALFORMED, unexpectedFile.status());
    assertEquals("Unexpected file in renders directory: extra.png", unexpectedFile.reason());
    Files.delete(unexpected);
    Files.createFile(directory.resolve("iso.after.png"));
    var partial = RenderInspection.inspect(site, PLAN);
    assertEquals(RenderInspection.Status.PARTIAL, partial.status());
    assertEquals("Render image is absent: iso.before.png", partial.reason());
    assertTrue(partial.entries().isEmpty());
  }

  @Test
  void checksSignatureThenHashBeforeClassifyingChunkFailures() throws Exception {
    byte[] unsupported = fixture("/contracts/render-png/invalid-ihdr-dimensions.png");
    String wrongHash = "sha256:" + "0".repeat(64);
    assertMalformedPng(Arrays.copyOf(unsupported, 7), wrongHash, "Invalid PNG signature");
    assertMalformedPng(unsupported, wrongHash, "Render SHA-256 does not match image");
    var failure =
        assertThrows(
            RenderPng.Invalid.class, () -> RenderPng.decode(unsupported, sha256(unsupported)));
    assertTrue(failure.unsupported);
    assertEquals("Render image is not 1600 by 900 RGB8 PNG", failure.getMessage());

    unsupported[29] ^= 1;
    assertMalformedPng(unsupported, sha256(unsupported), "Invalid PNG CRC");
  }

  @Test
  void matchingByteHashesStillRequireExactlyOneBoundedZlibStream() throws Exception {
    byte[] compressed = deflateZeros(PNG_IMAGE_BYTES);
    byte[] frame = fixture("/contracts/render-png/valid-two-idat.png");
    byte[] trailing = withImageData(frame, Arrays.copyOf(compressed, compressed.length + 1));
    byte[] oversized = withImageData(frame, deflateZeros(PNG_IMAGE_BYTES + 1));
    byte[] shortImage = withImageData(frame, deflateZeros(PNG_IMAGE_BYTES - 1));
    String reason = "Invalid decompressed image length or trailing data";
    for (byte[] png : new byte[][] {trailing, oversized, shortImage}) {
      assertMalformedPng(png, sha256(png), reason);
    }
    byte[] emptyImage = withImageData(frame, deflateZeros(0));
    assertMalformedPng(emptyImage, sha256(emptyImage), "Incomplete zlib stream");
  }

  private static void assertMalformedPng(byte[] png, String hash, String reason) {
    var failure = assertThrows(RenderPng.Invalid.class, () -> RenderPng.decode(png, hash));
    assertFalse(failure.unsupported);
    assertEquals(reason, failure.getMessage());
  }

  private static byte[] deflateZeros(int length) throws Exception {
    var compressed = new ByteArrayOutputStream();
    var deflater = new Deflater(9);
    try (var stream = new DeflaterOutputStream(compressed, deflater)) {
      stream.write(new byte[length]);
    } finally {
      deflater.end();
    }
    return compressed.toByteArray();
  }

  private static byte[] withImageData(byte[] frame, byte[] data) throws Exception {
    var bytes = new ByteArrayOutputStream();
    var output = new DataOutputStream(bytes);
    byte[] type = "IDAT".getBytes(StandardCharsets.US_ASCII);
    var crc = new CRC32();
    crc.update(type);
    crc.update(data);
    // Reuse the fixture's signature, IHDR and IEND so only the zlib stream varies.
    output.write(frame, 0, PNG_SIGNATURE_AND_HEADER_BYTES);
    output.writeInt(data.length);
    output.write(type);
    output.write(data);
    output.writeInt((int) crc.getValue());
    output.write(frame, frame.length - PNG_END_BYTES, PNG_END_BYTES);
    return bytes.toByteArray();
  }

  private static String sha256(byte[] bytes) throws Exception {
    return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  private Path writeFixture(String resource, String relativePath) throws Exception {
    Path file = site.resolve(relativePath);
    Files.createDirectories(file.getParent());
    return Files.write(file, fixture(resource));
  }

  private static byte[] fixture(String resource) throws Exception {
    try (var input = ArtifactInspectionBoundaryTest.class.getResourceAsStream(resource)) {
      return Objects.requireNonNull(input).readAllBytes();
    }
  }

  private static void copyTree(Path source, Path target) throws Exception {
    try (var paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path destination = target.resolve(source.relativize(path));
        if (Files.isDirectory(path)) Files.createDirectories(destination);
        else Files.copy(path, destination);
      }
    }
  }
}
