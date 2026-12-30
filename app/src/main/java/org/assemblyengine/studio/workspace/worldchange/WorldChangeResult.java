package org.assemblyengine.studio.workspace.worldchange;

import java.util.Optional;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns.ReadChoice;
import org.assemblyengine.studio.cli.MutationRuns.Run;
import org.assemblyengine.studio.ui.Banner;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;
import org.jspecify.annotations.Nullable;

/// How the last Apply or Roll back of a plan ended, in the words its own window uses, for the pane
/// that shows the plan.
///
/// @param plan the full ID of the plan that was applied or rolled back
/// @param detail what to know before going on
/// @param action the registered command that is the one next step, or null when there is none
/// @param actionLabel what the button for `action` says, or null with it
public record WorldChangeResult(
    String plan,
    Banner.Kind kind,
    String headline,
    String detail,
    @Nullable String action,
    @Nullable String actionLabel) {

  /// The result of a settled run, or null while it runs.
  ///
  /// @param check the check of the site's last operation, which knows whether it is this run's
  public static @Nullable WorldChangeResult of(Run run, OperationVerificationCommand check) {
    if (run.running()) return null;
    var review = run.review();
    var plan =
        review.mode() == MutationReview.Mode.APPLY
            ? review.artifact()
            : review.receiptMetadata().orElseThrow().planId();
    boolean reads =
        run.readChoice() == ReadChoice.AFTER_COMMAND || run.readChoice() == ReadChoice.LATER;
    return result(
        plan,
        RunOutcome.of(run, check.state(run)),
        RunOutcome.Subject.of(run),
        run.readChoice(),
        reads ? Optional.ofNullable(check.unavailableReason(run)) : Optional.empty());
  }

  /// The result of an operation an earlier session finished and left to be checked, or null when
  /// its record does not name a plan.
  ///
  /// @param check the check of the site's last operation, which is `state`
  public static @Nullable WorldChangeResult of(State state, OperationVerificationCommand check) {
    var operation = state.operation();
    if (operation.plan() == null) return null;
    return result(
        operation.plan(),
        RunOutcome.of(state),
        RunOutcome.Subject.of(operation),
        ReadChoice.LATER,
        Optional.ofNullable(check.unavailableReason()));
  }

  private static WorldChangeResult result(
      String plan,
      RunOutcome outcome,
      RunOutcome.Subject subject,
      ReadChoice choice,
      Optional<String> live) {
    var step = outcome.step(live);
    return new WorldChangeResult(
        plan,
        kind(outcome),
        outcome.headline(subject),
        outcome.guidance(subject, choice, live),
        step == null ? null : step.action(),
        step == null ? null : step.label());
  }

  static Banner.Kind kind(RunOutcome outcome) {
    return switch (outcome.tone()) {
      case INFO -> Banner.Kind.INFO;
      case WARN -> Banner.Kind.WARN;
      case ERROR -> Banner.Kind.ERROR;
    };
  }
}
