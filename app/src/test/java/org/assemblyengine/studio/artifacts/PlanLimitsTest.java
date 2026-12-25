package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Each limit is of a whole plan, so each is tried at the plan's own size and one short of it.
class PlanLimitsTest {
  private static final PlanLimits ROOMY = PlanLimits.DEFAULT;
  // 800 cells in six cell files.
  private static final int CELLS = 800;

  @TempDir Path site;

  private String small() throws IOException {
    return BoxPlan.of(40, 1, 20).unitSize(1).write(site);
  }

  @Test
  void countsCellsAcrossFiles() throws Exception {
    String id = small();

    assertRead(id, limits(ROOMY.listedCells(), CELLS, ROOMY.planBytes(), ROOMY.documentBytes()));
    var past = limits(ROOMY.listedCells(), CELLS - 1, ROOMY.planBytes(), ROOMY.documentBytes());
    var refused = refused(id, past);
    Path last = folder(id).resolve("cells/c.2.1.json");
    assertEquals(
        "Plan is too large for Studio. cells/c.2.1.json ("
            + String.format(java.util.Locale.ROOT, "%,d", Files.size(last))
            + " bytes) takes it past 799 cells, the most Studio reads.",
        refused.reason());
  }

  @Test
  void addsTheBytesOfEveryFile() throws Exception {
    String id = small();
    long bytes = BoxPlan.bytes(site, id);

    assertRead(id, limits(ROOMY.listedCells(), ROOMY.cells(), bytes, ROOMY.documentBytes()));
    var past = limits(ROOMY.listedCells(), ROOMY.cells(), bytes - 1, ROOMY.documentBytes());
    var refused = refused(id, past);
    // The block list is the last file read.
    assertTrue(refused.reason().contains("registry.json ("), refused.reason());
    assertTrue(refused.reason().contains("of one plan."), refused.reason());
  }

  @Test
  void boundsTheFilesThatAreParsedWhole() throws Exception {
    String id = small();
    int manifest = (int) Files.size(folder(id).resolve("manifest.json"));

    assertRead(id, limits(ROOMY.listedCells(), ROOMY.cells(), ROOMY.planBytes(), manifest));
    var past = limits(ROOMY.listedCells(), ROOMY.cells(), ROOMY.planBytes(), manifest - 1);
    var refused = refused(id, past);
    assertEquals(
        String.format(
            java.util.Locale.ROOT,
            "Plan is too large for Studio. manifest.json is %,d bytes, and Studio reads this file"
                + " up to %,d.",
            manifest,
            manifest - 1),
        refused.reason());
  }

  /// One unit of 800 positions is one entry of `order.json`, and longer than the manifest.
  @Test
  void boundsOneEntryOfAFileReadByEntry() throws Exception {
    String id = BoxPlan.of(40, 1, 20).write(site);
    int unit = (int) Files.size(folder(id).resolve("order.json")) - "{\"units\":[]}".length();

    assertRead(id, limits(ROOMY.listedCells(), ROOMY.cells(), ROOMY.planBytes(), unit));
    var past = limits(ROOMY.listedCells(), ROOMY.cells(), ROOMY.planBytes(), unit - 1);
    var refused = refused(id, past);
    assertTrue(
        refused.reason().contains("order.json holds an entry of more than"), refused.reason());
  }

  @Test
  void boundsTheFilesInTheFolderAndInTheManifest() throws Exception {
    String id = small();
    // The manifest, the block list, the order, the cells folder and its six files.
    int entries = 10;

    assertRead(id, files(entries));
    assertTrue(
        refused(id, files(entries - 1)).reason().contains("Its folder holds more than 9 files"));
    // The manifest lists the block list, the order and the six cell files.
    assertTrue(refused(id, files(7)).reason().contains("manifest.json lists more than 7 files"));
  }

  @Test
  void countsFloatingCellsOnTheirOwn() throws Exception {
    String id = BoxPlan.of(40, 1, 20).unitSize(1).floating(CELLS + 1).write(site);

    assertRead(
        id, limits(ROOMY.listedCells(), CELLS + 1, ROOMY.planBytes(), ROOMY.documentBytes()));
    var past = limits(ROOMY.listedCells(), CELLS, ROOMY.planBytes(), ROOMY.documentBytes());
    var refused = refused(id, past);
    assertTrue(
        refused.reason().contains("floating.json") && refused.reason().contains("800 floating"),
        refused.reason());
  }

  @Test
  void listsCellsUpToALimitAndCountsEveryOne() throws Exception {
    String id = small();

    var listed =
        PlanInspection.inspect(
                site, id, limits(CELLS, ROOMY.cells(), ROOMY.planBytes(), ROOMY.documentBytes()))
            .cells();
    assertEquals(PlanCells.Status.AVAILABLE, listed.status());
    assertEquals(CELLS, listed.cells().size());
    assertEquals(CELLS, listed.tally().writes());

    var counted =
        PlanInspection.inspect(
                site,
                id,
                limits(CELLS - 1, ROOMY.cells(), ROOMY.planBytes(), ROOMY.documentBytes()))
            .cells();
    assertEquals(PlanCells.Status.LIMIT_EXCEEDED, counted.status());
    assertTrue(counted.cells().isEmpty());
    assertEquals(
        "This plan has 800 cells. Studio lists them one by one only for plans of up to 799.",
        counted.reason());
    assertEquals(listed.tally(), counted.tally());
    assertEquals(CELLS, counted.tally().added());
    assertEquals(java.util.Map.of("minecraft:stone", 800L), counted.tally().blocks());
    assertEquals(
        java.util.List.of(new PlanCells.ElementTally("floor", CELLS, 0, 0)),
        counted.tally().elements());
  }

  /// An island of 320 by 320 has every cell file far under a megabyte, and an `order.json` and a
  /// `floating.json` over one.
  @Test
  void opensAndReviewsAnIslandWhoseOrderIsOverAMegabyte() throws Exception {
    int cells = 102_400;
    String id = BoxPlan.of(320, 1, 320).floating(cells).write(site);
    assertTrue(Files.size(folder(id).resolve("order.json")) > 1_048_576);
    try (var chunks = Files.newDirectoryStream(folder(id).resolve("cells"))) {
      for (var chunk : chunks) assertTrue(Files.size(chunk) < 190_000, chunk.toString());
    }

    var inspected = PlanInspection.inspect(site, id);
    assertEquals(PlanInspection.Status.UNVERIFIED, inspected.status(), inspected.reason());
    assertEquals(cells, inspected.cells().tally().writes());
    assertEquals(PlanCells.Status.LIMIT_EXCEEDED, inspected.cells().status());

    var reviewed = MutationArtifactInspection.plan(site, id);
    assertTrue(reviewed.available(), reviewed.refusal());
    assertEquals(cells, reviewed.metadata().cells());
    assertEquals(cells, reviewed.metadata().writes());
    assertEquals(0, reviewed.metadata().clears());
  }

  @Test
  void opensACellFileOverAMegabyte() throws Exception {
    String id = BoxPlan.of(16, 25, 16).write(site);
    assertTrue(Files.size(folder(id).resolve("cells/c.0.0.json")) > 1_048_576);

    var inspected = PlanInspection.inspect(site, id);
    assertEquals(PlanInspection.Status.UNVERIFIED, inspected.status(), inspected.reason());
    assertEquals(6400, inspected.cells().cells().size());
  }

  @Test
  void saysWhatIsWrongWithAFileReadByEntry() throws Exception {
    for (var broken :
        java.util.List.of(
            java.util.Map.entry("]\n", "JSON is not canonical"),
            java.util.Map.entry(", ]", "JSON"),
            java.util.Map.entry("]]", "JSON"),
            java.util.Map.entry("", "JSON"))) {
      var fresh = Files.createTempDirectory(site, "broken");
      String id = BoxPlan.of(2, 1, 1).write(fresh);
      var file = fresh.resolve(".ae/plans").resolve(id).resolve("cells/c.0.0.json");
      var text = Files.readString(file);
      Files.writeString(file, text.substring(0, text.length() - 1) + broken.getKey());

      var result = PlanInspection.inspect(fresh, id);

      assertEquals(PlanInspection.Status.MALFORMED, result.status(), broken.getKey());
      assertTrue(result.reason().contains(broken.getValue()), result.reason());
      assertNull(result.manifest());
    }
  }

  /// The count alone lets long payloads fill the memory, so the listed cells are bounded by what
  /// they keep too.
  @Test
  void listsNoCellsWhoseBlockDataWouldFillTheMemory() throws Exception {
    String chests = BoxPlan.of(40, 1, 20).payload(1000).write(site);
    String stone = BoxPlan.of(40, 1, 20).write(site);
    // Under the payloads alone, and well over what 800 cells of stone keep.
    var tight = bytes(800_000);

    var roomy = PlanInspection.inspect(site, chests, ROOMY);
    assertEquals(PlanCells.Status.AVAILABLE, roomy.cells().status(), roomy.cells().reason());
    var past = PlanInspection.inspect(site, chests, tight);
    assertEquals(PlanInspection.Status.UNVERIFIED, past.status(), past.reason());
    assertEquals(PlanCells.Status.LIMIT_EXCEEDED, past.cells().status());
    assertEquals(
        "This plan’s 800 cells hold too much block data for Studio to list them one by one.",
        past.cells().reason());
    assertTrue(past.cells().cells().isEmpty());
    assertEquals(800, past.cells().tally().writes());
    var plain = PlanInspection.inspect(site, stone, tight);
    assertEquals(PlanCells.Status.AVAILABLE, plain.cells().status(), plain.cells().reason());
  }

  /// A block without a payload is kept once however many cells hold it. The names a cell lists are
  /// its own.
  @Test
  void countsASharedBlockOnceAndTheNamesOfEveryCell() throws Exception {
    String id = BoxPlan.of(40, 1, 20).write(site);
    // Over what 800 cells keep with one copy of each block and owner, and under four copies each.
    var tight = bytes(60_000);

    var listed = PlanInspection.inspect(site, id, tight);
    assertEquals(PlanCells.Status.AVAILABLE, listed.cells().status(), listed.cells().reason());
    assertFalse(PlanCellFiles.read(folder(id), CELLS, bytes(1_000)).truncated());
    assertEquals(64, ListedSize.cell(java.util.List.of(), java.util.List.of()));
    assertEquals(
        64 + 60 + 61, ListedSize.cell(java.util.List.of("wall"), java.util.List.of("floor")));
  }

  /// A file past a limit is read to its end, so that a plan that is only large is not taken for a
  /// damaged one.
  @Test
  void readsTheRestOfAFileItGivesUpToCompareItsFingerprint() throws Exception {
    // One cell file of far more than the reader takes in at once.
    String id = BoxPlan.of(16, 8, 16).write(site);
    assertTrue(Files.size(folder(id).resolve("cells/c.0.0.json")) > 2 << 16);

    refused(id, limits(ROOMY.listedCells(), 10, ROOMY.planBytes(), ROOMY.documentBytes()));
  }

  @Test
  void theThreeDViewStopsAtTheMemoryOfTheBlocksItKeeps() throws Exception {
    String distinct = BoxPlan.of(40, 1, 20).properties(20).write(site);
    String chests = BoxPlan.of(40, 1, 20).payload(1000).write(site);
    var tight = bytes(100_000);

    var whole = PlanCellFiles.read(folder(distinct), CELLS, ROOMY);
    assertEquals(CELLS, whole.cells().size());
    assertFalse(whole.truncated());
    var cut = PlanCellFiles.read(folder(distinct), CELLS, tight);
    assertEquals(PlanCellFiles.Status.AVAILABLE, cut.status(), cut.reason());
    assertTrue(cut.truncated());
    assertTrue(cut.cells().size() > 0 && cut.cells().size() < 100, "" + cut.cells().size());
    // A payload is not drawn, so it takes none of this.
    var drawn = PlanCellFiles.read(folder(chests), CELLS, tight);
    assertEquals(CELLS, drawn.cells().size());
    assertFalse(drawn.truncated());
  }

  @Test
  void stopsAFileThatGrowsPastTheMostBytesWhileItIsRead() throws Exception {
    var input =
        new ByteArrayInputStream(("[" + "1,".repeat(99) + "1]").getBytes(StandardCharsets.UTF_8));
    var stream = new PlanJsonStream(input, null, "cells", 100, 100);

    var refused =
        assertThrows(ArtifactJson.LimitException.class, () -> stream.array(stream::value));
    assertEquals(
        PlanLimits.TOO_LARGE + "cells grew while Studio was reading it.", refused.getMessage());
  }

  @Test
  void countsWhatAnElementReplacesApartFromWhatItRemoves() {
    var stone = new PlanCells.Content("minecraft:stone", java.util.Map.of(), null);
    var dirt = new PlanCells.Content("minecraft:dirt", java.util.Map.of(), null);
    var tally = new PlanTally();
    tally.add(PlanCells.Kind.WRITE, "floor", stone, dirt);
    tally.add(PlanCells.Kind.WRITE, "floor", stone, dirt);
    tally.add(PlanCells.Kind.CLEAR, "floor", stone, null);

    var counted = tally.result();

    assertEquals(2, counted.replaced());
    assertEquals(1, counted.removed());
    assertEquals(
        java.util.List.of(new PlanCells.ElementTally("floor", 0, 2, 1)), counted.elements());
  }

  /// A lost quote or bracket runs one entry to the end of its file, past the most bytes of one.
  @Test
  void callsADamagedFileDamagedEvenPastTheMostBytesOfAnEntry() throws Exception {
    var tight = limits(ROOMY.listedCells(), ROOMY.cells(), ROOMY.planBytes(), 4096);
    int height = 0;
    for (var damage : new String[][] {{"cells/c.0.0.json", "\"at\""}, {"order.json", "]]"}}) {
      // A plan of another height each time, since the same plan has the same ID.
      String id = BoxPlan.of(16, ++height, 16).write(site);
      var file = folder(id).resolve(damage[0]);
      assertTrue(Files.size(file) > 4096);
      Files.writeString(
          file,
          Files.readString(file)
              .replaceFirst(java.util.regex.Pattern.quote(damage[1]), damage[1].substring(1)));

      var result = PlanInspection.inspect(site, id, tight);

      assertEquals(PlanInspection.Status.MALFORMED, result.status(), result.reason());
      assertEquals("Plan file fingerprint mismatch: " + damage[0], result.reason());
      assertFalse(result.tooLarge());
    }
  }

  @Test
  void saysWhatTheCommandLineCanDoWithAPlanTooLargeToRead() throws Exception {
    // 800 cells, where Studio reads 700 and one apply takes as many.
    var fewer = limits(ROOMY.listedCells(), 700, ROOMY.planBytes(), ROOMY.documentBytes());
    var box = BoxPlan.of(40, 1, 20);
    assertEquals(
        PlanInspection.CommandLine.NEEDS_STAGES, refused(box.write(site), fewer).commandLine());
    assertEquals(
        PlanInspection.CommandLine.APPLIES,
        refused(BoxPlan.of(40, 1, 20).staged().write(site), fewer).commandLine());
    assertEquals(
        PlanInspection.CommandLine.BLOCKED,
        refused(BoxPlan.of(40, 1, 20).blocking().write(site), fewer).commandLine());
    // Cells already in place are not written, so an apply takes them in any number.
    assertEquals(
        PlanInspection.CommandLine.APPLIES,
        refused(BoxPlan.of(40, 1, 20).inPlace().write(site), fewer).commandLine());
    // A plan that blocks is not applied, staged or not.
    assertEquals(
        PlanInspection.CommandLine.BLOCKED,
        refused(BoxPlan.of(40, 1, 20).staged().blocking().write(site), fewer).commandLine());
    // An order that can't be read leaves nothing to say.
    String unordered = BoxPlan.of(40, 3, 20).write(site);
    Files.writeString(folder(unordered).resolve("order.json"), "{\"units\":");
    assertEquals(PlanInspection.CommandLine.NOTHING, refused(unordered, fewer).commandLine());
    String heavy = BoxPlan.of(40, 2, 10).write(site);
    // As many cells as one apply takes, and no more.
    var bytes =
        limits(ROOMY.listedCells(), 800, BoxPlan.bytes(site, heavy) - 1, ROOMY.documentBytes());
    assertEquals(PlanInspection.CommandLine.APPLIES, refused(heavy, bytes).commandLine());
  }

  /// The bytes are those of the request's units as the engine writes them.
  @Test
  void namesTheCommandLineByTheBytesOfTheRequestToo() throws Exception {
    var air = "{\"block\":\"minecraft:air\",\"properties\":{}}";
    var stone = "{\"block\":\"minecraft:stone\",\"properties\":{}}";
    // A clear sends air to be written, and a write sends what its cell names.
    String[][] plans = {
      {BoxPlan.of(40, 2, 10).unitSize(3).write(site), units(40, 2, 10, 3, air, stone)},
      {BoxPlan.of(40, 1, 20).cleared().write(site), units(40, 1, 20, 4096, stone, air)}
    };
    for (var plan : plans) {
      String id = plan[0];
      long sent = plan[1].length();
      long refusedAt = BoxPlan.bytes(site, id) - 1;
      // The least body that keeps a 64th free beside these units.
      long roomy = sent;
      while (roomy - roomy / 64 < sent) roomy++;

      assertEquals(PlanInspection.CommandLine.APPLIES, said(id, roomy, refusedAt));
      assertEquals(PlanInspection.CommandLine.NOTHING, said(id, roomy - 1, refusedAt));
      assertEquals(PlanInspection.CommandLine.NOTHING, said(id, sent, refusedAt));
      assertEquals(PlanInspection.CommandLine.NEEDS_STAGES, said(id, sent - 1, refusedAt));
    }
  }

  private PlanInspection.CommandLine said(String id, long requestBytes, long planBytes) {
    return refused(id, request(requestBytes, planBytes)).commandLine();
  }

  /// The `units` of the request for a box, its cells in y, then z, then x order.
  private static String units(
      int width, int height, int depth, int unit, String expect, String write) {
    var text = new StringBuilder("[[");
    for (int i = 0; i < width * height * depth; i++) {
      if (i > 0) text.append(i % unit == 0 ? "],[" : ",");
      text.append("{\"at\":[").append(i % width).append(',').append(64 + i / width / depth);
      text.append(',').append(i / width % depth).append("],\"expect\":").append(expect);
      text.append(",\"write\":").append(write).append('}');
    }
    return text.append("]]").toString();
  }

  /// Bytes that no longer match their fingerprint are the better account of what is wrong in them.
  @Test
  void comparesTheFingerprintBeforeSayingWhatTheCellsHoldWrong() throws Exception {
    String id = BoxPlan.of(2, 1, 1).write(site);
    var file = folder(id).resolve("cells/c.0.0.json");
    Files.writeString(file, Files.readString(file).replace("core:base", "core:other"));

    var result = PlanInspection.inspect(site, id);

    assertEquals("Plan file fingerprint mismatch: cells/c.0.0.json", result.reason());
  }

  @Test
  void theThreeDViewAddsTheBytesOfTheCellFilesAndBoundsTheirNumber() throws Exception {
    String id = small();
    long bytes = 0;
    try (var chunks = Files.newDirectoryStream(folder(id).resolve("cells"))) {
      for (var chunk : chunks) bytes += Files.size(chunk);
    }
    int listed = ROOMY.listedCells();

    var read =
        PlanCellFiles.read(folder(id), CELLS, limits(listed, CELLS, bytes, ROOMY.documentBytes()));
    assertEquals(PlanCellFiles.Status.AVAILABLE, read.status(), read.reason());
    assertEquals(CELLS, read.cells().size());
    assertFalse(read.truncated());
    var past =
        PlanCellFiles.read(
            folder(id), CELLS, limits(listed, CELLS, bytes - 1, ROOMY.documentBytes()));
    assertEquals(PlanCellFiles.Status.UNAVAILABLE, past.status());
    assertTrue(past.reason().contains("cells/c.2.1.json ("), past.reason());
    assertTrue(past.reason().contains(PlanLimits.TOO_LARGE), past.reason());

    assertEquals(
        PlanCellFiles.Status.AVAILABLE, PlanCellFiles.read(folder(id), CELLS, files(6)).status());
    assertEquals(
        "This plan has more cell files than the 3D preview can load.",
        PlanCellFiles.read(folder(id), CELLS, files(5)).reason());
  }

  @Test
  void theThreeDViewDrawsACellFileOverAMegabyteAndSaysWhatIsWrongInABrokenOne() throws Exception {
    String id = BoxPlan.of(16, 25, 16).write(site);
    var file = folder(id).resolve("cells/c.0.0.json");

    var read = PlanCellFiles.read(folder(id));
    assertEquals(PlanCellFiles.Status.AVAILABLE, read.status(), read.reason());
    assertEquals(6400, read.cells().size());

    Files.writeString(file, "\n", java.nio.file.StandardOpenOption.APPEND);
    var broken = PlanCellFiles.read(folder(id));
    assertEquals(PlanCellFiles.Status.UNAVAILABLE, broken.status());
    assertTrue(broken.reason().contains("JSON is not canonical"), broken.reason());
  }

  @Test
  void stopsReadingWhenItsThreadIsInterrupted() throws Exception {
    var stream =
        new PlanJsonStream(
            new ByteArrayInputStream("[1]".getBytes(StandardCharsets.UTF_8)),
            MessageDigest.getInstance("SHA-256"),
            "cells",
            100,
            100);
    Thread.currentThread().interrupt();
    try {
      assertThrows(InterruptedIOException.class, () -> stream.expect("["));
      String id = small();
      var result = PlanInspection.inspect(site, id);
      assertEquals(PlanInspection.Status.UNREADABLE, result.status(), result.reason());
      assertEquals(PlanCellFiles.Status.UNREADABLE, PlanCellFiles.read(folder(id)).status());
    } finally {
      assertTrue(Thread.interrupted());
    }
  }

  @Test
  void keepsPositionsOutsideThePackedRange() {
    var positions = new PlanPositions();
    positions.add(1L << 25, 0, 0);
    positions.add(-(1L << 25), -2048, -(1L << 25));
    positions.add(0, 2048, 0);
    positions.add(0, 0, 0);
    assertFalse(positions.seal());

    assertTrue(positions.take(1L << 25, 0, 0));
    assertFalse(positions.take(1L << 25, 0, 0));
    assertFalse(positions.take(-(1L << 25) - 1, -2048, 0));
    assertTrue(positions.take(-(1L << 25), -2048, -(1L << 25)));
    assertTrue(positions.take(0, 2048, 0));
    assertFalse(positions.allTaken());
    assertTrue(positions.take(0, 0, 0));
    assertTrue(positions.allTaken());

    // A cell left out of an order is missed wherever it lies.
    var left = new PlanPositions();
    left.add(0, 0, 0);
    left.add(1L << 40, 0, 0);
    assertFalse(left.seal());
    assertTrue(left.take(0, 0, 0));
    assertFalse(left.allTaken());
    assertTrue(left.take(1L << 40, 0, 0));
    assertTrue(left.allTaken());

    var repeated = new PlanPositions();
    repeated.add(1L << 40, 0, 0);
    repeated.add(1L << 40, 0, 0);
    assertTrue(repeated.seal());
  }

  private static PlanLimits limits(int listed, int cells, long plan, int document) {
    return new PlanLimits(
        listed, ROOMY.listedBytes(), cells, plan, document, ROOMY.files(), ROOMY.requestBytes());
  }

  private static PlanLimits bytes(long listedBytes) {
    return new PlanLimits(
        ROOMY.listedCells(),
        listedBytes,
        ROOMY.cells(),
        ROOMY.planBytes(),
        ROOMY.documentBytes(),
        ROOMY.files(),
        ROOMY.requestBytes());
  }

  private static PlanLimits files(int files) {
    return new PlanLimits(
        ROOMY.listedCells(),
        ROOMY.listedBytes(),
        ROOMY.cells(),
        ROOMY.planBytes(),
        ROOMY.documentBytes(),
        files,
        ROOMY.requestBytes());
  }

  private static PlanLimits request(long requestBytes, long planBytes) {
    return new PlanLimits(
        ROOMY.listedCells(),
        ROOMY.listedBytes(),
        ROOMY.cells(),
        planBytes,
        ROOMY.documentBytes(),
        ROOMY.files(),
        requestBytes);
  }

  private Path folder(String id) {
    return site.resolve(".ae/plans").resolve(id);
  }

  private void assertRead(String id, PlanLimits limits) {
    var result = PlanInspection.inspect(site, id, limits);
    assertEquals(PlanInspection.Status.UNVERIFIED, result.status(), result.reason());
  }

  private PlanInspection.Result refused(String id, PlanLimits limits) {
    var result = PlanInspection.inspect(site, id, limits);
    assertEquals(PlanInspection.Status.REFUSED, result.status(), result.reason());
    assertTrue(result.tooLarge(), result.reason());
    assertNull(result.manifest());
    assertNull(result.cells().tally());
    return result;
  }
}
