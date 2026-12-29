package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReceiptStoreInspectionTest {
  private static final Path FIXTURES = Path.of("src/test/resources/contracts/receipt-store");
  @TempDir Path temp;

  @BeforeEach
  void physicalTempPath() throws Exception {
    temp = temp.toRealPath();
  }

  private void copy(String fixture) throws Exception {
    Path source = FIXTURES.resolve(fixture);
    try (var files = Files.walk(source)) {
      for (Path file : files.toList()) {
        Path target = temp.resolve(source.relativize(file).toString());
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
  }

  /// Unmodified plan, receipt, request and index from ae 0.5.0 (3065746e), applying a weir plan.
  private void copyWeirSite() throws Exception {
    try (var zip =
        new ZipInputStream(Files.newInputStream(FIXTURES.resolve("ae-050-running-water.zip")))) {
      for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
        Path file = temp.resolve(entry.getName()).normalize();
        assertTrue(file.startsWith(temp));
        Files.createDirectories(file.getParent());
        Files.copy(zip, file);
      }
    }
  }

  @Test
  void readsMarkedAirWritesRecordedByAe050() throws Exception {
    copyWeirSite();
    String id = "r-000000000001";
    var receipt = ReceiptInspection.inspect(temp, id);
    assertEquals(ReceiptInspection.Status.UNVERIFIED, receipt.status(), receipt.reason());
    assertEquals(655L, receipt.receipt().cells());
    var store = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.RECORDED, store.status(), store.reason());
    var mutation = MutationArtifactInspection.receipt(temp, id);
    assertTrue(mutation.available(), mutation.refusal());
    assertEquals(655, mutation.metadata().cells().orElseThrow());
    var plan = PlanInspection.inspect(temp, "p-7d70b115172b632d");
    assertEquals(PlanInspection.Status.UNVERIFIED, plan.status(), plan.reason());
    var index = OwnershipIndexInspection.inspect(temp, store.acceptedReceipts().orElseThrow());
    assertEquals(OwnershipIndexInspection.Status.RECORDED, index.status(), index.reason());
  }

  @Test
  void readsARollbackThatExpectedTurnedSoil() throws Exception {
    copy("rolled-back-turned-soil");
    String id = "r-000000000002";
    var rollback = ReceiptInspection.inspect(temp, id);
    assertEquals(ReceiptInspection.Status.UNVERIFIED, rollback.status(), rollback.reason());
    var store = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.RECORDED, store.status(), store.reason());
    var mutation = MutationArtifactInspection.receipt(temp, id);
    assertTrue(mutation.available(), mutation.refusal());
    assertEquals(8, mutation.metadata().cells().orElseThrow());
  }

  @Test
  void roleRunningWaterMustBeTrueWhenPresent() throws Exception {
    copyWeirSite();
    String planId = "p-7d70b115172b632d";
    Path plan = temp.resolve(".ae/plans").resolve(planId).resolve("manifest.json");
    Path index = temp.resolve("index/manifest.json");
    Path receipt = temp.resolve("receipts/r-000000000001/receipt.json");
    String planText = Files.readString(plan);
    String indexText = Files.readString(index);
    String receiptText = Files.readString(receipt);
    String marker = "\"running_water\":true,";
    for (String invalid : java.util.List.of("false", "1", "\"true\"", "null")) {
      String replacement = "\"running_water\":" + invalid + ",";
      Files.writeString(plan, planText.replace(marker, replacement));
      assertEquals(PlanInspection.Status.MALFORMED, PlanInspection.inspect(temp, planId).status());
      // Keep the index fingerprint valid so the refusal comes from the role itself.
      String changed = indexText.replace(marker, replacement);
      Files.writeString(index, changed);
      Files.writeString(receipt, receiptText.replace(hash(indexText), hash(changed)));
      var store = ReceiptStoreInspection.inspect(temp);
      var result = OwnershipIndexInspection.inspect(temp, store.acceptedReceipts().orElseThrow());
      assertEquals(OwnershipIndexInspection.Status.REFUSED, result.status());
      assertEquals("Invalid role", result.reason());
    }
  }

  @Test
  void absentAndValidStoresAreDistinct() throws Exception {
    var absent = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.ABSENT, absent.status());
    assertEquals("The receipts folder is missing.", absent.rollbackStoreProblem());
    Files.createDirectory(temp.resolve("receipts"));
    var empty = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.RECORDED, empty.status(), empty.reason());
    assertTrue(empty.rollbackCandidates().isEmpty());
    assertNull(empty.rollbackStoreProblem());
    copy("rolled-back");
    var result = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.RECORDED, result.status(), result.reason());
    assertEquals(2, result.receipts().size());
    assertTrue(result.reconciliation().isEmpty());
  }

  @Test
  void pendingAndPreparedAreRecordedWithoutClaimingEligibility() throws Exception {
    copy("prepared");
    Files.createDirectories(temp.resolve(".ae/index"));
    Files.writeString(temp.resolve(".ae/index/pending.json"), "{}");
    var result = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.RECORDED, result.status());
    assertTrue(result.pendingIndex());
    assertEquals("r-000000000001", result.reconciliation().get(0).id());
  }

  @Test
  void detectsSequenceGapAndBadResult() throws Exception {
    copy("result-of-another-request");
    assertEquals(
        ReceiptStoreInspection.Status.MALFORMED, ReceiptStoreInspection.inspect(temp).status());
    Files.move(temp.resolve("receipts/r-000000000001"), temp.resolve("receipts/r-000000000002"));
    assertEquals(
        ReceiptStoreInspection.Status.MALFORMED, ReceiptStoreInspection.inspect(temp).status());
  }

  @Test
  void rejectsRollbackRelationshipAfterRehashingRequest() throws Exception {
    copy("rolled-back");
    Path directory = temp.resolve("receipts/r-000000000002");
    Path request = directory.resolve("request.json"), receipt = directory.resolve("receipt.json");
    String original = Files.readString(request);
    String modified = original.replace("minecraft:overworld", "minecraft:the_nether");
    assertNotEquals(original, modified);
    String oldHash = hash(original), newHash = hash(modified);
    Files.writeString(request, modified);
    Files.writeString(receipt, Files.readString(receipt).replace(oldHash, newHash));
    assertEquals(
        ReceiptStoreInspection.Status.MALFORMED, ReceiptStoreInspection.inspect(temp).status());
  }

  @Test
  void acceptsMixedRequestAndIndexOnlyStore() throws Exception {
    copy("applied-index-only");
    var result = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.RECORDED, result.status(), result.reason());
    assertEquals(3, result.receipts().size());
    assertFalse(result.receipts().get(2).hasRequest());
  }

  @Test
  void rejectsUnexpectedNamesAndMalformedUtf8WithoutExposingContent() throws Exception {
    copy("prepared");
    Path directory = temp.resolve("receipts/r-000000000001");
    Files.writeString(directory.resolve("secret-name"), "secret-content");
    var unexpected = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.MALFORMED, unexpected.status());
    assertFalse(unexpected.reason().contains("secret"));
    Files.delete(directory.resolve("secret-name"));
    Files.write(directory.resolve("receipt.json"), new byte[] {(byte) 0xff});
    assertEquals(
        ReceiptStoreInspection.Status.MALFORMED, ReceiptStoreInspection.inspect(temp).status());
  }

  @Test
  void refusesOversizedAndLinkedReceiptFiles() throws Exception {
    copy("prepared");
    Path file = temp.resolve("receipts/r-000000000001/receipt.json");
    RecordFixtures.sparse(file, RecordLimits.DEFAULT.receiptBytes() + 1);
    assertEquals(
        ReceiptStoreInspection.Status.REFUSED, ReceiptStoreInspection.inspect(temp).status());
    Files.delete(file);
    Files.createSymbolicLink(file, temp.resolve("outside"));
    assertEquals(
        ReceiptStoreInspection.Status.REFUSED, ReceiptStoreInspection.inspect(temp).status());
  }

  @Test
  void acceptsCompletedRollbackNamingStillDoneIndexedApply() throws Exception {
    copy("rolled-back");
    Path apply = temp.resolve("receipts/r-000000000001/receipt.json");
    replace(apply, "\"state\":\"rolled_back\"", "\"state\":\"done\"");
    var result = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.RECORDED, result.status(), result.reason());
    assertEquals("r-000000000001", result.completedApplies().getFirst().id());
    assertTrue(result.rollbackCandidates().isEmpty());
  }

  @Test
  void rejectsRolledBackApplyWithoutCompletedRollback() throws Exception {
    copy("rolled-back");
    Path rollback = temp.resolve("receipts/r-000000000002");
    try (var files = Files.walk(rollback)) {
      for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList())
        Files.delete(file);
    }
    assertEquals(
        ReceiptStoreInspection.Status.MALFORMED, ReceiptStoreInspection.inspect(temp).status());
  }

  @Test
  void rejectsMissingAndForwardRollbackTargets() throws Exception {
    copy("rolled-back");
    Path rollback = temp.resolve("receipts/r-000000000002/receipt.json");
    replace(rollback, "\"rolls_back\":\"r-000000000001\"", "\"rolls_back\":\"r-000000000002\"");
    assertEquals(
        ReceiptStoreInspection.Status.MALFORMED, ReceiptStoreInspection.inspect(temp).status());
  }

  @Test
  void rejectsChangedReverseUnitOrderAfterRehash() throws Exception {
    copy("rolled-back");
    Path directory = temp.resolve("receipts/r-000000000002");
    Path request = directory.resolve("request.json"), receipt = directory.resolve("receipt.json");
    String original = Files.readString(request);
    String modified = original.replaceFirst("\\[15,0,15\\]", "[14,0,15]");
    assertNotEquals(original, modified);
    Files.writeString(request, modified);
    replace(receipt, hash(original), hash(modified));
    assertEquals(
        ReceiptStoreInspection.Status.MALFORMED, ReceiptStoreInspection.inspect(temp).status());
  }

  @Test
  void rejectsNoncanonicalReceiptBytes() throws Exception {
    copy("prepared");
    Path receipt = temp.resolve("receipts/r-000000000001/receipt.json");
    Files.writeString(receipt, Files.readString(receipt) + "\n");
    assertEquals(
        ReceiptStoreInspection.Status.MALFORMED, ReceiptStoreInspection.inspect(temp).status());
  }

  private void replace(Path file, String from, String to) throws Exception {
    String original = Files.readString(file);
    String modified = original.replace(from, to);
    assertNotEquals(original, modified);
    Files.writeString(file, modified);
  }

  @Test
  void recordsReviewPresenceWithoutReadingItsContents() throws Exception {
    copy("prepared");
    Path review = temp.resolve("receipts/r-000000000001/review.json");
    Files.write(review, new byte[1_048_577]);
    var result = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.RECORDED, result.status(), result.reason());
    assertTrue(result.receipts().get(0).liveReviewPresent());
  }

  @Test
  void refusesLinkedSiteAncestor() throws Exception {
    Path real = temp.resolve("real");
    Files.createDirectory(real);
    Path link = temp.resolve("linked");
    Files.createSymbolicLink(link, real);
    assertEquals(
        ReceiptStoreInspection.Status.REFUSED, ReceiptStoreInspection.inspect(link).status());
  }

  @Test
  void acceptsOneAppendedMaskPropertyAndRejectsTwo() throws Exception {
    copy("rolled-back");
    String base = "\"masks\":{}";
    String apply =
        "\"masks\":{\"minecraft:stone\":{\"fields\":[],\"properties\":[\"a\"],\"transition\":[]}}";
    String rollback =
        "\"masks\":{\"minecraft:stone\":{\"fields\":[],\"properties\":[\"a\",\"b\"],\"transition\":[]}}";
    rewriteRequest("r-000000000001", base, apply);
    rewriteRequest("r-000000000002", base, rollback);
    var accepted = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.RECORDED, accepted.status(), accepted.reason());
    rewriteRequest(
        "r-000000000002", "\"properties\":[\"a\",\"b\"]", "\"properties\":[\"a\",\"b\",\"c\"]");
    assertEquals(
        ReceiptStoreInspection.Status.MALFORMED, ReceiptStoreInspection.inspect(temp).status());
  }

  private void rewriteRequest(String id, String from, String to) throws Exception {
    Path directory = temp.resolve("receipts").resolve(id);
    Path request = directory.resolve("request.json");
    String original = Files.readString(request);
    String modified = original.replace(from, to);
    assertNotEquals(original, modified);
    Files.writeString(request, modified);
    replace(directory.resolve("receipt.json"), hash(original), hash(modified));
  }

  @Test
  void rejectsReorderedMaskPropertiesAfterRehash() throws Exception {
    copy("rolled-back");
    String base = "\"masks\":{}";
    rewriteRequest(
        "r-000000000001",
        base,
        "\"masks\":{\"minecraft:stone\":{\"fields\":[],\"properties\":[\"a\",\"b\"],\"transition\":[]}}");
    rewriteRequest(
        "r-000000000002",
        base,
        "\"masks\":{\"minecraft:stone\":{\"fields\":[],\"properties\":[\"b\",\"a\"],\"transition\":[]}}");
    assertEquals(
        ReceiptStoreInspection.Status.MALFORMED, ReceiptStoreInspection.inspect(temp).status());
  }

  @Test
  void validatesReversalWithinMulticellUnits() throws Exception {
    copy("rolled-back");
    Path a = temp.resolve("receipts/r-000000000001/request.json");
    Path b = temp.resolve("receipts/r-000000000002/request.json");
    var apply = json(a);
    var rollback = json(b);
    var applyUnits = units(apply);
    var rollbackUnits = units(rollback);
    // Combine the first two apply units and their reversed rollback counterparts.
    applyUnits.get(0).addAll(applyUnits.remove(1));
    int last = rollbackUnits.size() - 1;
    rollbackUnits.get(last - 1).addAll(rollbackUnits.remove(last));
    saveRequest("r-000000000001", apply);
    saveRequest("r-000000000002", rollback);
    var valid = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.RECORDED, valid.status(), valid.reason());
    java.util.Collections.reverse(rollbackUnits.get(rollbackUnits.size() - 1));
    saveRequest("r-000000000002", rollback);
    var invalid = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.MALFORMED, invalid.status());
    assertEquals("Invalid rollback request", invalid.reason());
  }

  @Test
  void rejectsTwoNonfailedRollbacksNamingSameApply() throws Exception {
    copy("rolled-back");
    cloneReceipt("r-000000000002", "r-000000000003");
    var result = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.MALFORMED, result.status());
    assertEquals("Multiple active rollbacks", result.reason());
  }

  @Test
  void acceptsIndexOnlyRollbackAndRejectsMismatchedDimension() throws Exception {
    copy("applied-index-only");
    Path directory = temp.resolve("receipts/r-000000000004");
    Files.createDirectory(directory);
    Path receipt = directory.resolve("receipt.json");
    Files.writeString(
        receipt,
        "{\"dimension\":\"minecraft:overworld\",\"kind\":\"rollback\",\"plan_id\":\"p-c83123b7ef3a8570\",\"receipt_id\":\"r-000000000004\",\"rolls_back\":\"r-000000000003\",\"server\":\"sandbox\",\"state\":\"done\"}");
    var valid = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.RECORDED, valid.status(), valid.reason());
    replace(receipt, "minecraft:overworld", "minecraft:the_nether");
    var invalid = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.MALFORMED, invalid.status());
    assertEquals("Invalid rollback relationship", invalid.reason());
  }

  @Test
  void stageCandidatesUseDoneReceiptsInDescendingOrderEvenWhenNamedStageRolledBack()
      throws Exception {
    copy("rolled-back");
    Path first = temp.resolve("receipts/r-000000000001/receipt.json");
    var named = json(first);
    named.put("stage", 0L);
    Files.writeString(first, CanonicalJson.encode(named));
    cloneReceipt("r-000000000001", "r-000000000003");
    cloneReceipt("r-000000000001", "r-000000000004");
    for (int n = 3; n <= 4; n++) {
      Path file = temp.resolve("receipts/r-00000000000" + n + "/receipt.json");
      var value = json(file);
      value.put("stage", (long) n);
      value.put("state", "done");
      Files.writeString(file, CanonicalJson.encode(value));
    }
    Files.writeString(temp.resolve("receipts/r-000000000003/review.json"), "ignored");
    var result = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.RECORDED, result.status(), result.reason());
    var candidates = result.stagedCandidates((String) named.get("plan_id"));
    assertEquals(
        java.util.List.of("r-000000000004", "r-000000000003"),
        candidates.stream().map(ReceiptStoreInspection.Receipt::id).toList());
    assertTrue(candidates.get(1).liveReviewPresent());
    assertEquals("rolled_back", result.receipts().get(0).state());
  }

  @SuppressWarnings("unchecked")
  private java.util.Map<String, Object> json(Path path) throws Exception {
    return (java.util.Map<String, Object>) ArtifactJson.parse(Files.readString(path));
  }

  @SuppressWarnings("unchecked")
  private java.util.List<java.util.List<Object>> units(java.util.Map<String, Object> request) {
    return (java.util.List<java.util.List<Object>>) request.get("units");
  }

  @SuppressWarnings("unchecked")
  private void saveRequest(String id, java.util.Map<String, Object> request) throws Exception {
    Path directory = temp.resolve("receipts").resolve(id);
    String bytes = CanonicalJson.encode(request);
    Files.writeString(directory.resolve("request.json"), bytes);
    Path receipt = directory.resolve("receipt.json");
    var data = json(receipt);
    String fingerprint = "sha256:" + hash(bytes);
    data.put("request", fingerprint);
    if (data.get("result") instanceof java.util.Map<?, ?> result && result.containsKey("request"))
      ((java.util.Map<String, Object>) result).put("request", fingerprint);
    Files.writeString(receipt, CanonicalJson.encode(data));
  }

  @SuppressWarnings("unchecked")
  private void cloneReceipt(String source, String target) throws Exception {
    Path original = temp.resolve("receipts").resolve(source);
    Path directory = temp.resolve("receipts").resolve(target);
    Files.createDirectory(directory);
    var receipt = json(original.resolve("receipt.json"));
    var request = json(original.resolve("request.json"));
    String key = receipt.get("plan_id") + ":" + target;
    request.put("key", key);
    String bytes = CanonicalJson.encode(request);
    Files.writeString(directory.resolve("request.json"), bytes);
    receipt.put("receipt_id", target);
    receipt.put("request", "sha256:" + hash(bytes));
    var result = (java.util.Map<String, Object>) receipt.get("result");
    result.put("key", key);
    result.put("id", "tx-" + hash(key));
    if (result.containsKey("request")) result.put("request", "sha256:" + hash(bytes));
    Files.writeString(directory.resolve("receipt.json"), CanonicalJson.encode(receipt));
  }

  @Test
  void acceptedEvidenceRequiresCompleteStoreAndIsImmutable() throws Exception {
    var absent = ReceiptStoreInspection.inspect(temp);
    assertTrue(absent.acceptedReceipts().orElseThrow().receipts().isEmpty());
    assertEquals(temp.toAbsolutePath().normalize(), absent.acceptedReceipts().orElseThrow().site());
    copy("rolled-back");
    var accepted = ReceiptStoreInspection.inspect(temp).acceptedReceipts().orElseThrow();
    assertEquals(temp.toAbsolutePath().normalize(), accepted.site());
    var receipt = accepted.receipts().get("r-000000000001");
    assertEquals("apply", receipt.kind());
    assertEquals("rolled_back", receipt.state());
    assertTrue(receipt.indexAfter().isPresent());
    assertThrows(UnsupportedOperationException.class, () -> accepted.receipts().clear());
    Files.writeString(temp.resolve("receipts/r-000000000001/receipt.json"), "{}");
    assertTrue(ReceiptStoreInspection.inspect(temp).acceptedReceipts().isEmpty());
  }

  @Test
  void rejectsIndependentlyWrongResultFields() throws Exception {
    copy("rolled-back");
    Path file = temp.resolve("receipts/r-000000000002/receipt.json");
    String original = Files.readString(file);
    for (String field : java.util.List.of("key", "id", "cells", "request")) {
      var data = json(file);
      @SuppressWarnings("unchecked")
      var result = (java.util.Map<String, Object>) data.get("result");
      switch (field) {
        case "key" -> result.put(field, "different");
        case "id" -> result.put(field, "tx-" + "0".repeat(64));
        case "cells" -> result.put(field, 1L);
        case "request" -> result.put(field, "sha256:" + "0".repeat(64));
      }
      Files.writeString(file, CanonicalJson.encode(data));
      var inspection = ReceiptStoreInspection.inspect(temp);
      assertEquals(ReceiptStoreInspection.Status.MALFORMED, inspection.status(), field);
      assertEquals("Receipt result mismatch", inspection.reason(), field);
      Files.writeString(file, original);
    }
  }

  @Test
  void rejectsRollbackWrongPlanDespiteValidRequestAndResultIdentities() throws Exception {
    copy("rolled-back");
    String id = "r-000000000002";
    Path directory = temp.resolve("receipts").resolve(id);
    var request = json(directory.resolve("request.json"));
    var receipt = json(directory.resolve("receipt.json"));
    String key = "p-0000000000000000:" + id;
    request.put("key", key);
    String bytes = CanonicalJson.encode(request);
    Files.writeString(directory.resolve("request.json"), bytes);
    receipt.put("plan_id", "p-0000000000000000");
    receipt.put("request", "sha256:" + hash(bytes));
    @SuppressWarnings("unchecked")
    var result = (java.util.Map<String, Object>) receipt.get("result");
    result.put("key", key);
    result.put("id", "tx-" + hash(key));
    result.put("request", "sha256:" + hash(bytes));
    Files.writeString(directory.resolve("receipt.json"), CanonicalJson.encode(receipt));
    var inspection = ReceiptStoreInspection.inspect(temp);
    assertEquals(ReceiptStoreInspection.Status.MALFORMED, inspection.status());
    assertEquals("Invalid rollback relationship", inspection.reason());
  }

  @Test
  void rejectsWrongRollbackMaskMembersAndTransitionAfterRehash() throws Exception {
    copy("rolled-back");
    String empty = "\"masks\":{}";
    String original =
        "\"masks\":{\"minecraft:stone\":{\"fields\":[],\"properties\":[],\"transition\":[]}}";
    rewriteRequest("r-000000000001", empty, original);
    var missing = ReceiptStoreInspection.inspect(temp);
    assertEquals("Invalid rollback request", missing.reason());
    rewriteRequest("r-000000000002", empty, original);
    assertEquals(
        ReceiptStoreInspection.Status.RECORDED, ReceiptStoreInspection.inspect(temp).status());
    rewriteRequest("r-000000000002", "\"transition\":[]", "\"transition\":[\"minecraft:dirt\"]");
    assertEquals("Invalid rollback request", ReceiptStoreInspection.inspect(temp).reason());
  }

  private String hash(String text) throws Exception {
    return java.util.HexFormat.of()
        .formatHex(
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
  }
}
