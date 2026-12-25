package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReceiptDirectoryTest {
  private static final String RECEIPT_ID = "r-000000000001";
  private static final String FIXTURES = "/contracts/receipt-store/";

  @TempDir Path temporary;

  @Test
  void acceptsSelectedReceiptStoreFixturesAsUnverified() throws Exception {
    for (String fixture : List.of("prepared", "applied", "rolled-back", "applied-index-only")) {
      Path site = copyFixture(fixture);
      try (Stream<Path> receipts = Files.list(site.resolve("receipts"))) {
        for (Path directory : receipts.toList()) {
          var result = ReceiptInspection.inspect(site, directory.getFileName().toString());
          assertEquals(ReceiptInspection.Status.UNVERIFIED, result.status(), directory.toString());
        }
      }
    }
  }

  @Test
  void detectsFixtureResultsFromAnotherRequestAndUnexpectedReviewName() throws Exception {
    var wrongResult =
        ReceiptInspection.inspect(copyFixture("result-of-another-request"), RECEIPT_ID);
    assertEquals(ReceiptInspection.Status.MALFORMED, wrongResult.status());
    assertTrue(wrongResult.reason().toLowerCase().contains("result"), wrongResult.reason());

    var wrongReview = ReceiptInspection.inspect(copyFixture("review-by-another-name"), RECEIPT_ID);
    assertEquals(ReceiptInspection.Status.MALFORMED, wrongReview.status());
    assertTrue(
        wrongReview.reason().toLowerCase().contains("unexpected file"), wrongReview.reason());
  }

  @Test
  void rejectsWrongRecordedRequestHashAndNoncanonicalRequestWithCorrectHash() throws Exception {
    Path site = copyFixture("prepared");
    Path request = request(site);
    String original = Files.readString(request);
    Path receipt = receipt(site);
    Files.writeString(
        receipt, Files.readString(receipt).replace(hash(original), hash("different")));
    assertMalformed(site, "fingerprint");

    Files.writeString(request, " " + original);
    Files.writeString(
        receipt, Files.readString(receipt).replace(hash("different"), hash(" " + original)));
    assertMalformed(site, "canonical");
  }

  @Test
  void rejectsReceiptRequestKeyMismatchEvenWhenItsHashMatches() throws Exception {
    Path site = copyFixture("prepared");
    Path requestFile = request(site);
    String changed =
        Files.readString(requestFile)
            .replace("p-49bcd844612d72ac:r-000000000001", "p-49bcd844612d72ac:r-000000000002");
    Files.writeString(requestFile, changed);
    updateRequestFingerprint(site, changed);
    assertMalformed(site, "key");
  }

  @Test
  void rejectsEachResultIdentityAndCountMismatch() throws Exception {
    List<String[]> changes =
        List.of(
            new String[] {
              "\"key\":\"p-49bcd844612d72ac:r-000000000001\"",
              "\"key\":\"p-49bcd844612d72ac:r-000000000002\""
            },
            new String[] {
              "\"id\":\"tx-f2ed4d1003dbba4c18bf78d5477e8619d5a337c9ec04d25cd7106d54ba51f053\"",
              "\"id\":\"tx-" + "0".repeat(64) + "\""
            },
            new String[] {"\"cells\":256", "\"cells\":255"},
            new String[] {
              "\"request\":\"sha256:73e394bbd04483cd8f5178ec6ea9a88a1aa5d57dca2bdfd7baa0b8a940c4f2d5\"",
              "\"request\":\"sha256:" + "0".repeat(64) + "\""
            });
    for (String[] change : changes) {
      Path site = copyFixture("applied");
      Path receipt = receipt(site);
      String original = Files.readString(receipt);
      assertTrue(original.contains(change[0]), change[0]);
      int match = original.lastIndexOf(change[0]);
      Files.writeString(
          receipt,
          original.substring(0, match)
              + change[1]
              + original.substring(match + change[0].length()));
      var result = ReceiptInspection.inspect(site, RECEIPT_ID);
      assertEquals(ReceiptInspection.Status.MALFORMED, result.status(), change[0]);
      assertTrue(result.reason().toLowerCase().contains("result"), result.reason());
    }
  }

  @Test
  void reportsMissingRequestAsPartialAndUnrecordedRequestAsMalformed() throws Exception {
    Path site = copyFixture("prepared");
    Files.delete(request(site));
    var absent = ReceiptInspection.inspect(site, RECEIPT_ID);
    assertEquals(ReceiptInspection.Status.PARTIAL, absent.status());
    assertTrue(absent.reason().toLowerCase().contains("request"), absent.reason());

    site = copyFixture("applied-index-only");
    Files.writeString(site.resolve("receipts/r-000000000003/request.json"), "{}");
    var unrecorded = ReceiptInspection.inspect(site, "r-000000000003");
    assertEquals(ReceiptInspection.Status.MALFORMED, unrecorded.status());
    assertTrue(unrecorded.reason().toLowerCase().contains("fingerprint"), unrecorded.reason());
  }

  @Test
  void enforcesReceiptDirectoryAllowlistAndRegularFiles() throws Exception {
    Path site = copyFixture("prepared");
    Path dir = receipt(site).getParent();
    Files.writeString(dir.resolve("unexpected.json"), "{}");
    assertMalformed(site, "unexpected file");

    site = copyFixture("prepared");
    dir = receipt(site).getParent();
    Files.writeString(dir.resolve("review.json"), "{}");
    assertEquals(
        ReceiptInspection.Status.UNVERIFIED, ReceiptInspection.inspect(site, RECEIPT_ID).status());

    site = copyFixture("prepared");
    dir = receipt(site).getParent();
    Files.createDirectory(dir.resolve("review.json"));
    var nonRegular = ReceiptInspection.inspect(site, RECEIPT_ID);
    assertEquals(ReceiptInspection.Status.UNREADABLE, nonRegular.status());
    assertTrue(nonRegular.reason().toLowerCase().contains("regular file"), nonRegular.reason());
  }

  @Test
  void refusesStaticSymlinksAndResourceBounds() throws Exception {
    Path site = copyFixture("prepared");
    Path dir = receipt(site).getParent();
    Path outside = Files.writeString(temporary.resolve("outside"), "{}");
    Files.delete(dir.resolve("request.json"));
    Files.createSymbolicLink(dir.resolve("request.json"), outside);
    assertRefused(site, "symbolic link");

    site = copyFixture("prepared");
    Path request = request(site);
    RecordFixtures.sparse(request, RecordLimits.DEFAULT.requestBytes() + 1);
    assertRefused(site, "record is too large");

    site = copyFixture("prepared");
    request = request(site);
    Files.writeString(request, "[".repeat(33) + "]".repeat(33));
    assertRefused(site, "nesting limit");

    site = copyFixture("prepared");
    Files.write(request(site), new byte[] {(byte) 0xc3, (byte) 0x28});
    var invalidUtf8 = ReceiptInspection.inspect(site, RECEIPT_ID);
    assertEquals(ReceiptInspection.Status.MALFORMED, invalidUtf8.status());
    assertTrue(invalidUtf8.reason().toLowerCase().contains("utf-8"), invalidUtf8.reason());
  }

  private Path copyFixture(String name) throws Exception {
    Path site = Files.createTempDirectory(temporary, name + "-");
    Path source = Path.of(getClass().getResource(FIXTURES + name).toURI());
    try (Stream<Path> paths = Files.walk(source)) {
      for (Path entry : paths.toList()) {
        Path target = site.resolve(source.relativize(entry).toString());
        if (Files.isDirectory(entry)) Files.createDirectories(target);
        else Files.copy(entry, target);
      }
    }
    return site;
  }

  private static Path receipt(Path site) {
    return site.resolve("receipts").resolve(RECEIPT_ID).resolve("receipt.json");
  }

  private static Path request(Path site) {
    return receipt(site).resolveSibling("request.json");
  }

  private static void updateRequestFingerprint(Path site, String requestText) throws IOException {
    Path receipt = receipt(site);
    String text = Files.readString(receipt);
    int start = text.indexOf("sha256:");
    Files.writeString(
        receipt, text.substring(0, start) + hash(requestText) + text.substring(start + 7 + 64));
  }

  private static String hash(String text) {
    try {
      return "sha256:"
          + HexFormat.of()
              .formatHex(
                  MessageDigest.getInstance("SHA-256")
                      .digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }

  private void assertMalformed(Path site, String reason) {
    var result = ReceiptInspection.inspect(site, RECEIPT_ID);
    assertEquals(ReceiptInspection.Status.MALFORMED, result.status());
    assertTrue(result.reason().toLowerCase().contains(reason), result.reason());
  }

  private void assertRefused(Path site, String reason) {
    var result = ReceiptInspection.inspect(site, RECEIPT_ID);
    assertEquals(ReceiptInspection.Status.REFUSED, result.status());
    assertTrue(result.reason().toLowerCase().contains(reason), result.reason());
  }
}
