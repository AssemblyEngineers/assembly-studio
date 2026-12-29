package org.assemblyengine.studio.serve;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// The check uses the wire results, not a reconstruction from the files shown in Review.
public final class GuardedReview {
  private static final ContractSchema CHECK = ContractSchema.named("guarded/check-solve");

  private GuardedReview() {}

  /// Requires the same guard on every member and never drops a member of a mixed set.
  public static String fingerprint(List<JobClient.Result> results) {
    var first = results.getFirst().guard().orElseThrow(GuardedReview::invalid);
    var jobs = new HashSet<String>();
    for (var result : results) {
      var guard = result.guard().orElseThrow(GuardedReview::invalid);
      if (!jobs.add(result.job())
          || !guard.job().equals(result.job())
          || !guard.fingerprint().equals(first.fingerprint())
          || result.guardedResult() == null) throw invalid();
    }
    return first.fingerprint();
  }

  /// Return the full request after checking the wire shape and each result's identity.
  public static String request(List<JobClient.Result> results, Map<String, ?> open) {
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
    return new IllegalArgumentException("The solve conditions do not match this review.");
  }
}
