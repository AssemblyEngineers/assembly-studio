package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The `warned` event of a sandbox apply: the engine sends it directly after the start, when the
/// live server's settings differ or cannot be read, and then goes on.
class WarnedStreamsTest {
  private static final String PLAN = "p-fa33de085ac59a25";
  private static final String STAGED = "p-7ec90a3f5aa5d8b2";
  private static final List<String> SETTINGS =
      List.of("AE6004 random_tick_speed", "AE6004 tile_drops");
  private static final String REHEARSED =
      "{\"cells\":256,\"event\":\"finished\",\"plan_id\":\"" + PLAN + "\"}\n";

  private static String fixture(String name) throws Exception {
    try (var in = WarnedStreamsTest.class.getResourceAsStream("/cli/mutation/" + name + ".jsonl")) {
      assertNotNull(in, name);
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private static String line(String name, int index) throws Exception {
    return fixture(name).lines().toList().get(index) + "\n";
  }

  private static MutationOutcome.Result interpret(
      String stdout, int exit, MutationReview.Mode mode, String input) {
    ProcessRunner.Result process =
        exit == 0
            ? new ProcessRunner.Completed(stdout, "", ProcessLifecycleFixtures.exited())
            : new ProcessRunner.Nonzero(exit, stdout, "", ProcessLifecycleFixtures.exited());
    return MutationOutcome.interpret(
        new MutationRuns.Observation(process, null, false, false, false), mode, input, "sandbox");
  }

  private static MutationEvents.Evidence parse(String stdout, MutationReview.Mode mode, String id) {
    return MutationEvents.parse(stdout, OptionalInt.of(0), mode, id, "sandbox", true);
  }

  private static List<String> named(List<EngineFinding> findings) {
    return findings.stream().map(f -> f.code() + " " + f.cause()).toList();
  }

  @Test
  void anApplyThatWarnedAndFinishedSucceeded() throws Exception {
    var outcome =
        interpret(fixture("apply-warned-settings-json"), 0, MutationReview.Mode.APPLY, PLAN);
    assertEquals(MutationOutcome.Status.REPORTED_SUCCESS, outcome.status());
    assertEquals(MutationOutcome.Completeness.COMPLETE, outcome.completeness());
    assertEquals(SETTINGS, named(outcome.reportedEvents().warnings()));
    assertEquals("r-000000000001", outcome.reportedEvents().reportedTerminal().receiptId());
  }

  @Test
  void aRefusalAfterAWarningKeepsBoth() throws Exception {
    var outcome =
        interpret(fixture("apply-warned-then-refused-made-up"), 1, MutationReview.Mode.APPLY, PLAN);
    assertEquals(MutationOutcome.Status.REPORTED_REFUSAL, outcome.status());
    assertEquals(SETTINGS, named(outcome.reportedEvents().warnings()));
    assertEquals(
        List.of("AE6007 expectation_failed", "AE6019 changed"),
        named(outcome.reportedEvents().reportedTerminal().findings()));
  }

  @Test
  void aStreamThatStopsAfterAWarningStillSaysWhatItWarnedOf() throws Exception {
    var cut = line("apply-warned-settings-json", 0) + line("apply-warned-settings-json", 1);
    var events = parse(cut, MutationReview.Mode.APPLY, PLAN);
    assertEquals(MutationEvents.Status.INCOMPLETE, events.status());
    assertEquals(SETTINGS, named(events.warnings()));
  }

  @Test
  void aWarningIsRefusedAnywhereTheContractDoesNotPutOne() throws Exception {
    var start = line("apply-warned-settings-json", 0);
    var warned = line("apply-warned-settings-json", 1);
    var end = line("apply-warned-settings-json", 2);
    var stage = line("apply-applied-staged-json", 1);
    var staged = line("apply-applied-staged-json", 0);
    var apply = MutationReview.Mode.APPLY;
    for (var bad :
        List.of(
            start + warned + warned + end,
            start + end + warned,
            start + "{\"event\":\"warned\",\"findings\":[]}\n" + end,
            start + warned.replace("\"event\":\"warned\"", "\"at\":1,\"event\":\"warned\"") + end))
      assertEquals(MutationEvents.Status.INCOMPLETE, parse(bad, apply, PLAN).status(), bad);
    var afterAStage = staged + stage + warned;
    var late = parse(afterAStage, apply, STAGED);
    assertEquals(MutationEvents.Status.INCOMPLETE, late.status());
    assertEquals(1, late.reportedStages().size());
    assertEquals(List.of(), late.warnings());
    // A rollback compares no settings, so it never warns.
    var reversed = fixture("rollback-rolled-back-json");
    assertEquals(
        MutationEvents.Status.COMPLETE_SUCCESS,
        parse(reversed, MutationReview.Mode.ROLLBACK, "r-000000000001").status());
    var rollback = reversed.replaceFirst("\n", "\n" + warned);
    var refused = parse(rollback, MutationReview.Mode.ROLLBACK, "r-000000000001");
    assertEquals(MutationEvents.Status.INCOMPLETE, refused.status());
    assertEquals(List.of(), refused.warnings());
  }

  @Test
  void stagedProgressGoesOnPastAWarning() throws Exception {
    var warned = line("apply-warned-settings-json", 1);
    var lines = fixture("apply-applied-staged-json").lines().toList();
    var progress = new StageProgress(STAGED, "sandbox", 2);
    progress.accept((lines.get(0) + "\n" + warned).getBytes(StandardCharsets.UTF_8));
    progress.accept((lines.get(1) + "\n").getBytes(StandardCharsets.UTF_8));
    assertEquals(1, progress.finished());
    progress.accept((lines.get(2) + "\n").getBytes(StandardCharsets.UTF_8));
    assertEquals(2, progress.finished());
    var twice = new StageProgress(STAGED, "sandbox", 2);
    twice.accept(
        (lines.get(0) + "\n" + warned + warned + lines.get(1) + "\n")
            .getBytes(StandardCharsets.UTF_8));
    assertEquals(0, twice.finished());
  }

  private static ApplyDryRunEvents.Result rehearse(String stdout, int exit) {
    return ApplyDryRunEvents.parse(stdout, exit, "sandbox", PLAN);
  }

  @Test
  void aDryRunKeepsItsWarningsHoweverItEnds() throws Exception {
    var start = line("apply-warned-settings-json", 0);
    var warned = line("apply-warned-settings-json", 1);
    var passed =
        assertInstanceOf(
            ApplyDryRunEvents.Rehearsed.class, rehearse(start + warned + REHEARSED, 0));
    assertEquals(SETTINGS, named(passed.warnings()));
    var refused =
        start + warned + line("apply-failed-not-put-back-json", 1).replace("AE6007", "AE6001");
    assertEquals(
        SETTINGS,
        named(assertInstanceOf(ApplyDryRunEvents.Refused.class, rehearse(refused, 1)).warnings()));
    var failed =
        start
            + warned
            + "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"message\":\"m\",\"path\":\"p\"}}\n";
    assertEquals(
        SETTINGS,
        named(assertInstanceOf(ApplyDryRunEvents.Failure.class, rehearse(failed, 4)).warnings()));
    for (var bad :
        List.of(
            start + warned + warned + REHEARSED,
            start + REHEARSED + warned,
            start + "{\"event\":\"warned\",\"findings\":[]}\n" + REHEARSED,
            start + warned))
      assertInstanceOf(ApplyDryRunEvents.Invalid.class, rehearse(bad, 0), bad);
  }

  @Test
  void aDryRunShowsItsWarningsAfterItsResultWithoutChangingIt(@TempDir Path temporary)
      throws Exception {
    var output =
        line("apply-warned-settings-json", 0) + line("apply-warned-settings-json", 1) + REHEARSED;
    var engine = temporary.resolve("ae");
    Files.writeString(engine, "#!/bin/sh\nprintf '%s' '" + output + "'\n");
    assertTrue(engine.toFile().setExecutable(true));
    var report =
        new ApplyDryRun()
            .run(
                ApplyDryRun.invocation(
                    engine, temporary, temporary.resolve("config"), "sandbox", PLAN));
    var warnings =
        "\nEngine warning: The sandbox differs from the live server live in random_tick_speed."
            + "\nEngine warning: The sandbox differs from the live server live in tile_drops.";
    assertEquals(new CommandReport.DryRun(256), report.observation());
    assertTrue(report.headline().startsWith("Dry run passed"), report.headline());
    assertTrue(report.headline().endsWith(warnings), report.headline());
    assertTrue(report.summary().contains(warnings), report.summary());
  }
}
