package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

class MutationOutcomeTest {
  private static final String PLAN = "p-7ec90a3f5aa5d8b2";
  private static final String START =
      "{\"event\":\"started\",\"command\":\"apply\",\"server\":\"sandbox\",\"plan_id\":\""
          + PLAN
          + "\"}\n";
  private static final String FINISHED =
      START
          + "{\"event\":\"finished\",\"plan_id\":\""
          + PLAN
          + "\",\"receipt_id\":\"r-000000000001\",\"path\":\"receipts/r-000000000001\",\"cells\":2}\n";
  private static final String STAGE =
      START
          + "{\"event\":\"stage_finished\",\"stage\":1,\"receipt_id\":\"r-000000000001\",\"path\":\"receipts/r-000000000001\",\"plan_id\":\""
          + PLAN
          + "\",\"cells\":2}\n";
  private static final String REFUSED =
      START
          + "{\"event\":\"refused\",\"findings\":[{\"code\":\"AE6007\",\"cause\":\"test\",\"message\":\"test\"}]}\n";

  @Test
  void reviewRefusalAndStartupFailureAreDistinctAndSafe() {
    var review =
        interpret(
            new MutationRuns.Observation(
                null, MutationReview.Failure.CHANGED, false, false, false));
    assertEquals(MutationOutcome.Status.REVIEW_REFUSED, review.status());
    assertEquals(MutationOutcome.Completeness.NONE, review.completeness());
    assertTrue(review.summary().contains("no process was launched"));
    assertNull(review.reportedEvents());

    var startup =
        interpret(
            new MutationRuns.Observation(
                new ProcessRunner.StartupFailure(
                    new IOException("secret path"), ProcessLifecycleFixtures.notLaunched()),
                null,
                false,
                false,
                false));
    assertEquals(MutationOutcome.Status.STARTUP_FAILURE, startup.status());
    assertFalse(startup.summary().contains("secret path"));
  }

  @Test
  void completedAndNonzeroResultsKeepReportedEventMeaning() {
    var completed =
        interpret(
            observation(
                new ProcessRunner.Completed(FINISHED, "", ProcessLifecycleFixtures.exited())));
    assertEquals(MutationOutcome.Status.REPORTED_SUCCESS, completed.status());
    assertEquals(MutationOutcome.Completeness.COMPLETE, completed.completeness());
    assertEquals(
        "These events describe what the engine reported, not the world’s current state.",
        completed.reportedEvents().reason());
    assertTrue(completed.summary().contains("does not prove"));

    var refused =
        interpret(
            observation(
                new ProcessRunner.Nonzero(1, REFUSED, "", ProcessLifecycleFixtures.exited())));
    assertEquals(MutationOutcome.Status.REPORTED_REFUSAL, refused.status());
    assertEquals(MutationOutcome.Completeness.COMPLETE, refused.completeness());

    var invalidEvents =
        interpret(
            observation(
                new ProcessRunner.Nonzero(1, FINISHED, "", ProcessLifecycleFixtures.exited())));
    assertEquals(MutationOutcome.Status.UNKNOWN, invalidEvents.status());
    assertEquals(MutationOutcome.Completeness.PARTIAL, invalidEvents.completeness());
    assertEquals(MutationEvents.Status.INCOMPLETE, invalidEvents.reportedEvents().status());

    var late =
        new MutationRuns.Observation(
            new ProcessRunner.Completed(FINISHED, "", ProcessLifecycleFixtures.exited()),
            null,
            true,
            true,
            false);
    var lateOutcome = interpret(late);
    assertTrue(late.cancellationRequested());
    assertTrue(late.deadlineReached());
    assertEquals(MutationOutcome.Status.REPORTED_SUCCESS, lateOutcome.status());
    assertEquals(MutationOutcome.Completeness.COMPLETE, lateOutcome.completeness());
  }

  @Test
  void rawFailureKindsRemainDistinctAndPreserveValidatedPrefix() {
    byte[] damaged = invalidSuffix(FINISHED);
    var invalid =
        interpret(
            observation(
                new ProcessRunner.InvalidUtf8(
                    new MalformedInputException(1),
                    evidence(damaged, 0),
                    ProcessLifecycleFixtures.exited())));
    assertEquals(MutationOutcome.Status.INVALID_UTF8, invalid.status());
    assertEquals(MutationOutcome.Completeness.PARTIAL, invalid.completeness());
    assertEquals(MutationEvents.Status.INCOMPLETE, invalid.reportedEvents().status());
    assertNotNull(invalid.reportedEvents().reportedTerminal());

    var stageOnly =
        interpret(
            observation(
                new ProcessRunner.InvalidUtf8(
                    new MalformedInputException(1),
                    evidence(invalidSuffix(STAGE), 0),
                    ProcessLifecycleFixtures.exited())));
    assertEquals(MutationOutcome.Status.INVALID_UTF8, stageOnly.status());
    assertEquals(MutationEvents.Status.INCOMPLETE, stageOnly.reportedEvents().status());
    assertEquals(1, stageOnly.reportedEvents().reportedStages().size());

    var completeBytes = FINISHED.getBytes(StandardCharsets.UTF_8);
    assertFailure(
        new ProcessRunner.Cancelled(evidence(completeBytes, 0), ProcessLifecycleFixtures.exited()),
        MutationOutcome.Status.INTERRUPTED);
    assertFailure(
        new ProcessRunner.LimitExceeded(
            evidence(completeBytes, 0), ProcessLifecycleFixtures.exited()),
        MutationOutcome.Status.LIMITED);
    assertFailure(
        new ProcessRunner.DrainTimeout(
            evidence(completeBytes, 0), ProcessLifecycleFixtures.exited()),
        MutationOutcome.Status.DRAIN_TIMEOUT);
    assertFailure(
        new ProcessRunner.IoFailure(
            new IOException("private"),
            evidence(completeBytes, 0),
            ProcessLifecycleFixtures.exited()),
        MutationOutcome.Status.IO_FAILURE);

    var unknown = interpret(new MutationRuns.Observation(null, null, false, false, true));
    assertEquals(MutationOutcome.Status.TERMINATION_UNCONFIRMED, unknown.status());
    assertEquals(MutationOutcome.Completeness.NONE, unknown.completeness());
  }

  @Test
  void unconfirmedTerminationRetainsValidPrefixWithoutPromotingSuccess() {
    var unknown = ProcessLifecycleFixtures.unknown();
    for (ProcessRunner.Result process :
        List.of(
            new ProcessRunner.Completed(STAGE + "{broken\n", "", unknown),
            new ProcessRunner.Nonzero(1, STAGE + "{broken\n", "", unknown),
            new ProcessRunner.Cancelled(evidence(invalidSuffix(STAGE), 1), unknown))) {
      var result = interpret(observation(process));
      assertEquals(MutationOutcome.Status.TERMINATION_UNCONFIRMED, result.status());
      assertEquals(MutationOutcome.Completeness.PARTIAL, result.completeness());
      assertEquals(1, result.reportedEvents().reportedStages().size());
      assertEquals(
          "r-000000000001", result.reportedEvents().reportedStages().getFirst().receiptId());
      assertTrue(process.lifecycle().releaseBlocked());
    }
    var success = interpret(observation(new ProcessRunner.Completed(FINISHED, "", unknown)));
    assertEquals(MutationOutcome.Status.TERMINATION_UNCONFIRMED, success.status());
    assertEquals(MutationEvents.Status.INCOMPLETE, success.reportedEvents().status());
    assertNotNull(success.reportedEvents().reportedTerminal());
  }

  private static void assertFailure(ProcessRunner.Result process, MutationOutcome.Status status) {
    var result = interpret(observation(process));
    assertEquals(status, result.status());
    assertEquals(MutationOutcome.Completeness.PARTIAL, result.completeness());
    assertEquals(MutationEvents.Status.INCOMPLETE, result.reportedEvents().status());
  }

  private static MutationOutcome.Result interpret(MutationRuns.Observation observation) {
    return MutationOutcome.interpret(observation, MutationReview.Mode.APPLY, PLAN, "sandbox");
  }

  private static MutationRuns.Observation observation(ProcessRunner.Result result) {
    return new MutationRuns.Observation(result, null, false, false, false);
  }

  private static ProcessRunner.Evidence evidence(byte[] stdout, int exit) {
    return new ProcessRunner.Evidence(OptionalInt.of(exit), stdout, new byte[0]);
  }

  private static byte[] invalidSuffix(String text) {
    byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
    byte[] damaged = Arrays.copyOf(bytes, bytes.length + 1);
    damaged[bytes.length] = (byte) 0xff;
    return damaged;
  }
}
