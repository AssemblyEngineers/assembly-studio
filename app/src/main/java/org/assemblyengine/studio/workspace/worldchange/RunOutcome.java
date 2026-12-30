package org.assemblyengine.studio.workspace.worldchange;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.assemblyengine.studio.artifacts.ReceiptInspection.Blocked;
import org.assemblyengine.studio.cli.MutationEvidence;
import org.assemblyengine.studio.cli.MutationOutcome;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns.ReadChoice;
import org.assemblyengine.studio.cli.MutationRuns.Run;
import org.assemblyengine.studio.serve.RollbackComparison;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;
import org.jspecify.annotations.Nullable;

/// How a settled world command ended, in the only terms Studio can stand behind.
///
/// The cases differ in what the person may do next, so no case stands in for another. In particular
/// a write that completed and then failed to refresh stays [VerificationPending]: it is neither a
/// failed command nor a verified one.
///
/// Every case is derived from evidence by [#of], never set by a caller.
sealed interface RunOutcome {

  /// The command and server the words are about.
  record Subject(String command, String server, boolean apply) {
    static Subject of(Run run) {
      var review = run.review();
      boolean apply = review.mode() == MutationReview.Mode.APPLY;
      return new Subject(apply ? "Apply" : "Roll back", review.server().name(), apply);
    }

    static Subject of(OperationFollowThrough.Operation operation) {
      return new Subject(
          operation.apply() ? "Apply" : "Roll back", operation.server(), operation.apply());
    }

    /// What the command did, once the engine and the saved records both say it finished.
    String done() {
      return apply ? "Applied" : "Rolled back";
    }
  }

  /// How the banner of a result is toned.
  enum Tone {
    INFO,
    WARN,
    ERROR
  }

  /// The one thing to do after a result, as a registered command.
  record Step(String action, String label) {
    static final Step VERIFY = new Step(OperationVerificationCommand.ID, "Verify last operation");
    static final Step COMPARE =
        new Step(OperationVerificationCommand.ID, "Retry rollback comparison");
    static final Step FETCH = new Step("server.fetch-world", "Fetch world…");
    static final Step RUN = new Step("view.runs", "Open Run");
    static final Step INSPECT = new Step("server.recovery", "Inspect records");
  }

  /// The engine reported completion, the saved receipts agree, and the world read afterwards
  /// matches.
  record Verified() implements RunOutcome {}

  /// The engine reported completion and the saved receipts agree, but the world has not been read
  /// and checked since.
  record VerificationPending(Pending why) implements RunOutcome {}

  /// The world was read again, and some of what was checked does not match.
  ///
  /// @param cells how many cells differ, or empty when the check did not count cells
  record DoneWithDifferences(OptionalLong cells) implements RunOutcome {}

  /// Studio never started the command, because the review failed its last check. Nothing was sent.
  record FailedNothingChanged() implements RunOutcome {}

  /// The command was cancelled before Studio started it. Nothing was sent.
  record CanceledBeforeStart() implements RunOutcome {}

  /// The engine settled an earlier change that was cut off, found cells it could not put back, and
  /// sent nothing more.
  ///
  /// @param server where the saved records say the settled changes were sent, when they say one
  ///   server for all of them. The command may have named another.
  /// @param lostTarget whether one of them is the change this command was to roll back, which
  ///   failed and so cannot be rolled back
  /// @param staged whether the command was to roll back a staged plan, which can have other stages
  record EarlierCellsLeft(Optional<String> server, boolean lostTarget, boolean staged)
      implements RunOutcome {
    private static EarlierCellsLeft of(CompletionEvidence evidence, MutationReview review) {
      // Only reached when the report names only earlier cells, which its terminal line says.
      var events = Objects.requireNonNull(evidence.reported().reportedEvents());
      var settled = Objects.requireNonNull(events.reportedTerminal()).findings();
      var servers = settled.stream().map(f -> evidence.sentTo(f.name())).distinct().toList();
      boolean rollback = review.mode() != MutationReview.Mode.APPLY;
      return new EarlierCellsLeft(
          servers.size() == 1 ? servers.getFirst() : Optional.empty(),
          rollback && settled.stream().anyMatch(f -> review.artifact().equals(f.name())),
          review.mode() == MutationReview.Mode.ROLLBACK_STAGED);
    }

    private String guidance() {
      if (lostTarget) {
        return "The change you were rolling back had been cut off. The engine settled it as failed,"
            + " could not put back all of its cells, and sent nothing after that. A failed change"
            + " cannot be rolled back. Check the cells that were left in the game and set any that"
            + " are wrong by hand."
            + (staged
                ? " If other stages of the plan are still applied, review the command again to roll"
                    + " them back."
                : "");
      }
      return "The engine settled an earlier change"
          + server.map(name -> " to " + name).orElse("")
          + " that had been cut off, and could not put back all of its cells. It sent nothing after"
          + " that. Review the command again to go on.";
    }
  }

  /// The command failed, was interrupted, was cut short or cannot be accounted for. Some cells may
  /// have changed, so the world must be read before anything is assumed.
  ///
  /// @param recovery what the person can inspect, or [RecoveryEligibility#NOT_NEEDED]
  /// @param blocked where the saved record says the apply stopped at other content, when it does
  record WorldUnknown(Cause cause, RecoveryEligibility recovery, Optional<Blocked> blocked)
      implements RunOutcome {
    WorldUnknown(Cause cause, RecoveryEligibility recovery) {
      this(cause, recovery, Optional.empty());
    }

    private String blockedGuidance() {
      return blocked
          .map(at ->
              " The block at "
                  + at.x()
                  + ", "
                  + at.y()
                  + ", "
                  + at.z()
                  + " isn’t what the apply expected there, which is "
                  + at.expected()
                  + ". The engine doesn’t report what stands there."
                  + more(at.others())
                  + " Fetch the world to see what is there. Then put that place right or change"
                  + " the design, and solve again.")
          .orElse("");
    }

    private static String more(long others) {
      if (others == 0) return "";
      return others == 1
          ? " 1 more position differs too."
          : " " + others + " more positions differ too.";
    }
  }

  /// Why a completed command is not yet verified.
  enum Pending {
    /// No read was reviewed with the command.
    NOT_REVIEWED,
    /// The person chose to read the world later.
    LATER,
    /// Reads were reviewed, and this window cannot see how far they have got.
    NOT_RECORDED,
    IN_PROGRESS,
    /// The world could not be read again. The write is not repeated.
    REFRESH_FAILED,
    CHECK_FAILED,
    COMPARISON_FAILED,
    /// The rollback comparison ran and could not say anything.
    COMPARISON_UNAVAILABLE,
    /// Nothing compared differs, but the rollback left positions alone or none could be compared.
    NOT_FULLY_COMPARED,
    /// Studio has the saved reads but cannot identify the engine to check them with.
    CHECK_NOT_POSSIBLE
  }

  /// What went wrong or was left unknown.
  enum Cause {
    ENGINE_REFUSED,
    ENGINE_FAILED,
    NO_REPORT,
    OUTPUT_CUT_SHORT,
    INTERRUPTED,
    /// Studio stopped the command because it started too many processes.
    TOO_MANY_PROCESSES,
    STARTUP,
    /// The report says finished, but the saved receipts do not confirm it.
    RECORDS_DISAGREE,
    /// Studio never saw the command stop.
    STOPPED_UNCONFIRMED,
    /// The site is still held for a command that may be running.
    STILL_RUNNING
  }

  /// @param run a run that has settled
  /// @param verification the follow-through of this run, or null when it is not known here
  static RunOutcome of(Run run, @Nullable State verification) {
    var evidence = CompletionEvidence.of(run);
    if (evidence.canceledBeforeStart()) return new CanceledBeforeStart();
    if (evidence.refusedBeforeLaunch()) return new FailedNothingChanged();
    var recovery = RecoveryEligibility.of(evidence);
    if (evidence.ownershipUnresolved()) return new WorldUnknown(Cause.STILL_RUNNING, recovery);
    if (evidence.terminationUnconfirmed())
      return new WorldUnknown(Cause.STOPPED_UNCONFIRMED, recovery);
    if (evidence.onlyEarlierCellsLeft()) return EarlierCellsLeft.of(evidence, run.review());
    if (!evidence.reportedSuccess())
      return new WorldUnknown(
          causeOf(evidence.reported().status()),
          recovery,
          evidence.saved().flatMap(MutationEvidence.Result::blocked));
    if (!evidence.savedRecordsAgree()) return new WorldUnknown(Cause.RECORDS_DISAGREE, recovery);
    return completed(run.readChoice(), verification);
  }

  /// The outcome of an operation an earlier session finished, which left no run to read.
  static RunOutcome of(State verification) {
    return completed(ReadChoice.AFTER_COMMAND, verification);
  }

  private static Cause causeOf(MutationOutcome.Status status) {
    return switch (status) {
      case REPORTED_REFUSAL -> Cause.ENGINE_REFUSED;
      case REPORTED_FAULT -> Cause.ENGINE_FAILED;
      case INTERRUPTED -> Cause.INTERRUPTED;
      case TOO_MANY_PROCESSES -> Cause.TOO_MANY_PROCESSES;
      case LIMITED, INVALID_UTF8, DRAIN_TIMEOUT, IO_FAILURE -> Cause.OUTPUT_CUT_SHORT;
      case STARTUP_FAILURE -> Cause.STARTUP;
      default -> Cause.NO_REPORT;
    };
  }

  private static RunOutcome completed(ReadChoice choice, @Nullable State verification) {
    if (verification == null)
      return new VerificationPending(
          switch (choice) {
            case NONE, UNRECORDED -> Pending.NOT_REVIEWED;
            case LATER -> Pending.LATER;
            case AFTER_COMMAND -> Pending.NOT_RECORDED;
          });
    return switch (verification.phase()) {
      case MATCH -> new Verified();
      case DIFFERENCES -> new DoneWithDifferences(verification.differingCells());
      case ROLLED_BACK -> rolledBack(verification);
      case DEFERRED -> new VerificationPending(Pending.LATER);
      case REFRESHING, VERIFYING -> new VerificationPending(Pending.IN_PROGRESS);
      case READ_FAILED -> new VerificationPending(Pending.REFRESH_FAILED);
      case CHECK_FAILED -> new VerificationPending(Pending.CHECK_FAILED);
      case COMPARISON_FAILED -> new VerificationPending(Pending.COMPARISON_FAILED);
      case INCOMPLETE ->
          new VerificationPending(
              verification.unchecked().isEmpty()
                  ? Pending.NOT_REVIEWED
                  : Pending.CHECK_NOT_POSSIBLE);
    };
  }

  private static RunOutcome rolledBack(State verification) {
    return switch (verification.restoration().orElse(null)) {
      case RollbackComparison.Compared compared when compared.different() > 0 ->
          new DoneWithDifferences(OptionalLong.of(compared.different()));
      case RollbackComparison.Compared compared ->
          OperationStatusText.fullMatch(compared)
              ? new Verified()
              : new VerificationPending(Pending.NOT_FULLY_COMPARED);
      case RollbackComparison.Unavailable _ ->
          new VerificationPending(Pending.COMPARISON_UNAVAILABLE);
      case null -> new VerificationPending(Pending.IN_PROGRESS);
    };
  }

  /// A recovery step is offered, which is the case for any unknown outcome that left records
  /// behind.
  default boolean recoveryAvailable() {
    return this instanceof WorldUnknown unknown && unknown.recovery().available();
  }

  default Tone tone() {
    return switch (this) {
      case WorldUnknown unknown when unknown.recovery().available() -> Tone.WARN;
      case Verified _ -> Tone.INFO;
      case VerificationPending _ -> Tone.INFO;
      case DoneWithDifferences _ -> Tone.WARN;
      case EarlierCellsLeft _ -> Tone.WARN;
      case CanceledBeforeStart _ -> Tone.INFO;
      case FailedNothingChanged _ -> Tone.ERROR;
      case WorldUnknown _ -> Tone.ERROR;
    };
  }

  /// The banner's one line.
  default String headline(Subject subject) {
    return switch (this) {
      case Verified _ -> subject.done() + " and checked";
      case VerificationPending(var why) when why == Pending.IN_PROGRESS ->
          subject.done() + ", checking the world now";
      case VerificationPending(var why) when why == Pending.NOT_FULLY_COMPARED ->
          subject.done() + ", partly checked";
      case VerificationPending _ -> subject.done() + ", not checked yet";
      case DoneWithDifferences(var cells) ->
          subject.done()
              + ", but "
              + (cells.isEmpty()
                  ? "the world differs"
                  : RollbackReport.cells(cells.getAsLong())
                      + (cells.getAsLong() == 1 ? " differs" : " differ"));
      case EarlierCellsLeft _ -> subject.command() + " stopped at an earlier change";
      case CanceledBeforeStart _ -> subject.command() + " was cancelled before it started";
      case FailedNothingChanged _ -> subject.command() + " did not start";
      case WorldUnknown u ->
          switch (u.cause()) {
            case STILL_RUNNING, STOPPED_UNCONFIRMED, RECORDS_DISAGREE, TOO_MANY_PROCESSES ->
                "Studio can’t tell if this finished";
            default -> subject.command() + " stopped before it finished";
          };
    };
  }

  /// The one next step, or null when there is nothing to do or the way on is to review the command
  /// again.
  ///
  /// @param live why a check cannot run right now, or empty
  default @Nullable Step step(Optional<String> live) {
    return switch (this) {
      case Verified _, CanceledBeforeStart _, FailedNothingChanged _, EarlierCellsLeft _ -> null;
      case DoneWithDifferences _ -> Step.RUN;
      case WorldUnknown u ->
          u.recovery().available() || u.cause() == Cause.STILL_RUNNING ? Step.INSPECT : Step.FETCH;
      case VerificationPending(var why) ->
          switch (why) {
            case IN_PROGRESS -> null;
            case NOT_FULLY_COMPARED -> Step.RUN;
            case NOT_REVIEWED, COMPARISON_UNAVAILABLE, CHECK_NOT_POSSIBLE -> Step.FETCH;
            case COMPARISON_FAILED -> live.isEmpty() ? Step.COMPARE : Step.FETCH;
            case LATER, NOT_RECORDED, REFRESH_FAILED, CHECK_FAILED ->
                live.isEmpty() ? Step.VERIFY : Step.FETCH;
          };
    };
  }

  /// What to read and do next.
  ///
  /// @param live why a check cannot run right now, or empty
  default String guidance(Subject subject, ReadChoice choice, Optional<String> live) {
    return switch (this) {
      case Verified _ ->
          subject.apply()
              ? "The world was read again after the command and the applied change matches it."
              : "The world was read again after the rollback and the compared positions match their"
                  + " original block states.";
      case DoneWithDifferences _ ->
          "The world was read again after the command, and some of what was checked does not match."
              + " Open the check in Run for the cells.";
      case EarlierCellsLeft left -> left.guidance();
      case CanceledBeforeStart _ ->
          "You cancelled before Studio started the command, so nothing was sent to "
              + subject.server()
              + " and this command changed no cells.";
      case FailedNothingChanged _ ->
          "The last check before sending did not pass, so nothing was sent to "
              + subject.server()
              + " and this command changed no cells. Review the command again.";
      case WorldUnknown u -> unknown(u, subject) + u.blockedGuidance();
      case VerificationPending p -> pending(p.why(), subject, choice, live);
    };
  }

  private static String unknown(WorldUnknown outcome, Subject subject) {
    if (outcome.cause() == Cause.STILL_RUNNING)
      return subject.command()
          + " may still be running on "
          + subject.server()
          + ". Check and stop the command and its child processes before trying again. Its output"
          + " does not prove what changed in the world.";
    if (outcome.cause() == Cause.RECORDS_DISAGREE)
      return "The engine reported completion, but Studio couldn’t confirm it against the saved"
          + " records. Inspect the records before trying again.";
    var stopped =
        outcome.cause() == Cause.TOO_MANY_PROCESSES
            ? "Studio stopped the command because it started too many processes. "
            : "";
    if (outcome.recovery().available())
      return stopped
          + "Inspect the saved command results before trying again. Studio couldn’t"
          + " confirm the complete report against the saved records.";
    return stopped
        + "Some cells may already have changed on "
        + subject.server()
        + ". Nothing here proves what the world holds now.";
  }

  private static String pending(
      Pending why, Subject subject, ReadChoice choice, Optional<String> live) {
    // A check that cannot run now says why, instead of naming an action that is not offered.
    String retry =
        live.map(text -> " " + text)
            .orElse(
                " Verify last operation reads the world again and never sends the command"
                    + " again.");
    return switch (why) {
      case LATER, NOT_RECORDED ->
          MutationEventDisplay.readChoice(choice) + live.map(text -> " " + text).orElse("");
      case NOT_REVIEWED ->
          subject.apply()
              ? "This report does not prove the world’s current state. Fetch a world snapshot and"
                  + " check the applied change."
              : "This result has no block comparison. Fetch a world snapshot to inspect the affected"
                  + " region.";
      case IN_PROGRESS ->
          "The command finished. Studio is reading the world to check it, so the result is not"
              + " verified yet.";
      case REFRESH_FAILED ->
          "The command finished, but Studio couldn’t read the world afterwards, so the result is"
              + " not verified. This is not a failed command."
              + retry;
      case CHECK_FAILED ->
          "The command finished and the world was read, but the check did not complete, so the"
              + " result is not verified."
              + retry;
      case COMPARISON_FAILED ->
          "The command finished, but the rollback comparison did not complete, so the result is not"
              + " verified."
              + live.map(text -> " " + text).orElse(" Retrying uses the same saved snapshot.");
      case NOT_FULLY_COMPARED ->
          "The command finished and no compared position differs, but not every rollback position"
              + " was compared, so the result is not fully verified. The Run pane has the counts.";
      case COMPARISON_UNAVAILABLE ->
          "The command finished, but the engine could not compare the rollback with the saved"
              + " snapshot, so the result is not verified. Fetch a world snapshot to inspect the"
              + " affected region.";
      case CHECK_NOT_POSSIBLE ->
          "The command finished and the world was read, but Studio can’t check the applied changes"
              + " itself. Open Check applied change against world to do it.";
    };
  }
}
