package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class PlanEventsTest {
  // Engine a62c79b1 conformance/fixtures/plan/planned-json/stdout.txt.
  private static final String START =
      "{\"command\":\"plan\",\"event\":\"started\",\"registry\":\"0fd2\",\"snapshot\":\"bda5\"}\n";
  private static final String FINISH =
      "{\"event\":\"finished\",\"findings\":[],\"path\":\".ae/plans/p-5160af9d302b9546\",\"plan_id\":\"p-5160af9d302b9546\"}\n";
  private static final String FINDING = "{\"code\":\"AE5000\",\"cause\":\"x\",\"message\":\"x\"}";

  private PlanEvents.Result parse(String output, int exit) {
    return PlanEvents.parse(output, exit, "sha256:bda5", "0fd2");
  }

  @Test
  void acceptsRuntimeCaptureMatchingPinnedConformance() throws Exception {
    try (var input = getClass().getResourceAsStream("/cli/plan/runtime-success.jsonl")) {
      assertNotNull(input);
      String output = new String(input.readAllBytes(), StandardCharsets.UTF_8);
      assertEquals(START + FINISH, output);
      assertInstanceOf(PlanEvents.Finished.class, parse(output, 0));
      assertInstanceOf(
          PlanEvents.Invalid.class,
          parse(output.replace(START, START.replace("{", "{\"extra\":1,")), 0));
      assertInstanceOf(
          PlanEvents.Invalid.class,
          parse(output.replace(FINISH, FINISH.replace("{", "{\"extra\":1,")), 0));
    }
  }

  /// Elements whose cells are already in place are counted as a result, never as findings.
  @Test
  void elementsAlreadyInTheWorldAreCountedApartFromFindings() {
    var inPlace =
        new org.assemblyengine.studio.contracts.EngineFinding(
            "AE5007",
            "nothing_written",
            "a wrote nothing: nothing_written.",
            null,
            null,
            null,
            "a");
    var other =
        new org.assemblyengine.studio.contracts.EngineFinding(
            "AE5007",
            "nothing_written",
            "b wrote nothing: nothing_written.",
            null,
            null,
            null,
            "b");
    var problem =
        new org.assemblyengine.studio.contracts.EngineFinding(
            "AE5000", "x", "x", null, null, null, "c");
    assertEquals("No findings.", new PlanEvents.Finished("p", "x", java.util.List.of()).counted());
    assertEquals(
        "2 elements are already in the world.",
        new PlanEvents.Finished("p", "x", java.util.List.of(inPlace, other))
            .released(false)
            .counted());
    assertEquals(
        "1 finding. 1 element is already in the world.",
        new PlanEvents.Finished("p", "x", java.util.List.of(inPlace, problem))
            .released(false)
            .counted());
    assertEquals(
        java.util.List.of(problem),
        new PlanEvents.Finished("p", "x", java.util.List.of(inPlace, problem))
            .released(false)
            .problems());
    // A plan that also releases an element keeps the warning and says what the rename does.
    var renamed = new PlanEvents.Finished("p", "x", java.util.List.of(inPlace), true);
    assertEquals(java.util.List.of(inPlace), renamed.problems());
    assertEquals("1 finding. " + PlanEvents.RENAMED, renamed.counted());
  }

  @Test
  void acceptsFinishedWithFindingsAndRefusal() {
    var finished = assertInstanceOf(PlanEvents.Finished.class, parse(START + FINISH, 0));
    assertEquals("p-5160af9d302b9546", finished.planId());
    var withFinding =
        assertInstanceOf(
            PlanEvents.Finished.class, parse(START + FINISH.replace("[]", "[" + FINDING + "]"), 0));
    assertEquals("AE5000", withFinding.findings().get(0).code());
    assertInstanceOf(
        PlanEvents.Refused.class,
        parse(START + "{\"event\":\"refused\",\"findings\":[" + FINDING + "]}\n", 1));
  }

  @Test
  void recordsWhenAPlanWaitsForPendingSolves() {
    var result =
        assertInstanceOf(
            PlanEvents.Refused.class,
            parse(
                START
                    + """
                    {"event":"refused","reason":"needs_solve","findings":[{"code":"AE3005","cause":"stale","name":"grade","message":"The solved data for grade is stale.","standing":"pending"}]}
                    """,
                1));
    assertTrue(result.needsSolve());
    assertEquals("Solve grade first.", result.solveNextStep());
    var road =
        new org.assemblyengine.studio.contracts.EngineFinding(
            "AE3005", "absent", "The solved data for road is missing.", null, null, null, "road");
    var both =
        new PlanEvents.Refused(java.util.List.of(result.findings().getFirst(), road, road), true);
    assertEquals("Solve grade and road first.", both.solveNextStep());
  }

  @Test
  void acceptsFaultsOnlyWithTheirExit() {
    String engine =
        "{\"event\":\"failed\",\"fault\":{\"kind\":\"engine\",\"message\":\"x\",\"invariant\":\"x\"}}\n";
    String io =
        "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"message\":\"x\",\"path\":\"x\"}}\n";
    assertInstanceOf(PlanEvents.EngineFailure.class, parse(START + engine, 3));
    assertInstanceOf(PlanEvents.IoFailure.class, parse(START + io, 4));
    assertInstanceOf(PlanEvents.Invalid.class, parse(START + engine, 4));
    assertInstanceOf(PlanEvents.Invalid.class, parse(START + io, 3));
    assertInstanceOf(PlanEvents.Invalid.class, parse(START + io.replace("io", "other"), 4));
  }

  @Test
  void rejectsMalformedIncompleteAndContradictoryStreams() {
    for (String input :
        new String[] {
          "",
          START,
          START + FINISH.trim(),
          START + FINISH + FINISH,
          START + "{\"event\":\"progress\",\"done\":1,\"total\":1}\n" + FINISH,
          START + "{bad}\n",
          START + "{}\n",
          START + FINISH.replace("[]", "null"),
          START + FINISH.replace("[]", "[{}]"),
          START + FINISH.replace("\"event\":\"finished\"", "\"event\":\"finished\",\"extra\":0"),
          START + FINISH.replace(".ae/plans/", "../"),
          START
              + FINISH.replace("p-5160af9d302b9546\",\"plan_id", "p-5160af9d302b9547\",\"plan_id"),
          START.replace("bda5", "BDA5") + FINISH,
          START.replace("bda5", "sha256:bda5") + FINISH,
          START.replace("bda5", "bda6") + FINISH,
          START.replace("started", "finished") + FINISH,
          START.replace("0fd2", "ffff") + FINISH,
          START + FINISH.replace("p-5160af9d302b9546", "p-invalid"),
          "[]\n" + FINISH,
          START.replace("plan", "fmt") + FINISH
        }) {
      assertInstanceOf(PlanEvents.Invalid.class, parse(input, 0), input);
    }
    assertInstanceOf(PlanEvents.Invalid.class, parse(START + FINISH, 1));
    assertInstanceOf(PlanEvents.Invalid.class, parse(null, 0));
    assertInstanceOf(PlanEvents.Invalid.class, PlanEvents.parse(START + FINISH, 0, null, "0fd2"));
    assertInstanceOf(PlanEvents.Invalid.class, PlanEvents.parse(START + FINISH, 0, "", "0fd2"));
    assertInstanceOf(PlanEvents.Invalid.class, PlanEvents.parse(START + FINISH, 0, "bda5", "0fd3"));
    assertInstanceOf(
        PlanEvents.Invalid.class, parse(START + "{\"event\":\"refused\",\"findings\":[]}\n", 0));
  }
}
