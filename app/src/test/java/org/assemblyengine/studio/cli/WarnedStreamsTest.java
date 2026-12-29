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

/// The `warned` event, after which the engine goes on. A sandbox apply sends it once, directly
/// after the start, when the live server's settings differ or cannot be read. A rollback sends it
/// each time it has to expect exactly what it read, before the outcome that follows from that.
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
  }

  /// The warning of a rollback that could not expect running water where the receipt allows it.
  private static String fellBack(String receipt, String cause) {
    return "{\"event\":\"warned\",\"findings\":[{\"cause\":\""
        + cause
        + "\",\"code\":\"AE6021\",\"message\":\"Rollback uses exact expectations ("
        + cause
        + ").\",\"path\":\"receipts/"
        + receipt
        + "\"}]}\n";
  }

  private static String refusal(String receipt) {
    return "{\"event\":\"refused\",\"findings\":[{\"cause\":\"expectation_failed\","
        + "\"code\":\"AE6007\",\"message\":\"The transaction failed.\",\"path\":\"receipts/"
        + receipt
        + "\"}]}\n";
  }

  @Test
  void aSandboxRollbackThatWarnedSucceeded() throws Exception {
    var warned = fellBack("r-000000000001", "no_record");
    var stream = fixture("rollback-rolled-back-json").replaceFirst("\n", "\n" + warned);
    var outcome = interpret(stream, 0, MutationReview.Mode.ROLLBACK, "r-000000000001");
    assertEquals(MutationOutcome.Status.REPORTED_SUCCESS, outcome.status());
    assertEquals(List.of("AE6021 no_record"), named(outcome.reportedEvents().warnings()));
    assertEquals("r-000000000002", outcome.reportedEvents().reportedTerminal().receiptId());
  }

  @Test
  void aLiveRollbackKeepsTheWarningOfEachTransactionItSent() throws Exception {
    var warned = fellBack("r-000000000001", "too_large");
    var stream =
        fixture("rollback-live-rolled-back-left-json").replaceFirst("\n", "\n" + warned + warned);
    var events =
        MutationEvents.parse(
            stream,
            OptionalInt.of(0),
            MutationReview.Mode.ROLLBACK,
            "r-000000000001",
            "live",
            true);
    assertEquals(MutationEvents.Status.COMPLETE_SUCCESS, events.status());
    assertEquals(List.of("AE6021 too_large", "AE6021 too_large"), named(events.warnings()));
    assertTrue(!events.reportedTerminal().left().isEmpty());
  }

  @Test
  void aStagedRollbackWarnsBeforeEachStageItAffects() throws Exception {
    var lines = fixture("rollback-rolled-back-stages-json").lines().map(l -> l + "\n").toList();
    var stream =
        lines.get(0)
            + fellBack("r-000000000002", "no_record")
            + lines.get(1)
            + fellBack("r-000000000001", "too_large")
            + lines.get(2)
            + lines.get(3);
    var events = parse(stream, MutationReview.Mode.ROLLBACK_STAGED, "r-000000000002");
    assertEquals(MutationEvents.Status.COMPLETE_SUCCESS, events.status());
    assertEquals(List.of("AE6021 no_record", "AE6021 too_large"), named(events.warnings()));
    assertEquals(2, events.reportedStages().size());
  }

  @Test
  void aRollbackRefusedOrFailedAfterAWarningKeepsBoth() throws Exception {
    var single =
        line("rollback-rolled-back-json", 0)
            + fellBack("r-000000000001", "no_record")
            + refusal("r-000000000003");
    var outcome = interpret(single, 1, MutationReview.Mode.ROLLBACK, "r-000000000001");
    assertEquals(MutationOutcome.Status.REPORTED_REFUSAL, outcome.status());
    assertEquals(List.of("AE6021 no_record"), named(outcome.reportedEvents().warnings()));
    assertEquals(
        List.of("AE6007 expectation_failed"),
        named(outcome.reportedEvents().reportedTerminal().findings()));
    var staged =
        line("rollback-rolled-back-stages-json", 0)
            + line("rollback-rolled-back-stages-json", 1)
            + fellBack("r-000000000001", "no_record");
    var failed =
        "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"message\":\"m\",\"path\":\"p\"}}\n";
    for (var end : List.of(refusal("r-000000000004"), failed)) {
      int exit = end.equals(failed) ? 4 : 1;
      var events =
          MutationEvents.parse(
              staged + end,
              OptionalInt.of(exit),
              MutationReview.Mode.ROLLBACK_STAGED,
              "r-000000000002",
              "sandbox",
              true);
      assertEquals(
          exit == 1 ? MutationEvents.Status.REFUSED : MutationEvents.Status.FAULT, events.status());
      assertEquals(List.of("AE6021 no_record"), named(events.warnings()));
      assertEquals(1, events.reportedStages().size());
    }
  }

  @Test
  void aRollbackWarningIsRefusedWhereTheEngineCannotPutOne() throws Exception {
    var warned = fellBack("r-000000000001", "no_record");
    var single = fixture("rollback-rolled-back-json");
    var mode = MutationReview.Mode.ROLLBACK;
    for (var bad :
        List.of(
            single + warned,
            warned + single,
            single.replaceFirst("\n", "\n{\"event\":\"warned\",\"findings\":[]}\n"),
            single.replaceFirst("\n", "\n" + warned.replace("{\"event\"", "{\"at\":1,\"event\""))))
      assertEquals(
          MutationEvents.Status.INCOMPLETE, parse(bad, mode, "r-000000000001").status(), bad);
    // A staged run ends with its last stage's event, so no warning stands between the two.
    var lines = fixture("rollback-rolled-back-stages-json").lines().map(l -> l + "\n").toList();
    var trailing = lines.get(0) + lines.get(1) + lines.get(2) + warned + lines.get(3);
    var events = parse(trailing, MutationReview.Mode.ROLLBACK_STAGED, "r-000000000002");
    assertEquals(MutationEvents.Status.INCOMPLETE, events.status());
    assertEquals(2, events.reportedStages().size());
  }

  @Test
  void theMostStagesEachWithAWarningAreRead() {
    int most = MutationRecovery.MAX_STAGES;
    var stream =
        new StringBuilder(
            "{\"command\":\"rollback\",\"event\":\"started\",\"receipt_id\":\""
                + receipt(most)
                + "\",\"server\":\"sandbox\"}\n");
    for (int stage = most - 1; stage >= 0; stage--) {
      var made = receipt(most + 1 + stage);
      stream
          .append(fellBack(receipt(stage + 1), "no_record"))
          .append("{\"cells\":1,\"event\":\"stage_finished\",\"path\":\"receipts/")
          .append(made)
          .append("\",\"receipt_id\":\"")
          .append(made)
          .append("\",\"rolls_back\":\"")
          .append(receipt(stage + 1))
          .append("\",\"stage\":")
          .append(stage)
          .append("}\n");
    }
    stream
        .append("{\"cells\":")
        .append(most)
        .append(",\"event\":\"finished\",\"rolls_back\":\"")
        .append(receipt(most))
        .append("\"}\n");
    var events = parse(stream.toString(), MutationReview.Mode.ROLLBACK_STAGED, receipt(most));
    assertEquals(MutationEvents.Status.COMPLETE_SUCCESS, events.status(), events.reason());
    assertEquals(most, events.reportedStages().size());
    assertEquals(most, events.warnings().size());
  }

  private static String receipt(int number) {
    return "r-%012d".formatted(number);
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
