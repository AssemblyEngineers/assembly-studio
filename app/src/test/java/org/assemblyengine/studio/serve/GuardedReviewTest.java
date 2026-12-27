package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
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
  void aServedGuardPreservesTheWholeResultAndThePinnedReaderRefusesIt() throws Exception {
    var raw = StubChannel.recorded("job.jsonl", "ae/job/result", Map.of("job", JOB));
    var guarded = guard(raw, 1);
    var result = new JobClient(StubChannel.answering(guarded)).result(JOB).get(5, TimeUnit.SECONDS);
    assertEquals(FINGERPRINT, result.guard().orElseThrow().fingerprint());
    assertEquals(guarded, Json.parse(result.guardedResult()));
    assertThrows(
        ContractSchema.Violation.class,
        () -> ContractSchema.named("serve-job").validate(guarded, "result"));
    var invalid = new JobClient(StubChannel.answering(guard(raw, 2))).result(JOB);
    var error = assertThrows(ExecutionException.class, () -> invalid.get(5, TimeUnit.SECONDS));
    assertInstanceOf(MalformedReply.class, error.getCause());
  }

  @Test
  void onlyTheCompleteGuardedSetIsOffered() throws IOException {
    String chain;
    try (var input = getClass().getResourceAsStream("/contracts/solve-stale/chain.jsonl")) {
      chain = new String(Objects.requireNonNull(input).readAllBytes(), StandardCharsets.UTF_8);
    }
    var lines = new ArrayList<>(chain.lines().toList());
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
    assertThrows(
        ContractSchema.Violation.class,
        () -> ContractSchema.named("solve-events").validate(ending));
    for (int i = 0; i < offers.size(); i++) {
      var partial = new ArrayList<>(offers);
      partial.set(i, all.get(i));
      ending.put("review", partial);
      assertInstanceOf(
          StaleSolveEvents.Invalid.class,
          StaleSolveEvents.parse(prefix + Json.encode(ending) + "\n", 0));
    }
  }
}
