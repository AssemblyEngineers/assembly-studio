package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/// The refusals of serve contract section 16 are shown by code and message, never as a generic
/// failure.
class ServeRefusalTest {
  private static ServeRefusal refusal(long code, String message, Map<String, Object> data) {
    return ServeRefusal.of(Map.of("code", code, "message", message, "data", data));
  }

  @Test
  void aStoppedCompileIsToldApartFromAStaleRequest() {
    var stopped = refusal(-32803L, "Compile stopped", Map.of("reason", "time_limit"));
    assertTrue(stopped.compileStopped());
    assertFalse(stopped.contentModified());
    assertTrue(stopped.details().contains("time_limit"));

    var modified = refusal(-32801L, "Content modified", Map.of());
    assertTrue(modified.contentModified());
    assertFalse(modified.compileStopped());
  }

  @Test
  void eachStopReasonHasItsOwnSentence() {
    for (var reason : List.of("time_limit", "overflow", "exited", "resource"))
      assertFalse(
          ServeRefusal.compileStopped(reason, null).contains("("), "known reason " + reason);
    assertFalse(ServeRefusal.compileStopped("surprise", null).contains("surprise"));
    for (var reason : List.of("overflow", "exited", "unresponsive", "cancel_timeout"))
      assertFalse(ServeRefusal.workerStopped(reason).contains("("), "known reason " + reason);
  }

  @Test
  void refusalHeadlinesDoNotExposeProtocolValues() {
    var job = refusal(-32803L, "Job running", Map.of("job", "j-1"));
    assertFalse(job.describe().contains("j-1"));
    assertTrue(job.details().contains("j-1"));
    var session = refusal(-32803L, "Session open", Map.of("session", "session-17"));
    assertFalse(session.describe().contains("session-17"));
    assertTrue(session.details().contains("session-17"));
    var legacy = refusal(-32803L, "Exact engine remedy", Map.of("code", "AE8027"));
    assertFalse(legacy.describe().contains("Exact engine remedy"));
    assertTrue(legacy.details().contains("Exact engine remedy"));
  }

  @Test
  void aRejectedContextListsEachProblemAndItsCandidates() {
    var problems =
        List.of(
            Map.of(
                "input",
                "snapshot",
                "selector",
                "ab",
                "cause",
                "ambiguous",
                "candidates",
                List.of("ab" + "0".repeat(62), "ab" + "1".repeat(62))));
    var rejection = refusal(-32803L, "Context rejected", Map.of("problems", problems));
    assertEquals("snapshot", rejection.failedInput());
    assertFalse(rejection.describe().contains("ambiguous"));
    assertTrue(rejection.details().contains("ambiguous"));
    assertTrue(rejection.details().contains("ab" + "0".repeat(62)));
    assertTrue(rejection.details().contains("ab" + "1".repeat(62)));
  }

  @Test
  void anUnlistedRefusalKeepsItsMessageAndCode() {
    var unknown = refusal(-32000L, "Something new", Map.of());
    assertFalse(unknown.describe().contains("Something new"));
    assertEquals("Something new (code -32000)", unknown.details());
    assertEquals("0", String.valueOf(ServeRefusal.of("not an object").code()));
  }
}
