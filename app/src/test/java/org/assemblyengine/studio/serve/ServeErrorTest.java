package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.junit.jupiter.api.Test;

/// The engine refusal codes and messages Studio needs to distinguish.
class ServeErrorTest {
  private static ServeError error(long code, String message, Map<String, Object> data) {
    return ServeError.of(code, message, data);
  }

  @Test
  void contentModifiedIsToldApartFromTheOtherRefusals() {
    var modified =
        assertInstanceOf(
            ServeError.ContentModified.class, error(-32801, "Content modified", Map.of()));
    assertEquals(-32801, modified.code());
    assertTrue(modified.describe().contains("The site changed"));

    assertFalse(error(-32801, "Request cancelled", Map.of()) instanceof ServeError.ContentModified);
    assertFalse(error(-32803, "Content modified", Map.of()) instanceof ServeError.ContentModified);
  }

  @Test
  void theFourRefusalsACallerTellsApartHaveTheirOwnTypes() {
    var open =
        assertInstanceOf(
            ServeError.SessionOpen.class, error(-32803, "Session open", Map.of("session", "3")));
    assertEquals(Optional.of("3"), open.session());

    var running =
        assertInstanceOf(
            ServeError.JobRunning.class, error(-32803, "Job running", Map.of("job", "ab")));
    assertEquals(Optional.of("ab"), running.job());
    assertTrue(running.start().isEmpty());
    var queued =
        assertInstanceOf(
            ServeError.JobRunning.class, error(-32803, "Job running", Map.of("start", "cd")));
    assertTrue(queued.job().isEmpty());
    assertEquals(Optional.of("cd"), queued.start());

    var stopped =
        assertInstanceOf(
            ServeError.CompileStopped.class,
            error(-32803, "Compile stopped", Map.of("reason", "time_limit")));
    assertEquals(Optional.of("time_limit"), stopped.reason());
    assertTrue(stopped.needsChange());
    assertFalse(
        assertInstanceOf(
                ServeError.CompileStopped.class,
                error(-32803, "Compile stopped", Map.of("reason", "overflow")))
            .needsChange());

    var types = java.util.stream.Stream.of(open, running, queued, stopped).map(Object::getClass);
    assertEquals(3, types.distinct().count(), "a running job's two forms share one type");
  }

  @Test
  void theOtherRefusalsOfSectionSixteenAreTyped() {
    assertInstanceOf(
        ServeError.WorkerStopped.class,
        error(-32803, "Worker stopped", Map.of("reason", "unresponsive")));
    assertEquals(
        Optional.of("tool_failure"),
        ((ServeError.WorkerStopped)
                error(-32803, "Worker stopped", Map.of("reason", "tool_failure")))
            .reason());
    var locked =
        assertInstanceOf(
            ServeError.LockedLibrary.class,
            error(-32803, "Locked library", Map.of("path", "p.ae")));
    assertEquals(Optional.of("p.ae"), locked.path());
    var large =
        assertInstanceOf(
            ServeError.ResponseTooLarge.class,
            error(-32803, "Response too large", Map.of("limit", 67108864L)));
    assertEquals(Optional.of(67108864L), large.limit());

    for (String subject :
        new String[] {"element", "group", "file", "member", "tool", "solver", "session", "job"}) {
      var unknown =
          assertInstanceOf(ServeError.Unknown.class, error(-32602, "Unknown " + subject, Map.of()));
      assertEquals(subject, unknown.subject());
    }
    for (String message :
        new String[] {
          "Invalid params",
          "No settings block",
          "Wrong kind",
          "Name taken",
          "Required member",
          "Invalid value"
        }) assertInstanceOf(ServeError.Rejected.class, error(-32602, message, Map.of()));
    var invalid =
        (ServeError.Rejected)
            error(-32602, "Invalid value", Map.of("member", "span", "type", "BOX"));
    assertEquals(Optional.of("span"), invalid.detail("member"));
    assertEquals(Optional.of("BOX"), invalid.detail("type"));
  }

  @Test
  void aRefusalTheTableDoesNotListIsAPlainErrorWithItsCause() {
    var refusal = new ServeRefusal(-32803, "Something new", Map.of());
    var error = ServeError.of(refusal);

    assertEquals(ServeError.class, error.getClass());
    assertSame(refusal, error.getCause());
    assertSame(refusal, error.refusal());
    assertEquals("Something new", error.getMessage());
    assertEquals(ServeError.class, ServeError.of(-32001, "Weird", Map.of()).getClass());
    assertEquals(ServeError.class, ServeError.of(-32602, "Other", Map.of()).getClass());
  }

  @Test
  void aSceneRefusalKeepsItsFindingFromData() {
    var refused =
        assertInstanceOf(
            ServeError.Rejected.class,
            error(-32602, "Invalid params", Map.of("finding", Map.of("code", "AE7006"))));
    assertEquals("AE7006", refused.finding().orElseThrow().get("code"));
  }
}
