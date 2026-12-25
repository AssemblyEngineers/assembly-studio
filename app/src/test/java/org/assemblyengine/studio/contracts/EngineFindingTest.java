package org.assemblyengine.studio.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EngineFindingTest {
  private static final Map<String, Object> STEP =
      Map.of("text", "Solve trunk with lay.", "example", "ae solve trunk --solver lay");

  private static EngineFinding with(Object steps) {
    var finding = new HashMap<String, Object>();
    finding.put("code", "AE8029");
    finding.put("cause", "ambiguous_solver");
    finding.put("message", "The pending solves cannot run.");
    finding.put("name", "trunk");
    finding.put("steps", steps);
    return EngineFinding.parse(finding);
  }

  @Test
  void readsAFindingThatOffersCommands() {
    assertEquals("trunk", with(List.of(STEP, STEP)).name());
  }

  @Test
  void refusesCommandsThatTheContractDoesNotAllow() {
    for (Object steps :
        List.of(
            "steps",
            List.of(STEP),
            List.of(STEP, "step"),
            List.of(STEP, Map.of("text", "Solve trunk.")),
            List.of(STEP, Map.of("text", "", "example", "ae solve trunk")),
            List.of(STEP, Map.of("text", "Solve", "example", "ae solve", "more", "x"))))
      assertThrows(IllegalArgumentException.class, () -> with(steps), steps.toString());
  }
}
