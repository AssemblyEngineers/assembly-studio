package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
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

  /// Each reason `ae serve` gives, with what the engine does next: it checks again by itself after
  /// an overflow, waits for changed inputs after a time limit, and starts a new checker at Studio's
  /// next request after one ended or couldn't store a result. A stopped worker starts again at the
  /// next task.
  @Test
  void eachStopReasonSaysWhatHappensNext() {
    assertEquals(
        Map.of(
            "time_limit",
            "Design checks stopped because they took too long. They run again once the design,"
                + " world snapshot or block list changes.",
            "overflow",
            "Design checks restarted because too many changes arrived at once. They continue by"
                + " themselves.",
            "exited",
            "Design checks stopped because the engine’s checker ended. They start again when you"
                + " edit the design or choose Retry design checks.",
            "resource",
            "Design checks stopped because the engine couldn’t store their results. They start again"
                + " when you edit the design or choose Retry design checks.",
            "surprise",
            "Design checks stopped. Restart the engine to check the design again."),
        Map.of(
            "time_limit", ServeRefusal.compileStopped("time_limit"),
            "overflow", ServeRefusal.compileStopped("overflow"),
            "exited", ServeRefusal.compileStopped("exited"),
            "resource", ServeRefusal.compileStopped("resource"),
            "surprise", ServeRefusal.compileStopped("surprise")));
    assertEquals(
        Map.of(
            "overflow",
            "The engine stopped this task because too many requests arrived at once. Start it"
                + " again.",
            "exited",
            "The engine stopped this task because its worker ended. Start it again.",
            "tool_failure",
            "The engine stopped this task because the tool failed. Start it again.",
            "unresponsive",
            "The engine stopped this task because the tool didn’t respond. Start it again.",
            "cancel_timeout",
            "The engine ended the solve after it didn’t respond to cancellation.",
            "surprise",
            "The engine stopped this task. Start it again."),
        Map.of(
            "overflow", ServeRefusal.workerStopped("overflow"),
            "exited", ServeRefusal.workerStopped("exited"),
            "tool_failure", ServeRefusal.workerStopped("tool_failure"),
            "unresponsive", ServeRefusal.workerStopped("unresponsive"),
            "cancel_timeout", ServeRefusal.workerStopped("cancel_timeout"),
            "surprise", ServeRefusal.workerStopped("surprise")));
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

  @Test
  void onlyAnErrorWrittenForPeopleHasAMessageForThem() {
    var said = "This folder can’t be served. Your files are unchanged.";
    var explained = refusal(-32602L, said, Map.of());
    assertEquals(Optional.of(said), explained.messageForPeople());
    assertEquals("Error code -32602", explained.codeAndData());
    for (var code : List.of(-32700L, -32600L, -32601L, -32603L)) {
      assertEquals(Optional.empty(), refusal(code, said, Map.of()).messageForPeople());
    }
    assertEquals(Optional.empty(), refusal(-32602L, " ", Map.of()).messageForPeople());
    // The protocol and today's engine name bad parameters in a phrase under the same code.
    for (var bare : List.of("Invalid params", "Unknown element", "missing field `rootUri`")) {
      assertEquals(Optional.empty(), refusal(-32602L, bare, Map.of()).messageForPeople(), bare);
    }
    assertEquals(Optional.empty(), ServeRefusal.of("broken").messageForPeople());
  }
}
