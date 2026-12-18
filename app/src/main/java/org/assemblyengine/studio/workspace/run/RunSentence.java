package org.assemblyengine.studio.workspace.run;

/// What happened to a run, in a sentence the Run pane can say beside its history.
///
/// A run whose end Studio never saw keeps saying so. It is never rewritten as a failure or as a
/// finish, because neither tells the person whether the command is still changing something.
final class RunSentence {
  static final String MAY_STILL_BE_RUNNING = "May still be running";
  static final String OUTCOME_UNKNOWN = "Outcome unknown";

  private RunSentence() {}

  /// @param label the run's state label as its row shows it, with the uncertain ones included
  /// @param time how long it ran, already formatted
  static String of(String label, String time) {
    return switch (label) {
      case MAY_STILL_BE_RUNNING ->
          "May still be running. Check and stop it and its child processes before trying again.";
      case OUTCOME_UNKNOWN ->
          "Studio couldn’t confirm how this ended. Its output does not show what changed.";
      case "Waiting to start" -> "Waiting to start.";
      // The row beside it counts the time, so the sentence stays still for a screen reader.
      case "Running" -> "Running.";
      case "Result available" -> "Result available. Nothing ran.";
      case "Finished" -> "Finished in " + time + ".";
      case "Needs solve" -> "Stopped after " + time + ". The plan needs a solve first.";
      case "Cancelled" -> "Cancelled after " + time + ".";
      case "Failed" -> "Failed after " + time + ". The output says why.";
      default -> label + ".";
    };
  }

  /// The sentence for a run in the log.
  static String of(RunLog.Run run) {
    var label = RunLog.stateLabel(run);
    if (run.recorded()) return label + ". This replays a recording.";
    return of(label, RunLog.format(run.elapsed()));
  }
}
