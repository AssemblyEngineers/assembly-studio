package org.assemblyengine.studio.workspace.worldchange;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationEvidence;
import org.assemblyengine.studio.cli.MutationOutcome;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.MutationRuns.ReadChoice;
import org.assemblyengine.studio.cli.MutationTestRuns;
import org.assemblyengine.studio.cli.ProcessLifecycleFixtures;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.serve.RollbackComparison;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Phase;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;
import org.assemblyengine.studio.workspace.worldchange.RunOutcome.Cause;
import org.assemblyengine.studio.workspace.worldchange.RunOutcome.Pending;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// How each way a command can end is classified, with no window involved. The runs are real runs of
/// a controlled command against a disposable site.
class RunOutcomeTest {
  private static final BiFunction<MutationReview, MutationOutcome.Result, MutationEvidence.Result>
      AGREE = (review, outcome) -> evidence(MutationEvidence.Status.CONSISTENT),
      DISAGREE = (review, outcome) -> evidence(MutationEvidence.Status.UNKNOWN);

  private static MutationEvidence.Result evidence(MutationEvidence.Status status) {
    return new MutationEvidence.Result(
        Instant.parse("2026-07-03T18:10:00Z"),
        status,
        "reason",
        null,
        null,
        List.of(),
        List.of(),
        List.of());
  }

  private static String started(String plan) {
    return "{\"event\":\"started\",\"command\":\"apply\",\"server\":\"sandbox\",\"plan_id\":\""
        + plan
        + "\"}\n";
  }

  private static String finished(String plan) {
    return started(plan)
        + "{\"event\":\"finished\",\"plan_id\":\""
        + plan
        + "\",\"receipt_id\":\"r-000000000001\",\"path\":\"receipts/r-000000000001\","
        + "\"cells\":2}\n";
  }

  private static String stage(String plan) {
    return started(plan)
        + "{\"event\":\"stage_finished\",\"stage\":1,\"receipt_id\":\"r-000000000001\","
        + "\"path\":\"receipts/r-000000000001\",\"plan_id\":\""
        + plan
        + "\",\"cells\":2}\n";
  }

  private static ProcessRunner.Evidence cutOff(String stdout) {
    return new ProcessRunner.Evidence(
        OptionalInt.empty(), stdout.getBytes(StandardCharsets.UTF_8), new byte[0]);
  }

  private record Ran(MutationRuns.Run run, StagedOperationFixture fixture) {}

  private static Ran ran(
      Path temporary,
      Function<String, ProcessRunner.Result> process,
      BiFunction<MutationReview, MutationOutcome.Result, MutationEvidence.Result> inspections,
      ReadChoice choice,
      boolean cancelBeforeStart)
      throws Exception {
    var fixture = new StagedOperationFixture(temporary);
    var plan = fixture.savePlan(7, 7);
    var gate = new CountDownLatch(1);
    var runs =
        MutationTestRuns.create(
            () -> {
              if (cancelBeforeStart)
                try {
                  gate.await();
                } catch (InterruptedException interrupted) {
                  Thread.currentThread().interrupt();
                }
              return new MutationRuns.Command() {
                public ProcessRunner.Result run(Invocation invocation) {
                  return process.apply(plan.id());
                }

                public void cancel() {}
              };
            },
            Duration.ofMinutes(1),
            inspections);
    var review =
        MutationReview.capture(
            MutationReview.Mode.APPLY,
            fixture.engines.current().orElseThrow(),
            fixture.site,
            fixture.config,
            "sandbox",
            plan.id());
    var run = runs.submit(review, choice, Runnable::run, settled -> {});
    if (cancelBeforeStart) {
      run.cancel();
      gate.countDown();
    }
    run.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);
    return new Ran(run, fixture);
  }

  private static MutationRuns.Run settled(
      Path temporary,
      Function<String, ProcessRunner.Result> process,
      BiFunction<MutationReview, MutationOutcome.Result, MutationEvidence.Result> inspections)
      throws Exception {
    return ran(temporary, process, inspections, ReadChoice.NONE, false).run();
  }

  private static ProcessRunner.Result exited(String stdout) {
    return new ProcessRunner.Completed(stdout, "", ProcessLifecycleFixtures.exited());
  }

  @Test
  void completionThatTheSavedReceiptsConfirmIsDoneButNotYetVerified(@TempDir Path temporary)
      throws Exception {
    var run = settled(temporary, plan -> exited(finished(plan)), AGREE);
    var outcome = RunOutcome.of(run, null);
    assertEquals(new RunOutcome.VerificationPending(Pending.NOT_REVIEWED), outcome);
    assertEquals(RunOutcome.Tone.INFO, outcome.tone());
    assertFalse(outcome.recoveryAvailable());
    assertEquals(List.of("r-000000000001"), CompletionEvidence.of(run).reportedReceipts());
  }

  @Test
  void completionThatTheSavedReceiptsDoNotConfirmIsUnknownAndOffersRecovery(@TempDir Path temporary)
      throws Exception {
    var run = settled(temporary, plan -> exited(finished(plan)), DISAGREE);
    var outcome = RunOutcome.of(run, null);
    assertEquals(
        new RunOutcome.WorldUnknown(Cause.RECORDS_DISAGREE, RecoveryEligibility.RECORDS_DISAGREE),
        outcome);
    assertTrue(outcome.recoveryAvailable());
    assertEquals(RunOutcome.Tone.WARN, outcome.tone());
  }

  @Test
  void aRefusalOrFailureLeavesTheWorldUnknown(@TempDir Path temporary) throws Exception {
    var refused =
        settled(
            Files.createDirectory(temporary.resolve("a")),
            plan ->
                new ProcessRunner.Nonzero(
                    1,
                    started(plan)
                        + "{\"event\":\"refused\",\"findings\":[{\"code\":\"AE6007\","
                        + "\"cause\":\"test\",\"message\":\"No.\"}]}\n",
                    "",
                    ProcessLifecycleFixtures.exited()),
            AGREE);
    assertEquals(
        new RunOutcome.WorldUnknown(Cause.ENGINE_REFUSED, RecoveryEligibility.NOT_NEEDED),
        RunOutcome.of(refused, null));
    assertEquals(RunOutcome.Tone.ERROR, RunOutcome.of(refused, null).tone());
  }

  /// The refusal of a command that found the cells of the change `settled` when it settled it.
  private static ProcessRunner.Result settledRefusal(
      String command, String key, String input, String settled) {
    var start =
        "{\"event\":\"started\",\"command\":\"%s\",\"server\":\"sandbox\",\"%s\":\"%s\"}\n"
            .formatted(command, key, input);
    var refused =
        "{\"event\":\"refused\",\"findings\":[{\"code\":\"AE6019\",\"cause\":\"changed\","
            + "\"message\":\"Left.\",\"name\":\"%s\",\"cells\":[[1,0,0]]}]}\n";
    return new ProcessRunner.Nonzero(
        1, start + refused.formatted(settled), "", ProcessLifecycleFixtures.exited());
  }

  /// A run of `mode` on a site whose records say three changes went to `recorded`, ending with the
  /// cells of the change `settled` left.
  private static MutationRuns.Run settledOn(
      Path temporary, MutationReview.Mode mode, String recorded, String settled) throws Exception {
    var fixture = new StagedOperationFixture(temporary);
    var applied = fixture.savePlan(27, 10, 10, 7);
    fixture.saveApplied(applied, 10, 10, 7);
    for (var id : List.of("r-000000000001", "r-000000000002", "r-000000000003")) {
      var record = fixture.site.resolve("receipts/" + id + "/receipt.json");
      Files.writeString(
          record, Files.readString(record).replace("\"sandbox\"", "\"" + recorded + "\""));
    }
    boolean apply = mode == MutationReview.Mode.APPLY;
    var input = apply ? fixture.savePlan(7, 7).id() : "r-000000000003";
    var result =
        settledRefusal(
            apply ? "apply" : "rollback", apply ? "plan_id" : "receipt_id", input, settled);
    var runs =
        MutationTestRuns.create(
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    return result;
                  }

                  public void cancel() {}
                },
            Duration.ofMinutes(1),
            MutationEvidence::inspect);
    var run =
        runs.submit(
            MutationReview.capture(
                mode,
                fixture.engines.current().orElseThrow(),
                fixture.site,
                fixture.config,
                "sandbox",
                input));
    run.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);
    return run;
  }

  private static String guidance(RunOutcome outcome, MutationRuns.Run run) {
    return outcome.guidance(RunOutcome.Subject.of(run), ReadChoice.NONE, Optional.empty());
  }

  @Test
  void aSettledEarlierChangeIsAWarningWithNoStepThatNamesOnlyTheServerOnRecord(
      @TempDir Path temporary) throws Exception {
    var apply = MutationReview.Mode.APPLY;
    var run =
        settledOn(Files.createDirectory(temporary.resolve("a")), apply, "live", "r-000000000001");
    var outcome = RunOutcome.of(run, null);
    assertEquals(new RunOutcome.EarlierCellsLeft(Optional.of("live"), false, false), outcome);
    assertEquals(RunOutcome.Tone.WARN, outcome.tone());
    assertNull(outcome.step(Optional.empty()));
    assertEquals(
        "The engine settled an earlier change to live that had been cut off, and could not put back"
            + " all of its cells. It sent nothing after that. Review the command again to go on.",
        guidance(outcome, run));

    var unrecorded =
        settledOn(Files.createDirectory(temporary.resolve("b")), apply, "live", "r-000000000009");
    var unnamed = RunOutcome.of(unrecorded, null);
    assertEquals(new RunOutcome.EarlierCellsLeft(Optional.empty(), false, false), unnamed);
    assertTrue(
        guidance(unnamed, unrecorded)
            .startsWith("The engine settled an earlier change that had been cut off,"),
        guidance(unnamed, unrecorded));
  }

  @Test
  void aRollbackWhoseOwnChangeFailedDoesNotAskToBeReviewedAgain(@TempDir Path temporary)
      throws Exception {
    var lost =
        "The change you were rolling back had been cut off. The engine settled it as failed, could"
            + " not put back all of its cells, and sent nothing after that. A failed change cannot"
            + " be rolled back. Check the cells that were left in the game and set any that are"
            + " wrong by hand.";
    var one =
        settledOn(
            Files.createDirectory(temporary.resolve("a")),
            MutationReview.Mode.ROLLBACK,
            "sandbox",
            "r-000000000003");
    assertEquals(lost, guidance(RunOutcome.of(one, null), one));

    var staged =
        settledOn(
            Files.createDirectory(temporary.resolve("b")),
            MutationReview.Mode.ROLLBACK_STAGED,
            "sandbox",
            "r-000000000003");
    assertEquals(
        lost
            + " If other stages of the plan are still applied, review the command again to roll"
            + " them back.",
        guidance(RunOutcome.of(staged, null), staged));

    var other =
        settledOn(
            Files.createDirectory(temporary.resolve("c")),
            MutationReview.Mode.ROLLBACK,
            "sandbox",
            "r-000000000009");
    var text = guidance(RunOutcome.of(other, null), other);
    assertTrue(text.endsWith(" Review the command again to go on."), text);
  }

  @Test
  void aProcessThatEndsWithoutAReportLeavesTheWorldUnknown(@TempDir Path temporary)
      throws Exception {
    var run = settled(temporary, plan -> exited(""), AGREE);
    assertEquals(
        new RunOutcome.WorldUnknown(Cause.NO_REPORT, RecoveryEligibility.NOT_NEEDED),
        RunOutcome.of(run, null));
  }

  @Test
  void outputCutShortLeavesTheWorldUnknown(@TempDir Path temporary) throws Exception {
    var run =
        settled(
            temporary,
            plan ->
                new ProcessRunner.LimitExceeded(
                    cutOff(started(plan)), ProcessLifecycleFixtures.exited()),
            AGREE);
    assertEquals(
        new RunOutcome.WorldUnknown(Cause.OUTPUT_CUT_SHORT, RecoveryEligibility.NOT_NEEDED),
        RunOutcome.of(run, null));
  }

  @Test
  void outputCutShortAfterAStageOffersRecovery(@TempDir Path temporary) throws Exception {
    var run =
        settled(
            temporary,
            plan ->
                new ProcessRunner.LimitExceeded(
                    cutOff(stage(plan)), ProcessLifecycleFixtures.exited()),
            AGREE);
    var outcome = RunOutcome.of(run, null);
    assertEquals(
        new RunOutcome.WorldUnknown(Cause.OUTPUT_CUT_SHORT, RecoveryEligibility.PARTIAL_STAGES),
        outcome);
    assertTrue(outcome.recoveryAvailable());
  }

  @Test
  void anInterruptedProcessLeavesTheWorldUnknown(@TempDir Path temporary) throws Exception {
    var run =
        settled(
            temporary,
            plan ->
                new ProcessRunner.Cancelled(
                    cutOff(started(plan)), ProcessLifecycleFixtures.exited()),
            AGREE);
    assertEquals(
        new RunOutcome.WorldUnknown(Cause.INTERRUPTED, RecoveryEligibility.NOT_NEEDED),
        RunOutcome.of(run, null));
  }

  @Test
  void aCommandNeverSeenToStopStillHoldsTheSite(@TempDir Path temporary) throws Exception {
    var stopped = new CompletableFuture<Void>();
    var lifecycle =
        new ProcessRunner.Lifecycle(
            ProcessRunner.Launch.LAUNCHED,
            ProcessRunner.DirectTermination.UNKNOWN,
            ProcessRunner.Descendants.OBSERVED_ALIVE_OR_UNKNOWN,
            true,
            Optional.of(stopped));
    var run = settled(temporary, plan -> new ProcessRunner.Nonzero(1, "", "", lifecycle), AGREE);
    var outcome = RunOutcome.of(run, null);
    assertEquals(
        new RunOutcome.WorldUnknown(Cause.STILL_RUNNING, RecoveryEligibility.STOP_UNCONFIRMED),
        outcome);
    stopped.complete(null);
  }

  @Test
  void aReviewThatNoLongerMatchedStartedNothing(@TempDir Path temporary) throws Exception {
    var fixture = new StagedOperationFixture(temporary);
    var plan = fixture.savePlan(7, 7);
    var runs =
        MutationTestRuns.create(
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    return exited("");
                  }

                  public void cancel() {}
                },
            Duration.ofMinutes(1),
            AGREE);
    var review =
        MutationReview.capture(
            MutationReview.Mode.APPLY,
            fixture.engines.current().orElseThrow(),
            fixture.site,
            fixture.config,
            "sandbox",
            plan.id());
    Files.writeString(fixture.site.resolve("site.ae"), "site = { changed = true }\n");
    var run = runs.submit(review);
    run.completion().toCompletableFuture().get(10, TimeUnit.SECONDS);
    assertInstanceOf(RunOutcome.FailedNothingChanged.class, RunOutcome.of(run, null));
  }

  @Test
  void aCancelBeforeStartStartedNothing(@TempDir Path temporary) throws Exception {
    var ran = ran(temporary, plan -> exited(""), AGREE, ReadChoice.NONE, true);
    assertInstanceOf(RunOutcome.CanceledBeforeStart.class, RunOutcome.of(ran.run(), null));
  }

  @Test
  void aCancelAfterTheProcessStartedIsNotACancelBeforeStart(@TempDir Path temporary)
      throws Exception {
    var run =
        settled(
            temporary,
            plan ->
                new ProcessRunner.Cancelled(
                    cutOff(started(plan)), ProcessLifecycleFixtures.exited()),
            AGREE);
    assertFalse(RunOutcome.of(run, null) instanceof RunOutcome.CanceledBeforeStart);
  }

  // The follow-through of a completed write, in each phase it can be in.
  private static State state(Phase phase, String snapshot, List<String> unchecked) {
    var executable = Path.of("/bin/ae");
    var reads =
        List.of(
            new Invocation(executable, Path.of("/site"), List.of("--json", "fetch", "snapshot")),
            new Invocation(executable, Path.of("/site"), List.of("--json", "fetch", "registry")));
    var operation =
        new Operation(
            true, "sandbox", reads, List.of("r-000000000001"), executable, Path.of("/site"));
    return new State(operation, phase, snapshot, unchecked, "text");
  }

  private MutationRuns.Run completedWrite(Path temporary, ReadChoice choice) throws Exception {
    return ran(temporary, plan -> exited(finished(plan)), AGREE, choice, false).run();
  }

  @Test
  void aCompletedWriteWhoseRefreshFailedStaysVerificationPending(@TempDir Path temporary)
      throws Exception {
    var run = completedWrite(temporary, ReadChoice.AFTER_COMMAND);
    for (var phase : List.of(Phase.READ_FAILED, Phase.CHECK_FAILED, Phase.COMPARISON_FAILED)) {
      var outcome = RunOutcome.of(run, state(phase, null, List.of("r-000000000001")));
      var pending = assertInstanceOf(RunOutcome.VerificationPending.class, outcome, "" + phase);
      assertFalse(outcome instanceof RunOutcome.Verified);
      assertFalse(outcome.recoveryAvailable());
      assertEquals(RunOutcome.Tone.INFO, outcome.tone());
      var words =
          outcome.guidance(RunOutcome.Subject.of(run), ReadChoice.AFTER_COMMAND, Optional.empty());
      assertTrue(words.contains("not verified"), words);
      assertFalse(pending.why() == Pending.NOT_REVIEWED);
    }
  }

  @Test
  void aFailedRefreshNeverOffersToSendTheCommandAgain(@TempDir Path temporary) throws Exception {
    var run = completedWrite(temporary, ReadChoice.AFTER_COMMAND);
    var words =
        RunOutcome.of(run, state(Phase.READ_FAILED, null, List.of("r-000000000001")))
            .guidance(RunOutcome.Subject.of(run), ReadChoice.AFTER_COMMAND, Optional.empty());
    assertTrue(words.contains("never sends the command again"), words);
  }

  @Test
  void aMatchingCheckIsVerifiedAndDifferencesAreNot(@TempDir Path temporary) throws Exception {
    var run = completedWrite(temporary, ReadChoice.AFTER_COMMAND);
    assertInstanceOf(
        RunOutcome.Verified.class,
        RunOutcome.of(run, state(Phase.MATCH, "a".repeat(64), List.of())));
    assertInstanceOf(
        RunOutcome.DoneWithDifferences.class,
        RunOutcome.of(run, state(Phase.DIFFERENCES, "a".repeat(64), List.of())));
  }

  @Test
  void theChoiceToReadLaterIsPendingNotVerified(@TempDir Path temporary) throws Exception {
    var run = completedWrite(temporary, ReadChoice.LATER);
    assertEquals(new RunOutcome.VerificationPending(Pending.LATER), RunOutcome.of(run, null));
    assertEquals(
        new RunOutcome.VerificationPending(Pending.LATER),
        RunOutcome.of(run, state(Phase.DEFERRED, null, List.of("r-000000000001"))));
  }

  @Test
  void aRollbackIsVerifiedOnlyByAFullMatch(@TempDir Path temporary) throws Exception {
    var run = completedWrite(temporary, ReadChoice.AFTER_COMMAND);
    var base = state(Phase.ROLLED_BACK, "a".repeat(64), List.of());
    var unavailable =
        new State(
            base.operation(),
            Phase.ROLLED_BACK,
            base.snapshot(),
            List.of(),
            List.of(),
            "text",
            Optional.of(new RollbackComparison.Unavailable(RollbackComparison.Reason.EARLY)));
    assertEquals(
        new RunOutcome.VerificationPending(Pending.COMPARISON_UNAVAILABLE),
        RunOutcome.of(run, unavailable));
  }

  private static State rolledBack(long compared, long different, long left) {
    var base = state(Phase.ROLLED_BACK, "a".repeat(64), List.of());
    var examples =
        different == 0
            ? List.<RollbackComparison.At>of()
            : List.of(new RollbackComparison.At(1, 2, 3));
    var counts =
        new RollbackComparison.Compared(
            "minecraft:overworld", 10, compared, different, left, examples);
    return new State(
        base.operation(),
        Phase.ROLLED_BACK,
        base.snapshot(),
        List.of(),
        List.of(),
        "text",
        Optional.of(counts));
  }

  private static State differing(OptionalLong cells) {
    var base = state(Phase.DIFFERENCES, "a".repeat(64), List.of());
    return new State(
        base.operation(),
        Phase.DIFFERENCES,
        base.snapshot(),
        List.of(),
        List.of("r-000000000001"),
        "text",
        Optional.empty(),
        cells);
  }

  private static String headline(MutationRuns.Run run, State state) {
    return RunOutcome.of(run, state).headline(RunOutcome.Subject.of(run));
  }

  private static RunOutcome.Step step(MutationRuns.Run run, State state) {
    return RunOutcome.of(run, state).step(Optional.empty());
  }

  @Test
  void aFinishedApplySaysPlainlyHowItWentAndOffersOneStep(@TempDir Path temporary)
      throws Exception {
    var run = completedWrite(temporary, ReadChoice.AFTER_COMMAND);
    var match = state(Phase.MATCH, "a".repeat(64), List.of());
    assertEquals("Applied and checked", headline(run, match));
    assertNull(step(run, match));

    assertEquals("Applied, but 3 cells differ", headline(run, differing(OptionalLong.of(3))));
    assertEquals("Applied, but 1 cell differs", headline(run, differing(OptionalLong.of(1))));
    assertEquals("Applied, but the world differs", headline(run, differing(OptionalLong.empty())));
    assertEquals(RunOutcome.Step.RUN, step(run, differing(OptionalLong.of(3))));

    var reading = state(Phase.REFRESHING, null, List.of("r-000000000001"));
    assertEquals("Applied, checking the world now", headline(run, reading));
    assertNull(step(run, reading));

    var failed = state(Phase.READ_FAILED, null, List.of("r-000000000001"));
    assertEquals("Applied, not checked yet", headline(run, failed));
    assertEquals(RunOutcome.Step.VERIFY, step(run, failed));
    assertEquals(
        RunOutcome.Step.FETCH,
        RunOutcome.of(run, failed).step(Optional.of("Another command is running.")),
        "a check that can't run now is not the step");
  }

  /// The engine says it finished and the saved records don't. Neither is taken over the other.
  @Test
  void aCompletionTheRecordsDoNotConfirmIsNotCalledApplied(@TempDir Path temporary)
      throws Exception {
    var run = settled(temporary, plan -> exited(finished(plan)), DISAGREE);
    assertEquals("Studio can’t tell if this finished", headline(run, null));
    assertEquals(RunOutcome.Step.INSPECT, step(run, null));
    var words =
        RunOutcome.of(run, null)
            .guidance(RunOutcome.Subject.of(run), ReadChoice.NONE, Optional.empty());
    assertTrue(words.startsWith("The engine reported completion, but"), words);
  }

  /// Positions a rollback leaves alone on purpose are not differences.
  @Test
  void positionsTheRollbackLeftAloneAreNeitherADifferenceNorAMatch(@TempDir Path temporary)
      throws Exception {
    var run = completedWrite(temporary, ReadChoice.AFTER_COMMAND);
    var partly = new RunOutcome.VerificationPending(Pending.NOT_FULLY_COMPARED);
    assertEquals(partly, RunOutcome.of(run, rolledBack(5, 0, 2)));
    assertEquals(partly, RunOutcome.of(run, rolledBack(0, 0, 2)));
    assertInstanceOf(RunOutcome.Verified.class, RunOutcome.of(run, rolledBack(5, 0, 0)));
    assertInstanceOf(RunOutcome.DoneWithDifferences.class, RunOutcome.of(run, rolledBack(5, 1, 2)));
  }

  /// Nothing the executor does after it was given the command can read as "nothing was sent".
  @Test
  void anExecutorThatGivesNoResultNeverReadsAsNothingSent(@TempDir Path temporary)
      throws Exception {
    var refusal =
        assertThrows(
            MutationReview.ReviewException.class,
            () ->
                MutationReview.capture(
                    MutationReview.Mode.APPLY,
                    Path.of("/bin/ae"),
                    temporary,
                    temporary,
                    "sandbox",
                    "not a plan"));
    List<Function<String, ProcessRunner.Result>> endings =
        List.of(
            plan -> null,
            plan -> {
              throw RunOutcomeTest.<RuntimeException>unchecked(refusal);
            });
    for (int i = 0; i < endings.size(); i++) {
      var folder = Files.createDirectory(temporary.resolve("case-" + i));
      var run = settled(folder, endings.get(i), AGREE);
      assertFalse(run.observation().orElseThrow().commandNeverEntered());
      assertInstanceOf(RunOutcome.WorldUnknown.class, RunOutcome.of(run, null));
    }
  }

  @SuppressWarnings("unchecked")
  private static <E extends Throwable> E unchecked(Throwable failure) throws E {
    throw (E) failure;
  }

  @Test
  void aBlockedRetrySaysWhyInsteadOfNamingTheActionItCannotOffer(@TempDir Path temporary)
      throws Exception {
    var run = completedWrite(temporary, ReadChoice.AFTER_COMMAND);
    var words =
        RunOutcome.of(run, state(Phase.READ_FAILED, null, List.of("r-000000000001")))
            .guidance(
                RunOutcome.Subject.of(run),
                ReadChoice.AFTER_COMMAND,
                Optional.of("Choose an engine first."));
    assertTrue(words.contains("not verified"), words);
    assertTrue(words.endsWith("Choose an engine first."), words);
  }

  @Test
  void aCommandStudioStoppedForTooManyProcessesLeavesTheWorldUnknown(@TempDir Path temporary)
      throws Exception {
    var run =
        settled(
            temporary,
            plan ->
                new ProcessRunner.TooManyProcesses(
                    256, cutOff(finished(plan)), ProcessLifecycleFixtures.exited()),
            AGREE);

    var outcome = RunOutcome.of(run, null);

    var unknown = assertInstanceOf(RunOutcome.WorldUnknown.class, outcome);
    assertEquals(Cause.TOO_MANY_PROCESSES, unknown.cause());
    assertEquals("Studio can’t tell if this finished", headline(run, null));
    var words = outcome.guidance(RunOutcome.Subject.of(run), ReadChoice.NONE, Optional.empty());
    assertTrue(
        words.startsWith("Studio stopped the command because it started too many processes. "),
        words);
  }

  @Test
  void aStagedApplyStoppedForTooManyProcessesStillSaysWhy(@TempDir Path temporary)
      throws Exception {
    var run =
        settled(
            temporary,
            plan ->
                new ProcessRunner.TooManyProcesses(
                    256, cutOff(stage(plan)), ProcessLifecycleFixtures.exited()),
            AGREE);
    var outcome = RunOutcome.of(run, null);

    assertTrue(outcome.recoveryAvailable());
    var words = outcome.guidance(RunOutcome.Subject.of(run), ReadChoice.NONE, Optional.empty());
    assertTrue(words.startsWith("Studio stopped the command because it started too many"), words);
    assertTrue(words.contains("Inspect the saved command results"), words);
  }
}
