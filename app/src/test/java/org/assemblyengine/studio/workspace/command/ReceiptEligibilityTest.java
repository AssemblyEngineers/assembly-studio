package org.assemblyengine.studio.workspace.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReceiptEligibilityTest {
  private static final String RECEIPT_ID = "r-000000000001";

  // A done Apply receipt in the engine's canonical form (sorted keys, no trailing newline), saved
  // without the request that belongs beside it.
  private static final String RECEIPT =
      """
      {"index":{"after":"sha256:9c2e71b0d4f6a8c1e3b5d7f9a2c4e6b8d0f2a4c6e8b1d3f5a7c9e2b4d6f8a0c3"},\
      "kind":"apply","plan_id":"p-1c07e2d4a8b60e13","receipt_id":"r-000000000001",\
      "request":"sha256:44a9e0d2c6f8b1a3d5e7c9f2b4d6a8e1c3f5b7d9a2c4e6f8b1d3a5c7e9f2b4d6",\
      "result":{"cells":1104,"finished_tick":2210440,\
      "id":"tx-5be0c1f3a7d9e2b4c6f8a1d3e5b7c9f2a4d6e8b1c3f5a7d9e2b4c6f8a1d3e5b7",\
      "key":"p-1c07e2d4a8b60e13:r-000000000001",\
      "request":"sha256:44a9e0d2c6f8b1a3d5e7c9f2b4d6a8e1c3f5b7d9a2c4e6f8b1d3a5c7e9f2b4d6",\
      "state":"done","written":1104},"server":"sandbox-1","state":"done"}\
      """;

  @Test
  void aReceiptWithoutItsRequestNamesTheMissingRequest(@TempDir Path site) throws IOException {
    var directory = Files.createDirectories(site.resolve("receipts").resolve(RECEIPT_ID));
    Files.writeString(directory.resolve("receipt.json"), RECEIPT);

    var result = ReceiptInspection.inspect(site, RECEIPT_ID);

    assertEquals(ReceiptInspection.Status.PARTIAL, result.status(), result.reason());
    assertEquals(
        "The request saved with this receipt is missing, so its result can’t be verified.",
        ReceiptEligibility.readReason(result));
  }
}
