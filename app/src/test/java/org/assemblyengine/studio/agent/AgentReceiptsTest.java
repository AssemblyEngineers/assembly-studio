package org.assemblyengine.studio.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentReceiptsTest {
  private static final Path RECEIPT =
      Path.of(
          "src/test/resources/contracts/receipt-store/applied-index-only/receipts/r-000000000003/receipt.json");

  @TempDir Path site;

  @BeforeEach
  void physicalSitePath() throws Exception {
    site = site.toRealPath();
  }

  @Test
  void baselineReceiptsAreNeverReportedEvenWhenRemovedAndRestored() throws Exception {
    Path existing = receipt("r-000000000001");
    var observer = AgentReceipts.begin(site);
    assertEquals(List.of(), observer.poll());
    Files.delete(existing);
    assertEquals(List.of(), observer.poll());
    receipt("r-000000000001");
    assertEquals(List.of(), observer.poll());
  }

  @Test
  void midTurnAndFinalScansReportOnlyNewReceiptsInOrderOnce() throws Exception {
    receipt("r-000000000001");
    var observer = AgentReceipts.begin(site);
    receipt("r-000000000003");
    Path second = receipt("r-000000000002");
    assertEquals(List.of("r-000000000002", "r-000000000003"), observer.poll());
    assertEquals(List.of(), observer.poll());
    Files.delete(second);
    observer.poll();
    receipt("r-000000000002");
    receipt("r-000000000004");
    assertEquals(List.of("r-000000000004"), observer.poll());
    assertEquals(List.of(), observer.poll());
  }

  @Test
  void absentStoreCanAppearDuringTheTurnAndDisappearAgain() throws Exception {
    var observer = AgentReceipts.begin(site);
    assertEquals(List.of(), observer.poll());
    Path published = receipt("r-000000000001");
    assertEquals(List.of("r-000000000001"), observer.poll());
    Files.delete(published);
    Files.delete(published.getParent());
    Files.delete(site.resolve("receipts"));
    assertEquals(List.of(), observer.poll());
    receipt("r-000000000001");
    receipt("r-000000000002");
    assertEquals(List.of("r-000000000002"), observer.poll());
  }

  @Test
  void aReceiptDirectoryIsNotReportedBeforeItsReceiptFileAppears() throws Exception {
    Files.createDirectories(site.resolve("receipts/r-000000000001"));
    var observer = AgentReceipts.begin(site);
    assertEquals(List.of(), observer.poll());
    receipt("r-000000000001");
    assertEquals(List.of("r-000000000001"), observer.poll());
  }

  @Test
  void unrelatedNamesAndNonReceiptEntriesAreIgnored() throws Exception {
    var store = Files.createDirectory(site.resolve("receipts"));
    Files.createDirectories(store.resolve("unrelated/receipt.json"));
    Files.createDirectories(store.resolve("r-1/receipt.json"));
    Files.createDirectories(store.resolve("r-000000000001-extra/receipt.json"));
    Files.createDirectories(store.resolve("r-000000000001/receipt.json"));
    Files.createFile(store.resolve("r-000000000002"));
    Files.createDirectories(store.resolve("r-000000000003"));
    var observer = AgentReceipts.begin(site);
    assertEquals(List.of(), observer.poll());
    receipt("r-000000000004");
    assertEquals(List.of("r-000000000004"), observer.poll());
  }

  @Test
  void rejectsLinkedSitesAndSiteAncestors() throws Exception {
    Path real = Files.createDirectory(site.resolve("real"));
    Files.createDirectory(real.resolve("nested"));
    Path linked = Files.createSymbolicLink(site.resolve("linked"), real);
    assertThrows(IOException.class, () -> AgentReceipts.begin(linked));
    assertThrows(IOException.class, () -> AgentReceipts.begin(linked.resolve("nested")));
  }

  @Test
  void rejectsLinkedStoresReceiptDirectoriesAndReceiptFiles() throws Exception {
    Path outside = Files.createDirectory(site.resolve("outside"));
    Path store = site.resolve("receipts");
    Files.createSymbolicLink(store, outside);
    assertThrows(IOException.class, () -> AgentReceipts.begin(site));
    Files.delete(store);
    Files.createDirectory(store);
    Path entry = store.resolve("r-000000000001");
    Files.createSymbolicLink(entry, outside);
    assertThrows(IOException.class, () -> AgentReceipts.begin(site));
    Files.delete(entry);
    Files.createDirectory(entry);
    Path target = Files.writeString(outside.resolve("receipt.json"), "not a receipt");
    Files.createSymbolicLink(entry.resolve("receipt.json"), target);
    assertThrows(IOException.class, () -> AgentReceipts.begin(site));
  }

  @Test
  void refusesAStoreReplacedByASymlinkAfterTheBaseline() throws Exception {
    var observer = AgentReceipts.begin(site);
    Path outside = Files.createDirectory(site.resolve("outside"));
    Files.createSymbolicLink(site.resolve("receipts"), outside);
    assertThrows(IOException.class, observer::poll);
  }

  @Test
  void failedPollDoesNotConsumeAnyNewReceipt() throws Exception {
    receipt("r-000000000001");
    var observer = AgentReceipts.begin(site);
    receipt("r-000000000002");
    Path invalid = site.resolve("receipts/r-000000000003");
    Files.createSymbolicLink(invalid, site.resolve("missing"));
    assertThrows(IOException.class, observer::poll);
    Files.delete(invalid);
    assertEquals(List.of("r-000000000002"), observer.poll());
    assertEquals(List.of(), observer.poll());
  }

  @Test
  void baselineFailureCannotBecomeAnEmptyBaseline() throws Exception {
    Path store = Files.writeString(site.resolve("receipts"), "not a directory");
    assertThrows(IOException.class, () -> AgentReceipts.begin(site));
    Files.delete(store);
    receipt("r-000000000001");
    var observer = AgentReceipts.begin(site);
    assertEquals(List.of(), observer.poll());
  }

  @Test
  void invalidAndMissingSitesFailRatherThanLookingLikeMissingStores() {
    assertThrows(IOException.class, () -> AgentReceipts.begin(site.resolve("missing")));
  }

  @Test
  void unreadableStoreFailsBothBaselineAndPolling() throws Exception {
    Path store = Files.createDirectory(site.resolve("receipts"));
    assumeTrue(Files.getFileStore(store).supportsFileAttributeView("posix"));
    var observer = AgentReceipts.begin(site);
    Set<PosixFilePermission> original = Files.getPosixFilePermissions(store);
    try {
      Files.setPosixFilePermissions(store, Set.of());
      assumeTrue(!Files.isReadable(store), "Requires a user subject to file permissions");
      assertThrows(IOException.class, () -> AgentReceipts.begin(site));
      assertThrows(IOException.class, observer::poll);
    } finally {
      Files.setPosixFilePermissions(store, original);
    }
    receipt("r-000000000001");
    assertEquals(List.of("r-000000000001"), observer.poll());
  }

  @Test
  void publishesALargeReceiptWithoutReadingItsContents() throws Exception {
    var observer = AgentReceipts.begin(site);
    Path file = receipt("r-000000000001");
    // Past any size Studio reads: whether a record can be read is told where it is shown.
    try (var access = new java.io.RandomAccessFile(file.toFile(), "rw")) {
      access.setLength(1L << 32);
    }
    assertEquals(List.of("r-000000000001"), observer.poll());
    assertEquals(List.of(), AgentReceipts.begin(site).poll());
  }

  @Test
  void boundsEnumerationEvenWhenEveryEntryHasAnUnrelatedName() throws Exception {
    var store = Files.createDirectory(site.resolve("receipts"));
    for (int i = 0; i <= 10_000; i++) Files.createFile(store.resolve("unrelated-" + i));
    assertThrows(IOException.class, () -> AgentReceipts.begin(site));
  }

  private Path receipt(String id) throws IOException {
    Path directory = Files.createDirectories(site.resolve("receipts").resolve(id));
    return Files.writeString(
        directory.resolve("receipt.json"), Files.readString(RECEIPT).replace("r-000000000003", id));
  }
}
