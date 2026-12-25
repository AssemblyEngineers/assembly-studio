package org.assemblyengine.studio.proposal;

/// Refusals an acceptance gives only when something fails part way, for tests of what is said then.
public final class Refusals {
  private Refusals() {}

  /// The refusal of a rollback that could not put every file back.
  public static Exception stoppedPartway(String reason) {
    return new SolverAcceptance.Refusal(
        SolverAcceptance.Check.PENDING_JOURNAL, new SolverAcceptance.Told(reason));
  }
}
