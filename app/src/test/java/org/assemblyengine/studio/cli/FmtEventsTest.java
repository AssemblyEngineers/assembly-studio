package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class FmtEventsTest {
  private static final String START =
      "{\"command\":\"fmt\",\"event\":\"started\",\"mode\":\"check\"}\n";
  private static final String FINISH = "{\"event\":\"finished\",\"files\":1,\"rewritten\":[]}\n";

  @Test
  void pinnedRefusals() throws Exception {
    for (String name : new String[] {"json-check-not-canonical", "json-check-refused-syntax"}) {
      try (var input = getClass().getResourceAsStream("/cli/fmt/" + name + ".jsonl")) {
        assertNotNull(input);
        var result =
            assertInstanceOf(
                FmtEvents.Refused.class,
                FmtEvents.parse(new String(input.readAllBytes(), StandardCharsets.UTF_8), 1));
        assertEquals(1, result.findings().size());
      }
    }
  }

  @Test
  void acceptsRuntimeCapture() throws Exception {
    try (var input = getClass().getResourceAsStream("/cli/fmt/runtime-success.jsonl")) {
      assertNotNull(input);
      var result =
          assertInstanceOf(
              FmtEvents.Finished.class,
              FmtEvents.parse(new String(input.readAllBytes(), StandardCharsets.UTF_8), 0));
      assertEquals(2, result.files());
    }
  }

  @Test
  void validatesFindingPositionsAndMembers() {
    String prefix = START + "{\"event\":\"refused\",\"findings\":[{";
    String suffix = "}]}\n";
    String finding =
        "\"code\":\"AE1000\",\"cause\":\"x\",\"message\":\"x\",\"path\":\"x\",\"line\":1,\"column\":1";
    assertInstanceOf(FmtEvents.Refused.class, FmtEvents.parse(prefix + finding + suffix, 1));
    assertInstanceOf(
        FmtEvents.Invalid.class,
        FmtEvents.parse(prefix + finding.replace("\"line\":1", "\"line\":0") + suffix, 1));
    assertInstanceOf(
        FmtEvents.Invalid.class, FmtEvents.parse(prefix + finding + ",\"unknown\":0" + suffix, 1));
    assertInstanceOf(
        FmtEvents.Refused.class,
        FmtEvents.parse(START + "{\"event\":\"refused\",\"findings\":[]}\n", 1));
  }

  @Test
  void acceptsCompletedAndFaults() {
    assertEquals(
        1,
        assertInstanceOf(
                FmtEvents.Finished.class,
                FmtEvents.parse(
                    START + "{\"event\":\"progress\",\"done\":1,\"total\":1}\n" + FINISH, 0))
            .files());
    assertInstanceOf(
        FmtEvents.EngineFailure.class,
        FmtEvents.parse(
            START
                + "{\"event\":\"failed\",\"fault\":{\"kind\":\"engine\",\"message\":\"x\",\"invariant\":\"x\"}}\n",
            3));
    assertInstanceOf(
        FmtEvents.IoFailure.class,
        FmtEvents.parse(
            START
                + "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"message\":\"x\",\"path\":\"x\"}}\n",
            4));
  }

  @Test
  void rejectsMalformedIncompleteAndContradictoryStreams() {
    for (String input :
        new String[] {
          "",
          START,
          START + FINISH.trim(),
          START + FINISH + FINISH,
          START + "{}\n",
          START + FINISH.replace("1", "1.0"),
          START + FINISH.replace("[]", "[\"x\"]"),
          START + FINISH.replace("\"files\":1", "\"files\":1,\"extra\":0"),
          START + "{bad}\n",
          START + "{\"event\":\"progress\",\"done\":1,\"total\":1}\n"
        }) {
      assertInstanceOf(FmtEvents.Invalid.class, FmtEvents.parse(input, 0), input);
    }
    assertInstanceOf(FmtEvents.Invalid.class, FmtEvents.parse(START + FINISH, 1));
    assertInstanceOf(
        FmtEvents.Invalid.class, FmtEvents.parse(START.replace("check", "rewrite") + FINISH, 0));
    assertInstanceOf(
        FmtEvents.Invalid.class,
        FmtEvents.parse(
            START
                + "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"message\":\"x\",\"path\":\"x\"}}\n",
            3));
  }

  @Test
  void rewriteModePreservesPathsAsEvidenceAndRejectsWrongShapes() {
    String start = START.replace("check", "rewrite");
    String finish =
        "{\"event\":\"finished\",\"files\":2,\"rewritten\":[\"a.ae\",\"../untrusted\"]}\n";
    var result =
        assertInstanceOf(
            FmtEvents.Finished.class, FmtEvents.parse(start + finish, 0, FmtEvents.Mode.REWRITE));
    assertEquals(java.util.List.of("a.ae", "../untrusted"), result.rewritten());
    assertInstanceOf(FmtEvents.Invalid.class, FmtEvents.parse(start + finish, 0));
    assertInstanceOf(
        FmtEvents.Invalid.class, FmtEvents.parse(START + finish, 0, FmtEvents.Mode.REWRITE));
    assertInstanceOf(
        FmtEvents.Invalid.class,
        FmtEvents.parse(start + finish.replace("\"a.ae\"", "1"), 0, FmtEvents.Mode.REWRITE));
    assertInstanceOf(
        FmtEvents.Invalid.class, FmtEvents.parse(start + finish, 1, FmtEvents.Mode.REWRITE));
  }
}
