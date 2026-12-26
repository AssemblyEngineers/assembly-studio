package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecordLimitsTest {
  private static final int CELLS = 6_000;
  private static final RecordLimits DEFAULT = RecordLimits.DEFAULT;

  @TempDir Path temp;

  @BeforeEach
  void records() throws IOException {
    temp = temp.toRealPath();
    RecordFixtures.apply(temp, 1, CELLS);
    RecordFixtures.apply(temp, 2, 2);
  }

  @Test
  void aRecordPastOneMegabyteIsReadWhole() throws IOException {
    assertTrue(Files.size(file("request.json")) > 1 << 19);
    RecordFixtures.apply(temp, 3, 200_000);
    assertTrue(Files.size(temp.resolve("receipts/r-000000000003/request.json")) > 2 << 20);
    assertTrue(Files.size(temp.resolve("receipts/r-000000000003/receipt.json")) > 1 << 20);
    var store = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.RECORDED, store.status(), store.reason());
    assertEquals(
        Set.of("r-000000000001", "r-000000000002", "r-000000000003"),
        Set.copyOf(store.rollbackCandidates()));
    var large = ReceiptInspection.inspect(temp, "r-000000000003");
    assertEquals(ReceiptInspection.Status.UNVERIFIED, large.status(), large.reason());
    assertEquals(200_000L, large.receipt().cells());
    var listed = SiteArtifacts.read(temp, null).receipts();
    assertEquals("done", listed.get(0).state());
  }

  @Test
  void theMostCellsAreReadAndOneMoreIsListedAsTooLarge() {
    atAndPast(limits(CELLS, DEFAULT.requestBytes(), DEFAULT.entryBytes()), true);
    atAndPast(limits(CELLS - 1, DEFAULT.requestBytes(), DEFAULT.entryBytes()), false);
  }

  @Test
  void theMostRequestBytesAreReadAndOneMoreIsListedAsTooLarge() throws IOException {
    long size = Files.size(file("request.json"));
    atAndPast(limits(DEFAULT.cells(), size, DEFAULT.entryBytes()), true);
    atAndPast(limits(DEFAULT.cells(), size - 1, DEFAULT.entryBytes()), false);
  }

  @Test
  void theMostBytesOfAnEntryAreReadAndOneMoreIsListedAsTooLarge() throws IOException {
    // The longest entry of the large record is one of its cells.
    int longest = longestCell(Files.readString(file("request.json")));
    atAndPast(limits(DEFAULT.cells(), DEFAULT.requestBytes(), longest), true);
    atAndPast(limits(DEFAULT.cells(), DEFAULT.requestBytes(), longest - 1), false);
  }

  @Test
  void theMostReceiptBytesAreReadAndOneMoreRefusesTheStoreNamingTheRecord() throws IOException {
    long size = Files.size(file("receipt.json"));
    var at = DEFAULT.records(DEFAULT.cells(), DEFAULT.requestBytes(), size, DEFAULT.entryBytes());
    assertEquals(
        ReceiptStoreInspection.Status.RECORDED, ReceiptStoreInspection.inspect(temp, at).status());
    assertEquals(
        ReceiptInspection.Status.UNVERIFIED,
        ReceiptInspection.inspect(temp, "r-000000000001", at).status());
    var past =
        DEFAULT.records(DEFAULT.cells(), DEFAULT.requestBytes(), size - 1, DEFAULT.entryBytes());
    var store = ReceiptStoreInspection.inspect(temp, past);
    assertEquals(ReceiptStoreInspection.Status.REFUSED, store.status());
    assertTrue(
        store.reason().startsWith("r-000000000001: Record is too large for Studio. receipt.json"),
        store.reason());
    var record = ReceiptInspection.inspect(temp, "r-000000000001", past);
    assertTrue(record.tooLarge(), record.reason());
    var other = ReceiptInspection.inspect(temp, "r-000000000002", past);
    assertEquals(ReceiptInspection.Status.UNVERIFIED, other.status(), other.reason());
  }

  @Test
  void aTamperedLargeRequestIsStillRefused() throws IOException {
    Path request = file("request.json");
    String text = Files.readString(request);
    // A later cell, so that everything before it was accepted.
    int at = text.lastIndexOf("minecraft:stone");
    Files.writeString(request, text.substring(0, at) + "minecraft:grass" + text.substring(at + 15));
    var record = ReceiptInspection.inspect(temp, "r-000000000001");
    assertEquals(ReceiptInspection.Status.MALFORMED, record.status());
    assertEquals("Receipt request fingerprint does not match its bytes", record.reason());
    var store = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.MALFORMED, store.status());
    assertEquals("Request fingerprint mismatch", store.reason());
  }

  /// A lost quote runs one entry to the end of the file, past the most bytes of an entry, before
  /// the file has given its fingerprint.
  @Test
  void aDamagedRequestThatReachesALimitIsRefusedAsChangedAndNotAsTooLarge() throws IOException {
    Path request = file("request.json");
    int longest = longestCell(Files.readString(request));
    var limits = limits(DEFAULT.cells(), DEFAULT.requestBytes(), longest);
    String text = Files.readString(request);
    int quote = text.indexOf("minecraft:stone") + "minecraft:stone".length();
    Files.writeString(request, text.substring(0, quote) + text.substring(quote + 1));

    var record = ReceiptInspection.inspect(temp, "r-000000000001", limits);
    var store = ReceiptStoreInspection.inspect(temp, limits);

    assertEquals(ReceiptInspection.Status.MALFORMED, record.status(), record.reason());
    assertEquals("Receipt request fingerprint does not match its bytes", record.reason());
    assertEquals(ReceiptStoreInspection.Status.MALFORMED, store.status(), store.reason());
    assertEquals("Request fingerprint mismatch", store.reason());
    assertNotNull(store.rollbackStoreProblem());
  }

  @Test
  void aChangedRequestThatIsNotCanonicalSaysTheFingerprintFirst() throws IOException {
    Path request = file("request.json");
    Files.writeString(request, Files.readString(request).replace("]}]]}", "]}] ]}"));
    Files.writeString(request, Files.readString(request) + " ");
    var store = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.MALFORMED, store.status());
    assertEquals("Request fingerprint mismatch", store.reason());
  }

  @Test
  void aLargeRollbackIsCheckedAgainstItsApply() throws IOException {
    RecordFixtures.rollback(temp, 3, 1, CELLS);
    var store = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.RECORDED, store.status(), store.reason());
    assertEquals(Set.of("r-000000000002"), Set.copyOf(store.rollbackCandidates()));
  }

  @Test
  void aRollbackOfFewerCellsThanItsLargeApplyIsRefused() throws IOException {
    RecordFixtures.rollback(temp, 3, 1, CELLS - 1);
    var store = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.MALFORMED, store.status());
    assertEquals("Invalid rollback request", store.reason());
  }

  @Test
  void aRollbackThatPutsBackAnotherBlockThanItsApplyReplacedIsRefused() throws IOException {
    Path rollback = RecordFixtures.rollback(temp, 3, 1, CELLS);
    Path request = rollback.resolve("request.json");
    String before = fingerprint(request);
    String text = Files.readString(request);
    int at = text.lastIndexOf("minecraft:air");
    Files.writeString(request, text.substring(0, at) + "minecraft:ice" + text.substring(at + 13));
    Path receipt = rollback.resolve("receipt.json");
    Files.writeString(receipt, Files.readString(receipt).replace(before, fingerprint(request)));
    var store = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.MALFORMED, store.status());
    assertEquals("Invalid rollback request", store.reason());
  }

  @Test
  void theCellsOfAppliesThatWaitForTheirRollbacksAreHeldUpToATotal() throws Exception {
    var first = recordedCells(1);
    var second = recordedCells(2);
    var held = new ReceiptStoreInspection.HeldCells(limits(CELLS, 1, 1));

    held.keep("first", first);
    held.keep("second", second);

    assertNull(held.remove("second"));
    assertSame(first, held.remove("first"));
    held.keep("second", second);
    assertSame(second, held.remove("second"));
  }

  /// Cells that say much fill the memory long before their number does.
  @Test
  void theCellsHeldForRollbacksAreBoundedByTheirMemoryToo() throws Exception {
    var plain = recordedCells(1);
    Path request = temp.resolve("receipts/r-000000000001/request.json");
    change(
        request,
        "\"block\":\"minecraft:stone\",",
        "\"block\":\"minecraft:stone\",\"payload\":\"" + "x".repeat(10_000) + "\",");
    var saying = recordedCells(1);
    assertTrue(saying.bytes() > plain.bytes() + 10_000, saying.bytes() + " and " + plain.bytes());
    var held = new ReceiptStoreInspection.HeldCells(DEFAULT.holding(saying.bytes()));

    held.keep("saying", saying);
    held.keep("plain", plain);

    assertNull(held.remove("plain"));
    assertSame(saying, held.remove("saying"));
    held.keep("plain", plain);
    assertSame(plain, held.remove("plain"));
  }

  @Test
  void appliesRolledBackNewestFirstPastTheCellsHeldAreReadAgain() throws IOException {
    RecordFixtures.apply(temp, 3, CELLS);
    RecordFixtures.rollback(temp, 4, 3, CELLS);
    RecordFixtures.rollback(temp, 5, 1, CELLS);
    var limits = limits(CELLS, DEFAULT.requestBytes(), DEFAULT.entryBytes());

    var store = ReceiptStoreInspection.inspect(temp, limits);

    assertEquals(ReceiptStoreInspection.Status.RECORDED, store.status(), store.reason());
    assertEquals(Set.of("r-000000000002"), Set.copyOf(store.rollbackCandidates()));
  }

  @Test
  void anApplyReadAgainHasToBeTheFileFirstRead() throws Exception {
    Path rollback = RecordFixtures.rollback(temp, 3, 1, CELLS);
    var mine = new ReceiptStoreEntry.Kept();
    var theirs = entry("r-000000000001", new ReceiptStoreEntry.Kept());
    var reversal = entry(rollback.getFileName().toString(), mine);
    change(file("request.json"), "\"not_after_tick\":1000", "\"not_after_tick\":1001");

    var refused =
        assertThrows(
            ReceiptStoreInspection.Failure.class,
            () -> ReceiptStoreRelationships.checkRollback(reversal, mine.cells, theirs, null));

    assertEquals("Request fingerprint mismatch", refused.getMessage());
  }

  private ReceiptStoreEntry entry(String id, ReceiptStoreEntry.Kept cells) throws Exception {
    var files = ReceiptStoreFiles.entryFiles(temp.resolve("receipts").resolve(id));
    return ReceiptStoreEntry.decode(id, files, DEFAULT, cells);
  }

  private RecordedCells recordedCells(int sequence) throws Exception {
    var cells = new RecordedCells();
    Path request = temp.resolve("receipts/" + RecordFixtures.id(sequence) + "/request.json");
    RecordReader.request(request, DEFAULT, cells);
    return cells;
  }

  @Test
  void aFileThatCannotBeOpenedNamesItsRecordAndStillBlocksRollback() throws IOException {
    for (String name : List.of("receipt.json", "request.json")) {
      Path file = file(name);
      var permissions = Files.getPosixFilePermissions(file);
      try {
        Files.setPosixFilePermissions(file, Set.of());
        var store = ReceiptStoreInspection.inspect(temp);
        assertEquals(ReceiptStoreInspection.Status.UNREADABLE, store.status());
        assertEquals("r-000000000001: Studio can’t read its " + name, store.reason());
        assertNotNull(store.rollbackStoreProblem());
      } finally {
        Files.setPosixFilePermissions(file, permissions);
      }
    }
  }

  @Test
  void aUnitHoldsOneToTheMostCellsOfAUnit() throws IOException {
    int most = ReceiptRequestSchema.MAX_UNIT_CELLS;
    RecordFixtures.apply(temp, 3, most + 1);
    Path record = temp.resolve("receipts/r-000000000003");

    oneUnit(record, most + 1);
    assertMalformed("Invalid receipt request");
    RecordFixtures.apply(temp, 3, most);
    oneUnit(record, most);
    var store = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.RECORDED, store.status(), store.reason());
    rewrite(record, request -> request.replace("\"units\":[[", "\"units\":[[],["));
    assertMalformed("Invalid receipt request");
  }

  @Test
  void aNullValueInEitherFileIsRefused() throws IOException {
    Path record = temp.resolve("receipts/r-000000000002");
    rewrite(record, request -> request.replace("\"masks\":{}", "\"masks\":{\"a\":null}"));
    assertMalformed("Null request value");

    RecordFixtures.apply(temp, 2, 2);
    change(record.resolve("receipt.json"), "\"server\":\"sandbox\"", "\"server\":null");
    assertMalformed("Null receipt value");
  }

  @Test
  void aRollbackOfAnApplyTooLargeToReadIsNotCheckedAgainstItsCells() throws IOException {
    // The rollback is within the most cells and its Apply is not.
    RecordFixtures.rollback(temp, 3, 1, CELLS - 1);
    var limits = limits(CELLS - 1, DEFAULT.requestBytes(), DEFAULT.entryBytes());

    var store = ReceiptStoreInspection.inspect(temp, limits);

    assertEquals(ReceiptStoreInspection.Status.RECORDED, store.status(), store.reason());
  }

  @Test
  void aStoppedCheckOfTheReceiptsStaysInterrupted() {
    Thread.currentThread().interrupt();
    try {
      var store = ReceiptStoreInspection.inspect(temp);
      assertEquals(ReceiptStoreInspection.Status.UNREADABLE, store.status(), store.reason());
      assertTrue(Thread.currentThread().isInterrupted());
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void theReadersOfAStoreCheckEndWithIt() throws Exception {
    var before = readers();

    ReceiptStoreInspection.inspect(temp);

    for (Thread reader : readers())
      if (!before.contains(reader)) {
        reader.join(5_000);
        assertFalse(reader.isAlive(), reader.getName());
      }
  }

  private static Set<Thread> readers() {
    return Thread.getAllStackTraces().keySet().stream()
        .filter(thread -> thread.getName().startsWith(ReceiptStoreInspection.READER))
        .collect(Collectors.toSet());
  }

  private void assertMalformed(String reason) {
    var store = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.MALFORMED, store.status(), store.reason());
    assertEquals(reason, store.reason());
  }

  /// Makes the record's cells one unit, and its rollback order that of one unit.
  private static void oneUnit(Path record, int cells) throws IOException {
    rewrite(record, request -> request.replace("}],[{", "},{"));
    Path receipt = record.resolve("receipt.json");
    Files.writeString(
        receipt,
        Files.readString(receipt)
            .replaceFirst("\"rollback_order\":\\[[0-9,]+]", "\"rollback_order\":[0]"));
  }

  /// Changes a record's request, and the fingerprint its receipt states of it.
  private static void rewrite(Path record, UnaryOperator<String> change) throws IOException {
    Path request = record.resolve("request.json");
    String before = fingerprint(request);
    String text = Files.readString(request);
    String changed = change.apply(text);
    assertFalse(changed.equals(text));
    Files.writeString(request, changed);
    Path receipt = record.resolve("receipt.json");
    Files.writeString(receipt, Files.readString(receipt).replace(before, fingerprint(request)));
  }

  @Test
  void aNumberWrittenWithALeadingZeroIsRefused() throws IOException {
    change(file("receipt.json"), "_order\":[5999,", "_order\":[05999,");
    assertEquals(
        ReceiptInspection.Status.MALFORMED,
        ReceiptInspection.inspect(temp, "r-000000000001").status());
  }

  @Test
  void aChunkListedTwiceIsRefused() throws IOException {
    change(file("receipt.json"), "{\"kind\"", "{\"confirm_chunks\":[[0,0]],\"kind\"");
    assertEquals(
        ReceiptInspection.Status.UNVERIFIED,
        ReceiptInspection.inspect(temp, "r-000000000001").status());
    change(file("receipt.json"), "[[0,0]]", "[[0,0],[0,0]]");
    assertEquals(
        ReceiptInspection.Status.MALFORMED,
        ReceiptInspection.inspect(temp, "r-000000000001").status());
  }

  private static void change(Path file, String from, String to) throws IOException {
    String text = Files.readString(file);
    assertTrue(text.contains(from), from);
    Files.writeString(file, text.replace(from, to));
  }

  private static String fingerprint(Path file) throws IOException {
    try {
      var digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
      return "sha256:" + HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }

  private void atAndPast(RecordLimits limits, boolean within) {
    var store = ReceiptStoreInspection.inspect(temp, limits);
    assertEquals(ReceiptStoreInspection.Status.RECORDED, store.status(), store.reason());
    var large = store.receipts().get(0);
    var small = store.receipts().get(1);
    assertNull(small.tooLarge());
    assertEquals("minecraft:overworld", large.dimension());
    var record = ReceiptInspection.inspect(temp, "r-000000000001", limits);
    var other = ReceiptInspection.inspect(temp, "r-000000000002", limits);
    assertEquals(ReceiptInspection.Status.UNVERIFIED, other.status(), other.reason());
    if (within) {
      assertNull(large.tooLarge());
      assertEquals(
          Set.of("r-000000000001", "r-000000000002"), Set.copyOf(store.rollbackCandidates()));
      assertEquals(ReceiptInspection.Status.UNVERIFIED, record.status(), record.reason());
    } else {
      assertNotNull(large.tooLarge());
      assertEquals(Set.of("r-000000000002"), Set.copyOf(store.rollbackCandidates()));
      assertTrue(record.tooLarge(), record.reason());
      assertEquals(large.tooLarge(), record.reason());
    }
  }

  private static RecordLimits limits(int cells, long requestBytes, int entryBytes) {
    return DEFAULT.records(cells, requestBytes, DEFAULT.receiptBytes(), entryBytes);
  }

  private static int longestCell(String request) {
    int longest = 0;
    int start = request.indexOf("\"units\":[") + 9;
    for (String unit : request.substring(start, request.length() - 2).split("(?<=\\}\\]),"))
      longest = Math.max(longest, unit.length() - 2);
    return longest;
  }

  private Path file(String name) {
    return temp.resolve("receipts/r-000000000001").resolve(name);
  }
}
