package org.assemblyengine.studio.serve;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.studio.contracts.ContractSchema;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// The check uses the wire results, not a reconstruction from the files shown in Review.
public final class GuardedReview {
  private static final ContractSchema CHECK = ContractSchema.named("guarded/check-solve");

  private GuardedReview() {}

  /// Requires the same guard on every member and never drops a member of a mixed set.
  public static String fingerprint(List<JobClient.Result> results) {
    if (results.isEmpty()) throw invalid();
    var survey = results.getFirst().surveyGuard();
    if (survey.isPresent()) {
      var result = results.getFirst();
      var guard = survey.orElseThrow();
      if (results.size() != 1
          || !guard.job().equals(result.job())
          || result.guardedResult() == null) throw invalid();
      return guard.fingerprint();
    }
    var first = results.getFirst().guard().orElseThrow(GuardedReview::invalid);
    var table = bindings(results.getFirst());
    var jobs = new HashSet<String>();
    for (var result : results) {
      var guard = result.guard().orElseThrow(GuardedReview::invalid);
      if (!jobs.add(result.job())
          || !guard.job().equals(result.job())
          || !guard.fingerprint().equals(first.fingerprint())
          || !sameTable(table, bindings(result))
          || result.guardedResult() == null) throw invalid();
    }
    return first.fingerprint();
  }

  private static WorkspaceEdit.@Nullable SolutionBindings bindings(JobClient.Result result) {
    var changes = result.edit().orElseThrow(GuardedReview::invalid).changes();
    if (changes.size() > 1
        && changes.get(changes.size() - 2) instanceof WorkspaceEdit.SolutionBindings table)
      return table;
    return null;
  }

  // Each job stages its own copy. Only the destination and the two fingerprints must agree.
  private static boolean sameTable(
      WorkspaceEdit.@Nullable SolutionBindings first,
      WorkspaceEdit.@Nullable SolutionBindings next) {
    if (first == null || next == null) return first == next;
    return first.newUri().equals(next.newUri())
        && Objects.equals(first.previousFingerprint(), next.previousFingerprint())
        && first.fingerprint().equals(next.fingerprint());
  }

  /// Return the full request after checking the wire shape and each result's identity.
  public static String request(List<JobClient.Result> results, Map<String, ?> open) {
    fingerprint(results);
    var offers =
        results.stream()
            .map(result -> {
              var value =
                  Objects.requireNonNull(
                      Json.parse(Objects.requireNonNull(result.guardedResult())));
              if (!JobClient.Result.ofStandalone(value).equals(result)) throw invalid();
              return value;
            })
            .toList();
    var request = Map.of("offers", offers, "open", open);
    CHECK.validate(request, "request");
    return Json.encode(request);
  }

  /// A refusal names the first failed condition. Only one complete, matching approval can commit.
  public static @Nullable String refusal(String stdout, int exit, String fingerprint) {
    if (!stdout.endsWith("\n") || stdout.indexOf('\n') != stdout.length() - 1) throw invalid();
    var value = Json.parse(stdout);
    if (!(value instanceof Map<?, ?>)) throw invalid();
    var reply = Json.object(value);
    if (exit == 1) {
      CHECK.validate(reply, "refused");
      var reason = Wire.string(reply, "reason");
      if (reason.isBlank()) throw invalid();
      return reason;
    }
    CHECK.validate(reply, "approved");
    if (exit != 0
        || !fingerprint.equals(reply.get("fingerprint"))
        || !stdout.equals("{\"event\":\"approved\",\"fingerprint\":\"" + fingerprint + "\"}\n"))
      throw invalid();
    return null;
  }

  private static IllegalArgumentException invalid() {
    return new IllegalArgumentException("The conditions do not match this review.");
  }
}
