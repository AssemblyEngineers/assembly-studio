package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReceiptClearCountTest {
  private static final String RECEIPT = "r-000000000002";

  @Test
  void derivesClearsOnlyWhenTheResultAccountsForEveryRequestedCell(@TempDir Path site)
      throws Exception {
    Path fixture =
        Path.of(
            getClass()
                .getResource("/contracts/receipt-store/rolled-back/receipts/" + RECEIPT)
                .toURI());
    Path directory = Files.createDirectories(site.resolve("receipts").resolve(RECEIPT));
    Files.copy(fixture.resolve("request.json"), directory.resolve("request.json"));
    Path receipt = Files.copy(fixture.resolve("receipt.json"), directory.resolve("receipt.json"));

    var full = ReceiptInspection.inspect(site, RECEIPT);
    assertEquals(ReceiptInspection.Status.UNVERIFIED, full.status(), full.reason());
    assertEquals(256L, full.receipt().written());
    assertEquals(255L, full.receipt().clears());

    Files.writeString(
        receipt, Files.readString(receipt).replace("\"written\":256", "\"written\":255"));
    var partial = ReceiptInspection.inspect(site, RECEIPT);
    assertEquals(ReceiptInspection.Status.UNVERIFIED, partial.status(), partial.reason());
    assertEquals(256L, partial.receipt().cells());
    assertEquals(255L, partial.receipt().written());
    assertNull(partial.receipt().clears());
  }
}
