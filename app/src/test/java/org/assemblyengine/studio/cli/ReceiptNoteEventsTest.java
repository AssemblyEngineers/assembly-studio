package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class ReceiptNoteEventsTest {
  private static final String PLAN = "p-0123456789abcdef";
  private static final String START =
      "{\"event\":\"started\",\"command\":\"receipt note\",\"plan_id\":\"" + PLAN + "\"}\n";
  private static final String FINISHED =
      "{\"event\":\"finished\",\"plan_id\":\""
          + PLAN
          + "\",\"path\":\".ae/reviews/"
          + PLAN
          + ".json\"}\n";

  @Test
  void acceptsCapturedRuntimeSuccess() throws Exception {
    try (var input = getClass().getResourceAsStream("/cli/receipt-note/runtime-success.jsonl")) {
      assertNotNull(input);
      String output = new String(input.readAllBytes(), StandardCharsets.UTF_8);
      var result =
          assertInstanceOf(
              ReceiptNoteEvents.Finished.class,
              ReceiptNoteEvents.parse(output, 0, "p-5160af9d302b9546"));
      assertEquals(".ae/reviews/p-5160af9d302b9546.json", result.path());
    }
  }

  // The following adverse streams are synthetic parser controls.
  @Test
  void bindsIdentityPathAndExit() {
    assertInstanceOf(
        ReceiptNoteEvents.Finished.class, ReceiptNoteEvents.parse(START + FINISHED, 0, PLAN));
    for (String stream :
        new String[] {
          START + FINISHED.replace(".ae/reviews/", ".ae/plans/"),
          START + FINISHED.replace(PLAN, "p-1111111111111111"),
          START + FINISHED.trim(),
          START,
          START + "{\"event\":\"refused\",\"findings\":[]}\n" + FINISHED,
          START + FINISHED + FINISHED,
          START.replace(PLAN, "p-1111111111111111") + FINISHED
        })
      assertInstanceOf(ReceiptNoteEvents.Invalid.class, ReceiptNoteEvents.parse(stream, 0, PLAN));
    assertInstanceOf(
        ReceiptNoteEvents.Invalid.class, ReceiptNoteEvents.parse(START + FINISHED, 1, PLAN));
  }

  @Test
  void validatesRefusalAndFaults() {
    assertInstanceOf(
        ReceiptNoteEvents.Refused.class,
        ReceiptNoteEvents.parse(START + "{\"event\":\"refused\",\"findings\":[]}\n", 1, PLAN));
    assertInstanceOf(
        ReceiptNoteEvents.EngineFailure.class,
        ReceiptNoteEvents.parse(
            START
                + "{\"event\":\"failed\",\"fault\":{\"kind\":\"engine\",\"invariant\":\"x\",\"message\":\"bad\"}}\n",
            3,
            PLAN));
    assertInstanceOf(
        ReceiptNoteEvents.IoFailure.class,
        ReceiptNoteEvents.parse(
            START
                + "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"path\":\"x\",\"message\":\"bad\"}}\n",
            4,
            PLAN));
    assertInstanceOf(
        ReceiptNoteEvents.Invalid.class,
        ReceiptNoteEvents.parse(START + "{\"event\":\"refused\",\"findings\":[]}\n", 0, PLAN));
  }
}
