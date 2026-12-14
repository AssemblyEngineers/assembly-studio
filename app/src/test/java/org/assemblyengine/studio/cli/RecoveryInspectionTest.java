package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.studio.artifacts.OwnershipIndexInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecoveryInspectionTest {
  private static final Path INDEX_FIXTURES = Path.of("src/test/resources/ownership-index");

  @TempDir Path temp;

  @BeforeEach
  void physicalTempPath() throws Exception {
    temp = temp.toRealPath();
  }

  @Test
  void emptySiteIsInspectedWithoutPriorRunHistory() {
    var result = RecoveryInspection.inspect(temp);

    assertEquals(temp, result.site());
    assertNotNull(result.observedAt());
    assertEquals(ReceiptStoreInspection.Status.ABSENT, result.store().status());
    assertTrue(result.store().acceptedReceipts().isPresent());
    assertTrue(result.index().isPresent());
    assertEquals(OwnershipIndexInspection.Status.ABSENT, result.index().orElseThrow().status());
  }

  @Test
  void pendingMarkerIsVisibleWithoutPriorReceipts() throws Exception {
    Path marker = temp.resolve(".ae/index/pending.json");
    Files.createDirectories(marker.getParent());
    Files.writeString(marker, "{}");

    var result = RecoveryInspection.inspect(temp);

    assertEquals(ReceiptStoreInspection.Status.ABSENT, result.store().status());
    assertTrue(result.store().pendingIndex());
    assertTrue(result.store().reconciliation().isEmpty());
    assertEquals(OwnershipIndexInspection.Status.REFUSED, result.index().orElseThrow().status());
  }

  @Test
  void malformedReceiptStoreKeepsItsRefusalAndDoesNotReadIndex() throws Exception {
    Path receipt = temp.resolve("receipts/r-000000000001/receipt.json");
    Files.createDirectories(receipt.getParent());
    Files.writeString(receipt, "secret-content");

    var result = RecoveryInspection.inspect(temp);

    assertEquals(ReceiptStoreInspection.Status.MALFORMED, result.store().status());
    assertTrue(result.index().isEmpty());
    assertFalse(result.store().reason().contains("secret-content"));
  }

  @Test
  void acceptedStoreAndIndexAreReportedThroughExistingInspectors() throws Exception {
    Path source = INDEX_FIXTURES.resolve("drift-accepted");
    copyTree(source, temp);

    var result = RecoveryInspection.inspect(temp);

    assertEquals(ReceiptStoreInspection.Status.RECORDED, result.store().status());
    assertTrue(result.store().acceptedReceipts().isPresent());
    assertTrue(result.index().isPresent());
    assertEquals(OwnershipIndexInspection.Status.RECORDED, result.index().orElseThrow().status());
  }

  private static void copyTree(Path source, Path targetRoot) throws Exception {
    try (var files = Files.walk(source)) {
      for (Path file : files.toList()) {
        Path target = targetRoot.resolve(source.relativize(file).toString());
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
  }
}
