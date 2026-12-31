package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.contracts.ContractSchema;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.Test;

class GuardedReviewTest {
  private static final String JOB =
      "3f5a0b8c2d9e41766b0c8a1d5e7f92a4c1b3d6e8f0a2c4e6b8d0f1a3c5e7b9d2";
  private static final String FINGERPRINT = "sha256:" + "a".repeat(64);

  private static Map<String, Object> guard(Object wire, long version) {
    var result = new LinkedHashMap<>(Json.object(wire));
    var changes =
        new ArrayList<>(Json.array(Json.object(result.get("edit")).get("documentChanges")));
    changes.add(
        Map.of(
            "kind",
            "solveGuard",
            "version",
            version,
            "job",
            result.get("job"),
            "fingerprint",
            FINGERPRINT));
    var files = new ArrayList<>(Json.array(result.get("files")));
    files.addFirst(".ae/jobs/" + result.get("job") + "/evidence.json");
    result.put("files", files);
    result.put("edit", Map.of("documentChanges", changes));
    return result;
  }

  @Test
  void theWorldSurveyReaderKeepsTheFullOfferAndRequiresItsGuard() throws Exception {
    var folder = ".ae-world/jobs/" + JOB + "/";
    var data =
        Map.of(
            "kind",
            "dataFile",
            "oldUri",
            "file:///hall/" + folder + "data-0",
            "newUri",
            "file:///hall/bay/data/sample.bin",
            "fingerprint",
            FINGERPRINT);
    var guard =
        Map.of("kind", "surveyGuard", "job", JOB, "version", 1L, "fingerprint", FINGERPRINT);
    var raw = new LinkedHashMap<String, Object>();
    raw.put("job", JOB);
    raw.put("outcome", "done");
    raw.put("files", List.of(folder + "data-0", folder + "survey.json"));
    raw.put("report", Map.of("summary", "Surveyed", "stops", List.of()));
    raw.put("edit", Map.of("documentChanges", List.of(data, guard)));
    var result = new JobClient(StubChannel.answering(raw)).result(JOB).get(5, TimeUnit.SECONDS);
    assertEquals(FINGERPRINT, result.surveyGuard().orElseThrow().fingerprint());
    assertEquals(
        List.of(raw),
        Json.object(Json.parse(GuardedReview.request(List.of(result), Map.of()))).get("offers"));
    assertThrows(
        IllegalArgumentException.class,
        () -> GuardedReview.request(List.of(result, result), Map.of()));
    var schema = ContractSchema.named("serve-job");
    schema.validate(raw, "result");
    raw.put("edit", Map.of("documentChanges", List.of(data)));
    assertThrows(IllegalArgumentException.class, () -> schema.validate(raw, "result"));
    var stripped = new JobClient(StubChannel.answering(raw)).result(JOB);
    assertInstanceOf(
        MalformedReply.class,
        assertThrows(ExecutionException.class, () -> stripped.get(5, TimeUnit.SECONDS)).getCause());
  }

  @Test
  void qualifiedStopSubjectsSurviveServeAndCheckSolve() throws Exception {
    var raw = StubChannel.recorded("job.jsonl", "ae/job/result", Map.of("job", JOB));
    for (var name : List.of("front", "bay.front")) {
      var guarded = guard(raw, 1);
      var subject = Map.of("element", name, "member", "pads", "row", 0L, "field", "level");
      var box = Map.of("min", List.of(0L, 0L, 0L), "max", List.of(1L, 1L, 1L));
      var stop = Map.of("reason", "No room", "box", box, "subject", subject);
      guarded.put("report", Map.of("summary", "Reviewed", "stops", List.of(stop)));
      var result =
          new JobClient(StubChannel.answering(guarded)).result(JOB).get(5, TimeUnit.SECONDS);
      assertEquals(name, result.report().stops().getFirst().subject().orElseThrow().element());
      var request = GuardedReview.request(List.of(result), Map.of());
      assertEquals(List.of(guarded), Json.object(Json.parse(request)).get("offers"));
    }
  }

  @Test
  void onlyTheElementInAStopSubjectCanHaveOneQualifier() {
    for (var file : List.of("serve-job", "check-solve", "solve-events")) {
      var schema = ContractSchema.named("guarded/" + file);
      var subject =
          new LinkedHashMap<String, Object>(
              Map.of("element", "bay.front", "member", "pads", "row", 0L, "field", "level"));
      schema.validate(subject, "stopSubject");
      for (var field : List.of("member", "field")) {
        var original = subject.put(field, "bay.front");
        assertThrows(IllegalArgumentException.class, () -> schema.validate(subject, "stopSubject"));
        subject.put(field, original);
      }
      for (var invalid : List.of("hall.bay.front", "bay.", ".front", "bay.1front")) {
        subject.put("element", invalid);
        assertThrows(IllegalArgumentException.class, () -> schema.validate(subject, "stopSubject"));
      }
    }
  }

  @Test
  void aServedWorldTableSurvivesTheCheckSolveRequest() throws Exception {
    var raw = StubChannel.recorded("job.jsonl", "ae/job/result", Map.of("job", JOB));
    var world =
        Json.object(Json.parse(Json.encode(guard(raw, 1)).replace(".ae/jobs/", ".ae-world/jobs/")));
    var changes =
        new ArrayList<>(Json.array(Json.object(world.get("edit")).get("documentChanges")));
    var files = new ArrayList<>(Json.array(world.get("files")));
    var folder = ".ae-world/jobs/" + JOB + "/";
    files.addFirst(folder + "bindings.json");
    changes.add(
        changes.size() - 1,
        Map.of(
            "kind",
            "solutionBindings",
            "oldUri",
            "file:///hall/" + folder + "bindings.json",
            "newUri",
            "file:///hall/.ae-world/bindings/bay.json",
            "previousFingerprint",
            FINGERPRINT,
            "fingerprint",
            FINGERPRINT));
    var guarded = new LinkedHashMap<>(world);
    guarded.put("files", files);
    guarded.put("edit", Map.of("documentChanges", changes));
    var schema = ContractSchema.named("serve-job");
    schema.validate(guarded, "result");
    var withoutBindings = new ArrayList<>(changes);
    withoutBindings.remove(withoutBindings.size() - 2);
    assertThrows(
        ContractSchema.Violation.class, () -> schema.validate(withoutBindings, "solveChanges"));
    assertThrows(
        ContractSchema.Violation.class,
        () -> schema.validate(changes.subList(0, changes.size() - 1), "solveChanges"));
    var result = new JobClient(StubChannel.answering(guarded)).result(JOB).get(5, TimeUnit.SECONDS);
    assertInstanceOf(
        WorkspaceEdit.SolutionBindings.class,
        result.edit().orElseThrow().changes().get(changes.size() - 2));
    var request = GuardedReview.request(List.of(result), Map.of());
    assertEquals(List.of(guarded), Json.object(Json.parse(request)).get("offers"));
  }

  @Test
  void aServedGuardPreservesTheWholeResultAndThePinnedReaderTakesIt() throws Exception {
    var raw = StubChannel.recorded("job.jsonl", "ae/job/result", Map.of("job", JOB));
    var guarded = guard(raw, 1);
    var result = new JobClient(StubChannel.answering(guarded)).result(JOB).get(5, TimeUnit.SECONDS);
    assertEquals(FINGERPRINT, result.guard().orElseThrow().fingerprint());
    assertEquals(guarded, Json.parse(result.guardedResult()));
    ContractSchema.named("serve-job").validate(guarded, "result");
    var invalid = new JobClient(StubChannel.answering(guard(raw, 2))).result(JOB);
    var error = assertThrows(ExecutionException.class, () -> invalid.get(5, TimeUnit.SECONDS));
    assertInstanceOf(MalformedReply.class, error.getCause());
  }

  private String chain() throws IOException {
    try (var input = getClass().getResourceAsStream("/contracts/solve-stale/chain.jsonl")) {
      return new String(Objects.requireNonNull(input).readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private static StaleSolveEvents.Outcome withWaiting(
      String run, List<String> pending, List<Map<String, String>> deferred, boolean guarded) {
    var lines = new ArrayList<>(run.lines().toList());
    var ending = new LinkedHashMap<>(Json.object(Json.parse(lines.removeLast())));
    if (guarded)
      ending.put(
          "review", Json.array(ending.get("review")).stream().map(o -> guard(o, 1)).toList());
    ending.put("pending", pending);
    ending.put("deferred", deferred);
    lines.add(Json.encode(ending));
    return StaleSolveEvents.parse(String.join("\n", lines) + "\n", 0);
  }

  @Test
  void aReviewRetainsQualifiedPendingAndDeferredElements() throws IOException {
    var waiting = List.of(Map.of("element", "bay.front", "blockedBy", "bay.trunk"));
    var set =
        assertInstanceOf(
            StaleSolveEvents.ReviewSet.class,
            withWaiting(chain(), List.of("bay.front", "bay.trunk"), waiting, true));
    assertEquals(List.of(new StaleSolveEvents.Deferred("bay.front", "bay.trunk")), set.deferred());
  }

  @Test
  void waitingJobsKeepSolveOrderAndCanShareAnInputThatNeedsAnotherSolve() throws IOException {
    var waiting =
        List.of(
            Map.of("element", "tail", "blockedBy", "trunk"),
            Map.of("element", "bank", "blockedBy", "trunk"));
    var set =
        assertInstanceOf(
            StaleSolveEvents.ReviewSet.class,
            withWaiting(chain(), List.of("bank", "tail", "trunk"), waiting, true));
    assertEquals(
        List.of(
            new StaleSolveEvents.Deferred("tail", "trunk"),
            new StaleSolveEvents.Deferred("bank", "trunk")),
        set.deferred());
    assertEquals(3, set.jobs().size());
  }

  @Test
  void waitingJobsMustBePendingUnstartedAndUnique() throws IOException {
    var run = chain();
    var pending = List.of("tail", "trunk");
    var tail = Map.of("element", "tail", "blockedBy", "trunk");
    assertInstanceOf(
        StaleSolveEvents.Invalid.class, withWaiting(run, List.of("trunk"), List.of(tail), true));
    assertInstanceOf(
        StaleSolveEvents.Invalid.class,
        withWaiting(
            run, pending, List.of(tail, Map.of("element", "tail", "blockedBy", "bridge")), true));
    assertInstanceOf(
        StaleSolveEvents.Invalid.class,
        withWaiting(
            run, pending, List.of(Map.of("element", "trunk", "blockedBy", "bridge")), true));
    assertInstanceOf(
        StaleSolveEvents.Invalid.class,
        withWaiting(run, pending, List.of(Map.of("element", "tail", "blockedBy", "tail")), true));
  }

  @Test
  void aWaitingJobCannotNameAnotherWaitingJobAsItsInputInEitherOrder() throws IOException {
    var run = chain();
    var pending = List.of("bank", "tail", "trunk");
    var tail = Map.of("element", "tail", "blockedBy", "bank");
    for (var input : List.of("trunk", "tail")) {
      var bank = Map.of("element", "bank", "blockedBy", input);
      assertInstanceOf(
          StaleSolveEvents.Invalid.class, withWaiting(run, pending, List.of(bank, tail), true));
      assertInstanceOf(
          StaleSolveEvents.Invalid.class, withWaiting(run, pending, List.of(tail, bank), true));
    }
  }

  @Test
  void deferralNeedsGuardedProposals() throws IOException {
    var waiting = List.of(Map.of("element", "tail", "blockedBy", "trunk"));
    var pending = List.of("tail", "trunk");
    assertInstanceOf(StaleSolveEvents.Invalid.class, withWaiting(chain(), pending, waiting, false));
    var empty =
        chain().lines().findFirst().orElseThrow() + "\n{\"event\":\"finished\",\"review\":[]}\n";
    assertInstanceOf(StaleSolveEvents.Invalid.class, withWaiting(empty, pending, waiting, true));
  }

  @Test
  void onlyTheCompleteGuardedSetIsOffered() throws IOException {
    var lines = new ArrayList<>(chain().lines().toList());
    var ending = new LinkedHashMap<>(Json.object(Json.parse(lines.removeLast())));
    var offers = Json.array(ending.get("review"));
    var all = offers.stream().map(offer -> guard(offer, 1)).toList();
    ending.put("review", all);
    var prefix = String.join("\n", lines) + "\n";
    var set =
        assertInstanceOf(
            StaleSolveEvents.ReviewSet.class,
            StaleSolveEvents.parse(prefix + Json.encode(ending) + "\n", 0));
    assertEquals(
        all,
        set.jobs().stream()
            .map(job -> Json.object(Json.parse(job.result().orElseThrow().guardedResult())))
            .toList());
    ContractSchema.named("solve-events").validate(ending);
    for (int i = 0; i < offers.size(); i++) {
      var partial = new ArrayList<>(offers);
      partial.set(i, all.get(i));
      ending.put("review", partial);
      assertInstanceOf(
          StaleSolveEvents.Invalid.class,
          StaleSolveEvents.parse(prefix + Json.encode(ending) + "\n", 0));

      // Restore just the original changes, leaving the evidence file in the guarded result.
      var missingGuard = new LinkedHashMap<>(all.get(i));
      missingGuard.put("edit", Json.object(offers.get(i)).get("edit"));
      var stripped = new ArrayList<>(all);
      stripped.set(i, missingGuard);
      ending.put("review", stripped);
      assertInstanceOf(
          StaleSolveEvents.Invalid.class,
          StaleSolveEvents.parse(prefix + Json.encode(ending) + "\n", 0),
          "Missing guard at position " + i);
    }
  }
}
