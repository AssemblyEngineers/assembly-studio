package org.assemblyengine.studio.workspace.worldchange;

import org.assemblyengine.studio.cli.MutationRuns.Run;
import org.jspecify.annotations.Nullable;

/// Whether a settled command leaves the person something to inspect before another world command.
///
/// Recovery is offered for a command whose effect Studio cannot account for. It is never offered
/// for one that is still running, which has no result to doubt yet.
enum RecoveryEligibility {
  NOT_NEEDED,
  /// Studio never saw the command stop, so it may still be changing the world.
  STOP_UNCONFIRMED,
  /// The report says the command finished, but the saved receipts do not confirm it.
  RECORDS_DISAGREE,
  /// Stages finished and the command did not, so the world holds part of a staged change.
  PARTIAL_STAGES;

  static RecoveryEligibility of(@Nullable Run run) {
    return run == null || run.running() ? NOT_NEEDED : of(CompletionEvidence.of(run));
  }

  static RecoveryEligibility of(CompletionEvidence evidence) {
    if (evidence.terminationUnconfirmed()) return STOP_UNCONFIRMED;
    if (evidence.reportedSuccess())
      return evidence.savedRecordsAgree() ? NOT_NEEDED : RECORDS_DISAGREE;
    return evidence.stagesReported() ? PARTIAL_STAGES : NOT_NEEDED;
  }

  boolean available() {
    return this != NOT_NEEDED;
  }
}
