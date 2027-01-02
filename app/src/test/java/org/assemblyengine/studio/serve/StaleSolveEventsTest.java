package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// The events of `ae --json solve --stale`, read from the Engine's own conformance cases at the
/// pinned revision (`engine/conformance/fixtures/solve-stale/<case>/events.jsonl`).
class StaleSolveEventsTest {
  private static String recorded(String name) throws IOException {
    try (InputStream in =
        StaleSolveEventsTest.class.getResourceAsStream(
            "/contracts/solve-stale/" + name + ".jsonl")) {
      return new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  @Test
  void readsACompleteRefusalFromBeforePrimaryPlaces() throws IOException {
    var input =
        recorded("cycle").lines().findFirst().orElseThrow()
            + "\n"
            + """
            {"event":"refused","result":null,"findings":[{"code":"AE2005","cause":"duplicate",
              "message":"Repeated name","explanation":{"standing":"error","category":"source",
              "summary":"Repeated name","source":null,"facts":[],"details":[],"steps":[],
              "related":[],"fixes":[],"root":null,"references":[]}}]}
            """
                .strip()
                .replace("\n", "")
            + "\n";
    var parsed = StaleSolveEvents.parse(input, 1);
    var refusal = assertInstanceOf(StaleSolveEvents.Refused.class, parsed, parsed::toString);
    assertEquals("Repeated name", refusal.findings().getFirst().message());
    assertInstanceOf(
        StaleSolveEvents.Invalid.class,
        StaleSolveEvents.parse(input.replace("\"root\":null", "\"root\":{}"), 1));
  }

  // Plant: building the set from the `job` events' order reversed fails the order assertion.
  @Test
  void aChainIsOneReviewSetInSolveOrder() throws Exception {
    var set =
        assertInstanceOf(
            StaleSolveEvents.ReviewSet.class, StaleSolveEvents.parse(recorded("chain"), 0));
    assertEquals(
        List.of("trunk", "bridge", "cut"),
        set.jobs().stream().map(StaleSolveEvents.Job::element).toList());
    for (var job : set.jobs()) {
      var result = job.result().orElseThrow();
      assertEquals(job.id(), result.job());
      assertEquals(JobClient.Outcome.DONE, result.outcome());
      assertTrue(result.edit().isPresent());
      assertTrue(result.refused().isEmpty());
    }
  }

  // Plant: treating an empty review as Invalid fails this.
  @Test
  void nothingOutOfDateIsAnEmptySet() throws Exception {
    var set =
        assertInstanceOf(
            StaleSolveEvents.ReviewSet.class,
            StaleSolveEvents.parse(recorded("nothing-pending"), 0));
    assertTrue(set.jobs().isEmpty());
  }

  // Plant: a `cycles()` that keeps every AE8029 finding, or reads the lowering's AE3003 cycle
  // findings, names a, b, d and the dependency c and fails the list below.
  @Test
  void aCycleRefusesBeforeAnyJobAndNamesEachLoop() throws Exception {
    var refused =
        assertInstanceOf(
            StaleSolveEvents.Refused.class, StaleSolveEvents.parse(recorded("cycle"), 1));
    assertTrue(refused.jobs().isEmpty());
    assertTrue(refused.ended().isEmpty());
    assertEquals(List.of("a, b", "d"), refused.cycles().stream().map(f -> f.name()).toList());
  }

  // The Engine adds the commands that choose a solver to this finding.
  @ParameterizedTest
  @CsvSource({"ambiguous, trunk", "ambiguous-after-pending, bridge"})
  void anElementWithTwoSolversRefusesTheRunAndIsNamed(String recording, String element)
      throws Exception {
    var refused =
        assertInstanceOf(
            StaleSolveEvents.Refused.class, StaleSolveEvents.parse(recorded(recording), 1));
    assertTrue(refused.jobs().isEmpty());
    var finding = refused.findings().getFirst();
    assertEquals("ambiguous_solver", finding.cause());
    assertEquals(element, finding.name());
  }

  // Plant: a parser that offers the jobs done before the stop as a set returns ReviewSet here.
  @Test
  void aStoppedJobEndsTheRunWithNoSet() throws Exception {
    var refused =
        assertInstanceOf(
            StaleSolveEvents.Refused.class, StaleSolveEvents.parse(recorded("stopped"), 1));
    var ended = refused.ended().orElseThrow();
    assertEquals("bridge", ended.element());
    assertEquals(JobClient.Outcome.STOPPED, ended.result().orElseThrow().outcome());
    assertEquals("AE8026", refused.findings().getFirst().code());
    assertEquals("stopped", refused.findings().getFirst().cause());
  }

  @Test
  void aFailedJobEndsTheRunWithNoSet() throws Exception {
    var refused =
        assertInstanceOf(
            StaleSolveEvents.Refused.class, StaleSolveEvents.parse(recorded("failed"), 1));
    var ended = refused.ended().orElseThrow();
    assertEquals("cut", ended.element());
    assertEquals(JobClient.Outcome.FAILED, ended.result().orElseThrow().outcome());
    assertEquals("solver_failed", refused.findings().getFirst().cause());
  }

  @Test
  void aCancelledRunHasNoResultToShow() throws Exception {
    var refused =
        assertInstanceOf(
            StaleSolveEvents.Refused.class, StaleSolveEvents.parse(recorded("cancelled"), 1));
    assertTrue(refused.ended().isEmpty());
    assertEquals("cancelled", refused.findings().getFirst().cause());
  }

  // Plant: dropping the order check lets a reordered set through as ReviewSet.
  @Test
  void aSetOutOfSolveOrderIsNotOffered() throws Exception {
    var lines = recorded("chain").split("\n");
    // Swap the trunk and bridge job events, so the set no longer follows them.
    var swapped =
        String.join("\n", lines[0], lines[2], lines[1], lines[3], lines[4], lines[5]) + "\n";
    assertInstanceOf(StaleSolveEvents.Invalid.class, StaleSolveEvents.parse(swapped, 0));
  }

  // Plant: accepting a review shorter than the jobs offers part of a run as the whole.
  @Test
  void aSetMissingAJobsResultIsNotOffered() throws Exception {
    var lines = recorded("chain").split("\n");
    var extra =
        String.join(
                "\n",
                lines[0],
                lines[1],
                lines[2],
                lines[3],
                lines[4],
                lines[4].replace("ea5d5112", "ffffffff").replace("\"cut\"", "\"ridge\""),
                lines[5])
            + "\n";
    assertInstanceOf(StaleSolveEvents.Invalid.class, StaleSolveEvents.parse(extra, 0));
  }

  @Test
  void anExitThatDoesNotMatchTheEndIsNotTrusted() throws Exception {
    assertInstanceOf(StaleSolveEvents.Invalid.class, StaleSolveEvents.parse(recorded("chain"), 1));
    assertInstanceOf(
        StaleSolveEvents.Invalid.class, StaleSolveEvents.parse(recorded("stopped"), 0));
    assertInstanceOf(
        StaleSolveEvents.Invalid.class, StaleSolveEvents.parse(recorded("chain").strip(), 0));
  }

  @Test
  void aSingleSolveIsNotReadAsASet() throws Exception {
    var single = recorded("chain").replace("\"stale\":true", "\"stale\":false");
    assertInstanceOf(StaleSolveEvents.Invalid.class, StaleSolveEvents.parse(single, 0));
  }

  private static List<StaleSolveEvents.Progress> progress(String output) {
    var seen = new java.util.ArrayList<StaleSolveEvents.Progress>();
    StaleSolveEvents.Progress now = null;
    for (var line : output.strip().split("\\n")) {
      var next =
          StaleSolveEvents.progress(
              now,
              org.assemblyengine.studio.json.Json.object(
                  org.assemblyengine.studio.json.Json.parse(line)));
      if (next != null && !next.equals(now)) seen.add(next);
      now = next;
    }
    return seen;
  }

  // Plants: counting every event as a job numbers bridge's step as job 3; a progress event that
  // starts a new job forgets which element runs. In the recording the step is bridge's.
  @Test
  void progressFollowsEachJobAndItsOwnStep() throws Exception {
    assertEquals(
        List.of(
            new StaleSolveEvents.Progress("trunk", 1, -1, -1),
            new StaleSolveEvents.Progress("bridge", 2, -1, -1),
            new StaleSolveEvents.Progress("bridge", 2, 1, 1),
            new StaleSolveEvents.Progress("cut", 3, -1, -1)),
        progress(recorded("chain")));
    assertEquals(List.of(), progress(recorded("nothing-pending")));
  }

  // Plant: reading only complete runs gives no jobs for output cut off by a stop.
  @Test
  void aStoppedRunStillNamesTheJobsItStarted() throws Exception {
    var cut = recorded("cancelled");
    cut = cut.substring(0, cut.indexOf("{\"event\":\"refused\"")) + "{\"done\":";
    assertEquals(
        List.of("trunk", "bridge"),
        StaleSolveEvents.started(cut).stream().map(StaleSolveEvents.Job::element).toList());
    assertEquals(List.of(), StaleSolveEvents.started(""));
  }
}
