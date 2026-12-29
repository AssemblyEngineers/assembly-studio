package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeMap;
import org.assemblyengine.studio.artifacts.RecordFixtures;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.RollbackComparison.Receipt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MutationEvidenceTest {
  @TempDir Path temp;
  private static final String ORIGINAL = "r-000000000001", NEW = "r-000000000002";

  private void copy(Path source, Path target) throws Exception {
    try (var walk = Files.walk(source)) {
      for (Path path : walk.toList()) {
        Path destination = target.resolve(source.relativize(path).toString());
        if (Files.isDirectory(path)) Files.createDirectories(destination);
        else Files.copy(path, destination, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
      }
    }
  }

  private MutationReview review(Path site) throws Exception {
    Path exe = temp.toRealPath().resolve("ae"), config = temp.toRealPath().resolve("servers.json");
    Files.writeString(exe, "fake");
    assertTrue(exe.toFile().setExecutable(true));
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"secret\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    return MutationReview.capture(
        MutationReview.Mode.ROLLBACK, exe, site, config, "sandbox", ORIGINAL);
  }

  private Path baseline() throws Exception {
    Path site = temp.toRealPath().resolve("site");
    copy(Path.of("src/test/resources/ownership-index/unknown-file"), site);
    Files.delete(site.resolve("index/notes.txt"));
    return site;
  }

  private MutationOutcome.Result outcome(long cells) {
    return reported(rollbackEvents(cells), MutationReview.Mode.ROLLBACK, ORIGINAL);
  }

  private static String rollbackEvents(long cells) {
    return "{\"event\":\"started\",\"command\":\"rollback\",\"server\":\"sandbox\",\"receipt_id\":\""
        + ORIGINAL
        + "\"}\n"
        + "{\"event\":\"finished\",\"receipt_id\":\""
        + NEW
        + "\",\"rolls_back\":\""
        + ORIGINAL
        + "\",\"path\":\"receipts/"
        + NEW
        + "\",\"cells\":"
        + cells
        + "}\n";
  }

  private MutationOutcome.Result reported(String text, MutationReview.Mode mode, String input) {
    var events = MutationEvents.parse(text, OptionalInt.of(0), mode, input, "sandbox", true);
    assertEquals(MutationEvents.Status.COMPLETE_SUCCESS, events.status());
    return new MutationOutcome.Result(
        MutationOutcome.Status.REPORTED_SUCCESS,
        MutationOutcome.Completeness.COMPLETE,
        "reported",
        events);
  }

  private MutationReview stagedReview(Path site, MutationReview.Mode mode, String id)
      throws Exception {
    Path exe = temp.toRealPath().resolve("ae"), config = temp.toRealPath().resolve("servers.json");
    Files.writeString(exe, "fake");
    assertTrue(exe.toFile().setExecutable(true));
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"secret\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    return MutationReview.capture(mode, exe, site, config, "sandbox", id);
  }

  private void stagedFiles(Path site, String receipt, String index) throws Exception {
    Path fixtures = Path.of("src/test/resources/mutation-evidence");
    copy(fixtures.resolve("receipt/" + receipt + "/receipts"), site.resolve("receipts"));
    copy(fixtures.resolve("index/" + index + "/index"), site.resolve("index"));
  }

  private static final String PLAN = "p-fe382d16b3d2088e";
  private static final String APPLY_EVENTS =
      "{\"event\":\"started\",\"command\":\"apply\",\"server\":\"sandbox\",\"plan_id\":\""
          + PLAN
          + "\"}\n"
          + "{\"event\":\"stage_finished\",\"stage\":0,\"receipt_id\":\"r-000000000001\",\"path\":\"receipts/r-000000000001\",\"plan_id\":\""
          + PLAN
          + "\",\"cells\":2}\n"
          + "{\"event\":\"stage_finished\",\"stage\":1,\"receipt_id\":\"r-000000000002\",\"path\":\"receipts/r-000000000002\",\"plan_id\":\""
          + PLAN
          + "\",\"cells\":1}\n"
          + "{\"event\":\"finished\",\"plan_id\":\""
          + PLAN
          + "\",\"cells\":3}\n";
  private static final String ROLLBACK_EVENTS =
      "{\"event\":\"started\",\"command\":\"rollback\",\"server\":\"sandbox\",\"receipt_id\":\"r-000000000001\"}\n"
          + "{\"event\":\"stage_finished\",\"stage\":1,\"receipt_id\":\"r-000000000003\",\"path\":\"receipts/r-000000000003\",\"rolls_back\":\"r-000000000002\",\"cells\":1}\n"
          + "{\"event\":\"stage_finished\",\"stage\":0,\"receipt_id\":\"r-000000000004\",\"path\":\"receipts/r-000000000004\",\"rolls_back\":\"r-000000000001\",\"cells\":2}\n"
          + "{\"event\":\"finished\",\"rolls_back\":\"r-000000000001\",\"cells\":3}\n";

  @Test
  void pinnedStagedApplyAndStageMismatch() throws Exception {
    Path site = temp.toRealPath().resolve("site");
    copy(
        Path.of("src/test/resources/mutation-evidence/plan-directory/staged-door-and-floor/.ae"),
        site.resolve(".ae"));
    var review = stagedReview(site, MutationReview.Mode.APPLY, PLAN);
    stagedFiles(site, "applied-staged", "merged-staged");
    // Records of large changes put far more than this in a site. A review marker is never opened as
    // part of a record, so this one only counts toward the bytes that are checked.
    RecordFixtures.sparse(site.resolve("receipts/r-000000000001/review.json"), 129L << 20);
    var result =
        MutationEvidence.inspect(review, reported(APPLY_EVENTS, MutationReview.Mode.APPLY, PLAN));
    assertEquals(MutationEvidence.Status.CONSISTENT, result.status(), result.reason());
    assertEquals(2, result.events().size());
    String missingFirst =
        APPLY_EVENTS
            .lines()
            .filter(line -> !line.contains("\"stage\":0"))
            .collect(java.util.stream.Collectors.joining("\n", "", "\n"))
            .replace("\"cells\":3}", "\"cells\":1}");
    assertEquals(
        MutationEvidence.Status.MISMATCH,
        MutationEvidence.inspect(review, reported(missingFirst, MutationReview.Mode.APPLY, PLAN))
            .status());
    String wrongStage =
        APPLY_EVENTS.replace("\"stage\":0", "\"stage\":2").replace("\"stage\":1", "\"stage\":3");
    assertEquals(
        MutationEvidence.Status.MISMATCH,
        MutationEvidence.inspect(review, reported(wrongStage, MutationReview.Mode.APPLY, PLAN))
            .status());
  }

  @Test
  void pinnedStagedRollbackAndOriginalMismatch() throws Exception {
    Path site = temp.toRealPath().resolve("site");
    stagedFiles(site, "applied-staged", "merged-staged");
    var review = stagedReview(site, MutationReview.Mode.ROLLBACK_STAGED, ORIGINAL);
    try (var walk = Files.walk(site)) {
      for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
    }
    stagedFiles(site, "staged-rolled-back", "unmerged-staged-all");
    var result =
        MutationEvidence.inspect(
            review, reported(ROLLBACK_EVENTS, MutationReview.Mode.ROLLBACK_STAGED, ORIGINAL));
    assertEquals(MutationEvidence.Status.CONSISTENT, result.status(), result.reason());
    assertEquals(
        List.of(
            transaction(site, "r-000000000003", "r-000000000002"),
            transaction(site, "r-000000000004", ORIGINAL)),
        result.reversals());
    String wrong =
        ROLLBACK_EVENTS.replace(
            "\"rolls_back\":\"r-000000000002\"", "\"rolls_back\":\"r-000000000009\"");
    var mismatch =
        MutationEvidence.inspect(
            review, reported(wrong, MutationReview.Mode.ROLLBACK_STAGED, ORIGINAL));
    assertEquals(MutationEvidence.Status.MISMATCH, mismatch.status());
    assertTrue(mismatch.reversals().isEmpty());
  }

  private static Receipt transaction(Path site, String id, String original) throws Exception {
    Path request = site.resolve(Path.of("receipts", id, "request.json"));
    return new Receipt(id, original, Optional.of(fingerprint(request)));
  }

  private static String fingerprint(Path file) throws Exception {
    return "sha256:"
        + HexFormat.of()
            .formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
  }

  @Test
  void pinnedIndividualApplyAndMissingPreexistingAndMalformedEvidence() throws Exception {
    Path site = temp.toRealPath().resolve("site");
    copy(Path.of("src/test/resources/contracts/plan-directory/one-box/.ae"), site.resolve(".ae"));
    String plan = "p-49bcd844612d72ac";
    var review = stagedReview(site, MutationReview.Mode.APPLY, plan);
    copy(
        Path.of("src/test/resources/ownership-index/unknown-file/receipts"),
        site.resolve("receipts"));
    copy(Path.of("src/test/resources/ownership-index/unknown-file/index"), site.resolve("index"));
    Files.delete(site.resolve("index/notes.txt"));
    String start =
        "{\"event\":\"started\",\"command\":\"apply\",\"server\":\"sandbox\",\"plan_id\":\""
            + plan
            + "\"}\n";
    String finish =
        "{\"event\":\"finished\",\"plan_id\":\""
            + plan
            + "\",\"receipt_id\":\""
            + ORIGINAL
            + "\",\"path\":\"receipts/"
            + ORIGINAL
            + "\",\"cells\":256}\n";
    var result =
        MutationEvidence.inspect(review, reported(start + finish, MutationReview.Mode.APPLY, plan));
    assertEquals(MutationEvidence.Status.CONSISTENT, result.status(), result.reason());
    String missing = finish.replace(ORIGINAL, "r-000000000009");
    assertEquals(
        MutationEvidence.Status.MISMATCH,
        MutationEvidence.inspect(review, reported(start + missing, MutationReview.Mode.APPLY, plan))
            .status());
    var preexisting = stagedReview(site, MutationReview.Mode.APPLY, plan);
    assertEquals(
        MutationEvidence.Status.MISMATCH,
        MutationEvidence.inspect(
                preexisting, reported(start + finish, MutationReview.Mode.APPLY, plan))
            .status());
    Path receipt = site.resolve("receipts").resolve(ORIGINAL).resolve("receipt.json");
    String originalBytes = Files.readString(receipt);
    Files.writeString(
        receipt, originalBytes.replace("\"server\":\"sandbox\"", "\"server\":\"other\""));
    var serverMismatch =
        MutationEvidence.inspect(review, reported(start + finish, MutationReview.Mode.APPLY, plan));
    assertEquals(
        org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Status.RECORDED,
        serverMismatch.store().status());
    assertEquals(MutationEvidence.Status.MISMATCH, serverMismatch.status());
    Files.writeString(receipt, originalBytes);
    Files.writeString(site.resolve("index/manifest.json"), "{}");
    assertEquals(
        MutationEvidence.Status.UNKNOWN,
        MutationEvidence.inspect(review, reported(start + finish, MutationReview.Mode.APPLY, plan))
            .status());
  }

  @Test
  void pinnedRollbackCorrelatesAndReportsSummaryChanges() throws Exception {
    Path site = baseline();
    var review = review(site);
    try (var walk = Files.walk(site)) {
      for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
    }
    copy(Path.of("src/test/resources/ownership-index/unmerged"), site);
    var result = MutationEvidence.inspect(review, outcome(256));
    assertEquals(MutationEvidence.Status.CONSISTENT, result.status(), result.reason());
    assertEquals(java.util.List.of(NEW), result.newReceipts());
    assertEquals(java.util.List.of(ORIGINAL), result.changedReceipts());
    assertEquals(List.of(transaction(site, NEW, ORIGINAL)), result.reversals());
    assertEquals(
        MutationEvidence.Status.MISMATCH, MutationEvidence.inspect(review, outcome(255)).status());
    var complete = outcome(256);
    var interrupted =
        new MutationOutcome.Result(
            MutationOutcome.Status.INTERRUPTED,
            MutationOutcome.Completeness.PARTIAL,
            "interrupted",
            complete.reportedEvents());
    assertEquals(
        MutationEvidence.Status.UNKNOWN, MutationEvidence.inspect(review, interrupted).status());
    assertNotNull(result.observedAt());
  }

  @Test
  void individualRollbackMatchesLeftPositionsAndCausesAlongsideRequestCount() throws Exception {
    Path site = baseline();
    var review = review(site);
    Files.delete(site.resolve("index/minecraft/overworld/r.0.0/c.0.0.own"));
    copy(Path.of("src/test/resources/ownership-index/unmerged"), site);
    List<Map<String, Object>> left =
        List.of(new TreeMap<>(Map.of("at", List.of(0L, 0L, 0L), "cause", "support")));
    leaveLastRollbackUnit(site.resolve("receipts").resolve(NEW), left);

    String matching =
        rollbackEvents(255)
            .replace("\"cells\":255}", "\"cells\":255,\"left\":" + Json.encode(left) + "}");
    var mode = MutationReview.Mode.ROLLBACK;
    var result = MutationEvidence.inspect(review, reported(matching, mode, ORIGINAL));
    assertEquals(MutationEvidence.Status.CONSISTENT, result.status(), result.reason());
    for (String different :
        List.of(
            rollbackEvents(255),
            matching.replace("[0,0,0]", "[1,0,0]"),
            matching.replace("\"support\"", "\"changed\""))) {
      assertEquals(
          new MutationEvidence.Match(
              NEW, MutationEvidence.Status.MISMATCH, "Left cells differ from the event"),
          MutationEvidence.inspect(review, reported(different, mode, ORIGINAL))
              .events()
              .getFirst());
    }
    assertEquals(
        MutationEvidence.Status.MISMATCH,
        MutationEvidence.inspect(
                review,
                reported(matching.replace("\"cells\":255", "\"cells\":256"), mode, ORIGINAL))
            .status());
  }

  private static void leaveLastRollbackUnit(Path directory, List<Map<String, Object>> left)
      throws Exception {
    Path requestFile = directory.resolve("request.json");
    var request = Json.object(Json.read(requestFile));
    var units = Json.array(request.get("units"));
    units.removeLast();
    String requestText = Json.encode(request);
    Files.writeString(requestFile, requestText);
    String fingerprint =
        "sha256:"
            + HexFormat.of()
                .formatHex(
                    MessageDigest.getInstance("SHA-256")
                        .digest(requestText.getBytes(StandardCharsets.UTF_8)));

    Path receiptFile = directory.resolve("receipt.json");
    var receipt = new TreeMap<>(Json.object(Json.read(receiptFile)));
    var transaction = Json.object(receipt.get("result"));
    // The fixture has one cell per unit, so the omitted unit also reduces each count by one.
    transaction.put("cells", units.size());
    transaction.put("written", units.size());
    transaction.put("request", fingerprint);
    receipt.put("request", fingerprint);
    receipt.put("left", left);
    Files.writeString(receiptFile, Json.encode(receipt));
  }

  @Test
  void stagedAllLeftReceiptMatchesZeroRequestedCells() throws Exception {
    checkStagedAllLeft(false);
  }

  @Test
  void stagedRollbackWithRunningWaterReferenceMatchesOutcome() throws Exception {
    checkStagedAllLeft(true);
  }

  private void checkStagedAllLeft(boolean runningWater) throws Exception {
    Path site = temp.toRealPath().resolve("site");
    var mode = MutationReview.Mode.ROLLBACK_STAGED;
    stagedFiles(site, "applied-staged", "merged-staged");
    var review = stagedReview(site, mode, ORIGINAL);
    Files.delete(site.resolve("index/minecraft/overworld/r.0.0/c.0.0.own"));
    stagedFiles(site, "staged-rolled-back", "unmerged-staged-all");
    if (runningWater) nameOriginalTransaction(site);
    String left = "[{\"at\":[3,0,1],\"cause\":\"unit\"},{\"at\":[3,1,1],\"cause\":\"changed\"}]";
    leaveEntireStage(site.resolve("receipts/r-000000000004"), left);

    String matching =
        Files.readString(
                Path.of(
                    "src/test/resources/cli/mutation/rollback-live-rolled-back-stages-json.jsonl"))
            .replace("\"server\":\"live\"", "\"server\":\"sandbox\"");
    var result = MutationEvidence.inspect(review, reported(matching, mode, ORIGINAL));
    assertEquals(MutationEvidence.Status.CONSISTENT, result.status(), result.reason());
    assertEquals(2, result.events().size());

    String missingLeft = matching.replace(",\"left\":" + left, "");
    var different = MutationEvidence.inspect(review, reported(missingLeft, mode, ORIGINAL));
    assertEquals(MutationEvidence.Status.MISMATCH, different.status());
    assertEquals(MutationEvidence.Status.CONSISTENT, different.events().getFirst().status());
    assertEquals("Left cells differ from the event", different.events().getLast().reason());

    String nonzero =
        matching
            .replace("\"cells\":0", "\"cells\":2")
            .replace("\"cells\":1,\"event\":\"finished\"", "\"cells\":3,\"event\":\"finished\"");
    assertEquals(
        MutationEvidence.Status.MISMATCH,
        MutationEvidence.inspect(review, reported(nonzero, mode, ORIGINAL)).status());
  }

  private static void nameOriginalTransaction(Path site) throws Exception {
    Path original = site.resolve("receipts/r-000000000002/receipt.json");
    var applied = new TreeMap<>(Json.object(Json.read(original)));
    applied.put("running_water", List.of(0L));
    Files.writeString(original, Json.encode(applied));
    var transaction = Json.object(applied.get("result"));
    Path directory = site.resolve("receipts/r-000000000003");
    Path requestFile = directory.resolve("request.json");
    var request = Json.object(Json.read(requestFile));
    var unit = Json.array(Json.array(request.get("units")).getFirst());
    var cell = new TreeMap<>(Json.object(unit.getFirst()));
    cell.put("running_water_of", transaction.get("id"));
    unit.set(0, cell);
    Files.writeString(requestFile, Json.encode(request));
    Path receipt = directory.resolve("receipt.json");
    Files.writeString(
        receipt,
        Files.readString(receipt)
            .replace(
                (String) Json.object(Json.read(receipt)).get("request"), fingerprint(requestFile)));
  }

  private static void leaveEntireStage(Path directory, String left) throws Exception {
    Path file = directory.resolve("receipt.json");
    var receipt = new TreeMap<>(Json.object(Json.read(file)));
    receipt.remove("request");
    receipt.remove("result");
    receipt.put("dimension", "minecraft:overworld");
    receipt.put("left", Json.parse(left));
    Files.delete(directory.resolve("request.json"));
    Files.writeString(file, Json.encode(receipt));
  }

  @Test
  void aRewrittenOriginalRequestCannotBindEvenWhenTheStoreAndReportAgree() throws Exception {
    Path site = baseline();
    var review = review(site);
    try (var walk = Files.walk(site.resolve("index"))) {
      for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
    }
    copy(Path.of("src/test/resources/ownership-index/unmerged"), site);
    Path original = site.resolve("receipts").resolve(ORIGINAL);
    Path request = original.resolve("request.json");
    String before = fingerprint(request);
    var rewritten = Json.object(Json.read(request));
    rewritten.compute("not_after_tick", (field, tick) -> (Long) tick + 1);
    Files.writeString(request, Json.encode(rewritten));
    Path receipt = original.resolve("receipt.json");
    Files.writeString(receipt, Files.readString(receipt).replace(before, fingerprint(request)));

    var result = MutationEvidence.inspect(review, outcome(256));
    assertEquals(MutationEvidence.Status.CONSISTENT, result.status(), result.reason());
    assertTrue(result.reversals().isEmpty());
  }

  @Test
  void pendingAndConcurrentChangesRemainUnknown() throws Exception {
    Path site = baseline();
    var review = review(site);
    var changed =
        MutationEvidence.inspect(
            review,
            outcome(256),
            () -> {
              try {
                Files.writeString(site.resolve("receipts/extra"), "change");
              } catch (Exception e) {
                throw new AssertionError(e);
              }
            });
    assertEquals(MutationEvidence.Status.UNKNOWN, changed.status());
    assertEquals("Saved files changed while being read", changed.reason());
    assertTrue(changed.reversals().isEmpty());
    Files.delete(site.resolve("receipts/extra"));
    Files.createDirectories(site.resolve(".ae/index"));
    Files.writeString(site.resolve(".ae/index/pending.json"), "{}");
    assertEquals(
        MutationEvidence.Status.UNKNOWN, MutationEvidence.inspect(review, outcome(256)).status());
  }

  @Test
  void symlinkIsNotReadAndNoTerminalCannotPromote() throws Exception {
    Path site = baseline();
    var review = review(site);
    var partial =
        new MutationOutcome.Result(
            MutationOutcome.Status.INTERRUPTED,
            MutationOutcome.Completeness.PARTIAL,
            "interrupted",
            null);
    assertEquals(
        MutationEvidence.Status.UNKNOWN, MutationEvidence.inspect(review, partial).status());
    Files.createSymbolicLink(site.resolve("receipts/link"), temp);
    assertEquals(
        MutationEvidence.Status.UNKNOWN, MutationEvidence.inspect(review, partial).status());
  }

  @Test
  void changedReceiptBytesAreReportedEvenWhenTheStoreIsMalformed() throws Exception {
    Path site = temp.toRealPath().resolve("site");
    stagedFiles(site, "applied-staged", "merged-staged");
    var review = stagedReview(site, MutationReview.Mode.ROLLBACK_STAGED, ORIGINAL);
    Path request = site.resolve("receipts/r-000000000001/request.json");
    Files.writeString(request, Files.readString(request) + " ");
    var partial =
        new MutationOutcome.Result(
            MutationOutcome.Status.INTERRUPTED,
            MutationOutcome.Completeness.PARTIAL,
            "interrupted",
            null);
    var result = MutationEvidence.inspect(review, partial);
    assertEquals(MutationEvidence.Status.UNKNOWN, result.status());
    assertEquals(java.util.List.of(ORIGINAL), result.changedReceipts());
    assertTrue(result.newReceipts().isEmpty());
  }

  @Test
  void pinnedIndexOnlyRollbackCountAndDimension() throws Exception {
    Path site = temp.toRealPath().resolve("site");
    Path fixtures = Path.of("src/test/resources/mutation-evidence");
    copy(
        Path.of("src/test/resources/contracts/receipt-store/applied-index-only/receipts"),
        site.resolve("receipts"));
    copy(fixtures.resolve("index/merged-index-only/index"), site.resolve("index"));
    String original = "r-000000000003", rollback = "r-000000000004";
    var review = stagedReview(site, MutationReview.Mode.ROLLBACK, original);
    try (var walk = Files.walk(site)) {
      for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
    }
    stagedFiles(site, "rolled-back-index-only", "unmerged-index-only");
    String text =
        "{\"event\":\"started\",\"command\":\"rollback\",\"server\":\"sandbox\",\"receipt_id\":\""
            + original
            + "\"}\n"
            + "{\"event\":\"finished\",\"receipt_id\":\""
            + rollback
            + "\",\"rolls_back\":\""
            + original
            + "\",\"path\":\"receipts/"
            + rollback
            + "\",\"cells\":0}\n";
    var outcome = reported(text, MutationReview.Mode.ROLLBACK, original);
    var result = MutationEvidence.inspect(review, outcome);
    assertEquals(MutationEvidence.Status.CONSISTENT, result.status(), result.reason());
    assertEquals(List.of(new Receipt(rollback, original, Optional.empty())), result.reversals());
    assertEquals(
        MutationEvidence.Status.MISMATCH,
        MutationEvidence.inspect(
                review,
                reported(
                    text.replace("\"cells\":0", "\"cells\":1"),
                    MutationReview.Mode.ROLLBACK,
                    original))
            .status());
    for (String id : java.util.List.of(original, rollback)) {
      Path file = site.resolve("receipts").resolve(id).resolve("receipt.json");
      Files.writeString(
          file, Files.readString(file).replace("minecraft:overworld", "minecraft:the_nether"));
    }
    var changed = MutationEvidence.inspect(review, outcome);
    assertEquals(
        org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Status.RECORDED,
        changed.store().status());
    assertEquals(MutationEvidence.Status.MISMATCH, changed.status());
  }

  @Test
  void validReceiptPlanMustMatchReview() throws Exception {
    Path site = temp.toRealPath().resolve("site");
    copy(Path.of("src/test/resources/contracts/plan-directory/one-box/.ae"), site.resolve(".ae"));
    String plan = "p-49bcd844612d72ac";
    var review = stagedReview(site, MutationReview.Mode.APPLY, plan);
    stagedFiles(site, "applied-staged", "merged-staged");
    String text =
        "{\"event\":\"started\",\"command\":\"apply\",\"server\":\"sandbox\",\"plan_id\":\""
            + plan
            + "\"}\n"
            + "{\"event\":\"finished\",\"plan_id\":\""
            + plan
            + "\",\"receipt_id\":\""
            + ORIGINAL
            + "\",\"path\":\"receipts/"
            + ORIGINAL
            + "\",\"cells\":2}\n";
    var outcome = reported(text, MutationReview.Mode.APPLY, plan);
    var mismatch = MutationEvidence.inspect(review, outcome);
    assertEquals(
        org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Status.RECORDED,
        mismatch.store().status());
    assertEquals(MutationEvidence.Status.MISMATCH, mismatch.status());
  }
}
